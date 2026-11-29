package tk.darrow.tribalpower.gate;

import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import tk.darrow.tribalpower.blockentity.GateDrumBlockEntity;
import tk.darrow.tribalpower.storage.DeepCacheManager;
import tk.darrow.tribalpower.world.ModDimensions;

/**
 * The Gate Rite: a Gate Drum opens for whoever beats out its rhythm, and the rhythm is all the power it needs.
 * The server picks a seed; the client plays the composed track it names, 20 to 30 seconds of drums, drone,
 * flute and chant, and the drum hits in that music are the A, S, D and F beats to strike. The server judges live inputs against the same track and checks the player is still at the drum.
 */
public final class DrumRite {
    /** Share of notes that must land for the portal to open. Stray presses count a little against you. */
    public static final double PASS = 0.60;
    /** Wall-clock like the client, so a server below 20 TPS still accepts a rite that really took its length. */
    private static final long SLACK_MS = 2000, EXPIRE_MS = 60_000;
    private static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();

    private DrumRite() {}

    public record Note(long timeMs, int lane) {}

    /**
     * A rite's music and beat: which track plays, its tempo, the count-in, how long it lasts and every drum hit
     * to strike, all taken from the composed track (GeneratedRiteTracks) the seed picks.
     */
    public record Pattern(int track, String sound, int bpm, long leadMs, long playMs, List<Note> notes) {
        public long endMs() {
            return leadMs + playMs;
        }
    }

    public static int trackCount() {
        return GeneratedRiteTracks.TRACKS.length;
    }

    public static Pattern pattern(long seed) {
        int index = Math.floorMod(seed, GeneratedRiteTracks.TRACKS.length);
        var track = GeneratedRiteTracks.TRACKS[index];
        List<Note> notes = new ArrayList<>(track.times().length);
        for (int i = 0; i < track.times().length; i++) notes.add(new Note(track.times()[i], track.lanes()[i]));
        return new Pattern(index, track.sound(), track.bpm(), track.leadMs(), track.playMs(), List.copyOf(notes));
    }

    /** How a finished rite scores: landed notes less a quarter note per stray press, over all notes. */
    public static double accuracy(int hits, int strays, int total) {
        return total <= 0 ? 0 : Math.max(0, hits - strays * 0.25) / total;
    }

    // ------------------------------------------------------------------ server

    /** The drum's world too: the same coordinates in another dimension are not the drum the rite began at. */
    private record Session(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, BlockPos pos, long seed, long startMs, DrumJudgment judgment) {}

    /** Starts a rite at a full drum. */
    public static void begin(ServerPlayer player, BlockPos pos) {
        long seed = player.getRandom().nextLong();
        SESSIONS.put(player.getUUID(), new Session(player.level().dimension(), pos.immutable(), seed, Util.getMillis(), judgment(seed)));
        player.serverLevel().playSound(null, pos, tk.darrow.tribalpower.sound.ModSounds.GATE_HUM.get(), SoundSource.BLOCKS, 0.8F, 0.8F);
        PacketDistributor.sendToPlayer(player, new Start(pos, seed));
    }

