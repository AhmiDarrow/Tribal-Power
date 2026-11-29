package tk.darrow.tribalpower.gate;

import io.netty.buffer.ByteBuf;
import net.minecraft.Util;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import tk.darrow.tribalpower.gate.Songbook.Chart;
import tk.darrow.tribalpower.gate.Songbook.Difficulty;

/** Judge live drum inputs against the server's copy of the chart. */
public final class DrumJudgment {
    public static final int READY = -1;
    public static final int SURGE = -2;
    private static final long GOOD_MS = 135;
    private final Chart chart;
    private final Difficulty difficulty;
    private final long[][] phrases;
    private final byte[] notes;
    private final int[] phraseNotes;
    private final int[] phraseHits;
    private long clock = Long.MIN_VALUE;
    private long lastTime = -1;
    private int first;
    private int phrase;
    private int presses;
    private int hits;
    private int strays;
    private int streak;
    private int bestStreak;
    private long points;
    private double meter = 1;
    private double surge;
    private long surgeUntil;
    private boolean failed;

    DrumJudgment(Chart chart, Difficulty difficulty, long[][] phrases) {
        this.chart = chart;
        this.difficulty = difficulty;
        this.phrases = phrases;
        notes = new byte[chart.size()];
        phraseNotes = new int[phrases.length];
        phraseHits = new int[phrases.length];
        for (long time : chart.times()) {
            int window = phraseAt(time);
            if (window >= 0) phraseNotes[window]++;
        }
    }

    void input(int lane, long time, long now, long start, long duration, int latency) {
        if (lane == READY) {
            if (clock == Long.MIN_VALUE && time >= 0 && time <= 750
                    && now - start >= 0 && now - start <= 4500L + Math.min(1000, Math.max(0, latency))) {
                clock = now - time;
            }
            return;
        }
        if (clock == Long.MIN_VALUE || time < lastTime || time < 0 || time > duration + GOOD_MS
                || Math.abs(now - clock - time) > 200 || lane < SURGE || lane > 3
                || presses >= chart.size() * 4 + 64) return;
        presses++;
        accept(lane, time);
    }

    private void accept(int lane, long time) {
        lastTime = time;
        advance(time);
        if (failed) return;
        if (lane == SURGE) {
            if (difficulty != null && time >= surgeUntil && surge >= 0.5) {
                surgeUntil = time + (long) (surge * 16000);
                surge = 0;
            }
            return;
        }
        int best = -1;
        long gap = GOOD_MS + 1;
        for (int i = first; i < chart.size() && chart.times()[i] <= time + GOOD_MS; i++) {
            long distance = Math.abs(chart.times()[i] - time);
            if (notes[i] == 0 && chart.lanes()[i] == lane && distance < gap) {
                best = i;
                gap = distance;
            }
        }
        if (best < 0) {
            strays++;
            meter = Math.max(0, meter - 0.006);
            return;
        }
        notes[best] = 1;
        hits++;
        int window = phraseAt(chart.times()[best]);
        if (window >= 0) phraseHits[window]++;
        int base = gap <= 45 ? Songbook.PERFECT : gap <= 90 ? Songbook.GREAT : Songbook.GOOD;
        int boost = time < surgeUntil ? 2 : 1;
        points += (long) base * Songbook.multiplier(streak) * boost;
        bestStreak = Math.max(bestStreak, ++streak);
        meter = Math.min(1, meter + (gap <= 45 ? 0.02 : 0.013) * boost);
    }

    private int phraseAt(long time) {
        for (int i = 0; i < phrases.length; i++) {
            if (time >= phrases[i][0] && time < phrases[i][1]) return i;
        }
        return -1;
    }

    void advance(long time) {
        if (failed) return;
        while (first < chart.size() && chart.times()[first] < time - GOOD_MS) {
            if (notes[first++] != 0) continue;
            streak = 0;
            if (difficulty == null) continue;
            double loss = switch (difficulty) {
                case EASY -> 0.025;
                case NORMAL -> 0.032;
                case HARD -> 0.04;
                case EXPERT -> 0.048;
            };
            long due = chart.times()[first - 1] + GOOD_MS;
            meter = Math.max(due < 8000 ? 0.05 : 0, meter - loss);
            if (meter <= 0 && difficulty != Difficulty.EASY) {
                failed = true;
                break;
            }
        }
        while (phrase < phrases.length && time > phrases[phrase][1] + GOOD_MS) {
            if (phraseNotes[phrase] > 0 && phraseNotes[phrase] == phraseHits[phrase] && time >= surgeUntil)
                surge = Math.min(1, surge + 0.25);
            phrase++;
        }
    }

    void settle(long now, long start, long duration) {
        long time = clock == Long.MIN_VALUE ? now - start : now - clock;
        advance(Math.min(duration + GOOD_MS + 1, Math.max(time, lastTime)));
    }

    int total() { return chart.size(); }
    int hits() { return hits; }
    int strays() { return strays; }
    int streak() { return streak; }
    int bestStreak() { return bestStreak; }
    int meter() { return (int) Math.round(meter * 100); }
    long points() { return points; }
    boolean failed() { return failed; }

    public record Input(boolean rite, int lane, long time) implements CustomPacketPayload {
        public static final Type<Input> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("tribalpower", "live_drum_input"));
        public static final StreamCodec<ByteBuf, Input> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, Input::rite, ByteBufCodecs.VAR_INT, Input::lane,
                ByteBufCodecs.VAR_LONG, Input::time, Input::new);

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToServer(Input.TYPE, Input.CODEC, (input, context) -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            long now = Util.getMillis();
            if (input.rite()) DrumRite.input(player, input, now);
            else DrumPractice.input(player, input, now);
        });
    }
}