    /** For tests: a session that began {@code ticksAgo} ticks ago. */
    public static long beginAt(ServerPlayer player, BlockPos pos, long seed, long ticksAgo) {
        SESSIONS.put(player.getUUID(), new Session(player.level().dimension(), pos.immutable(), seed, Util.getMillis() - ticksAgo * 50, judgment(seed)));
        return seed;
    }

    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        SESSIONS.remove(event.getEntity().getUUID());
    }

    private static DrumJudgment judgment(long seed) {
        var track = GeneratedRiteTracks.TRACKS[Math.floorMod(seed, GeneratedRiteTracks.TRACKS.length)];
        byte[] lanes = new byte[track.times().length];
        for (int i = 0; i < lanes.length; i++) lanes[i] = (byte) track.lanes()[i];
        return new DrumJudgment(new Songbook.Chart(track.times(), lanes), null, new long[0][]);
    }

    static void input(ServerPlayer player, DrumJudgment.Input input, long now) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || !atDrum(player, session)) return;
        var track = GeneratedRiteTracks.TRACKS[Math.floorMod(session.seed, GeneratedRiteTracks.TRACKS.length)];
        session.judgment.input(input.lane(), input.time(), now, session.startMs, track.leadMs() + track.playMs(), player.connection.latency());
    }

    private static boolean atDrum(ServerPlayer player, Session session) {
        return player.level().dimension().equals(session.dimension) && player.distanceToSqr(session.pos.getCenter()) <= 64
                && player.serverLevel().getBlockEntity(session.pos) instanceof GateDrumBlockEntity;
    }

    /** Settles a rite. Returns true when the portal opened. */
    public static boolean finish(ServerPlayer player, Result result) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || !session.pos.equals(result.pos) || session.seed != result.seed) return false;
        SESSIONS.remove(player.getUUID());
        if (result.cancelled) {
            player.displayClientMessage(Component.translatable("message.tribalpower.gate.rite_stopped"), true);
            return false;
        }
        Pattern pattern = pattern(session.seed);
        long elapsed = Util.getMillis() - session.startMs;
        long needed = pattern.endMs() - SLACK_MS;
        if (elapsed < needed || elapsed > needed + EXPIRE_MS
                || !atDrum(player, session)) {
            report(player, session.seed, 0, false);
            player.displayClientMessage(Component.translatable("message.tribalpower.gate.rite_refused"), false);
            return false;
        }
        double accuracy = accuracy(session.judgment.hits(), session.judgment.strays(), session.judgment.total());
        int percent = (int) Math.round(accuracy * 100);
        if (accuracy < PASS) {
            report(player, session.seed, percent, false);
            player.displayClientMessage(Component.translatable("message.tribalpower.gate.rite_failed", percent, (int) (PASS * 100)), false);
            return false;
        }
        if (!ModDimensions.travelThroughGate(player)) {
            report(player, session.seed, percent, false);
            player.displayClientMessage(Component.translatable("message.tribalpower.gate.fail"), true);
            return false;
        }
        report(player, session.seed, percent, true);
        DeepCacheManager.markVisited(player);
        player.displayClientMessage(Component.translatable("message.tribalpower.gate.rite_opened", percent), true);
        return true;
    }

    // ------------------------------------------------------------------ network

    /** Server → client: begin the rite for this drum with this seed. */
    public record Start(BlockPos pos, long seed) implements CustomPacketPayload {
        public static final Type<Start> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("tribalpower", "drum_rite_start"));
        public static final StreamCodec<ByteBuf, Start> STREAM_CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Start::pos, ByteBufCodecs.VAR_LONG, Start::seed, Start::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client → server: close or settle the current rite. */
    public record Result(BlockPos pos, long seed, boolean cancelled) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("tribalpower", "drum_rite_result"));
        public static final StreamCodec<ByteBuf, Result> STREAM_CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Result::pos, ByteBufCodecs.VAR_LONG, Result::seed, ByteBufCodecs.BOOL, Result::cancelled, Result::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Verdict(long seed, int percent, boolean opened) implements CustomPacketPayload {
        public static final Type<Verdict> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("tribalpower", "drum_rite_verdict"));
        public static final StreamCodec<ByteBuf, Verdict> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, Verdict::seed, ByteBufCodecs.VAR_INT, Verdict::percent,
                ByteBufCodecs.BOOL, Verdict::opened, Verdict::new);

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    private static void report(ServerPlayer player, long seed, int percent, boolean opened) {
        Verdict verdict = new Verdict(seed, percent, opened);
        if (player.connection != null && player.connection.hasChannel(verdict)) PacketDistributor.sendToPlayer(player, verdict);
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        DrumJudgment.register(event);
        var registrar = event.registrar("2");
        registrar.playToClient(Verdict.TYPE, Verdict.CODEC, (payload, context) ->
                tk.darrow.tribalpower.client.SongkeeperPlayScreen.riteVerdict(payload));
        registrar.playToClient(Start.TYPE, Start.STREAM_CODEC, (payload, context) ->
                tk.darrow.tribalpower.client.SongkeeperPlayScreen.rite(payload.pos(), payload.seed()));
        registrar.playToServer(Result.TYPE, Result.STREAM_CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player) finish(player, payload);
        });
    }
}
