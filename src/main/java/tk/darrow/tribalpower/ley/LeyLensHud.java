package tk.darrow.tribalpower.ley;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.joml.Vector3f;

/**
 * Client HUD line "Ley: NN%" while a Ley Lens is held in either hand. Computed client-side from
 * {@link LeyMath}, whose inputs (sky, time, rain, water, greenery) are all visible to the client.
 * Register {@code LeyLensHud::render} on the NeoForge bus from the client mod class only.
 */
public final class LeyLensHud {
    private static long nextScan;
    private static long leyReadAt = Long.MIN_VALUE;
    private static LeyMath.Factors factors;
    /** The conditions line, named with the reading: translated once a tick, not every frame. */
    private static String factorTags = "";
    private static int[] counts;
    private static java.util.Set<tk.darrow.tribalpower.api.pulse.Attunement> voices;
    private static String voiceNames = "";
    private static ClientLevel readingLevel;
    private static LocalPlayer readingPlayer;
    private static int readingMode = LeyLensItem.OFF;

    private LeyLensHud() {}

    public static void reset() {
        readingLevel = null;
        readingPlayer = null;
        readingMode = LeyLensItem.OFF;
        nextScan = Long.MIN_VALUE;
        factors = null;
        counts = null;
        voices = null;
        LensPulsePayload.latest = LensPulsePayload.EMPTY;
        LeySightPayload.latest = LeySightPayload.empty();
        LeySightPayload.seen = false;
    }

    /** One of the land's conditions as the lens names it: "sky", "rain", "sheltered"... */
    private static String tag(String id) {
        return Component.translatable("gui.tribalpower.lens.tag." + id).getString();
    }

    private static String tags(LeyMath.Factors ley) {
        StringBuilder tags = new StringBuilder();
        if (ley.sky()) tags.append(tag(ley.night() ? "night_sky" : "sky")).append(' ');
        if (ley.rain()) tags.append(tag(ley.thunder() ? "storm" : "rain")).append(' ');
        if (ley.water() > 0) tags.append(tag("water")).append(' ');
        if (ley.greenery() > 0) tags.append(tag("green")).append(' ');
        if (tags.isEmpty()) tags.append(tag("sheltered"));
        return tags.toString().trim();
    }

    public static void render(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null || mc.player.isSpectator()) return;
        ItemStack lens = LeyLensItem.held(mc.player);
        boolean lensActive = !lens.isEmpty() && LeyLensItem.mode(lens) != LeyLensItem.OFF;
        boolean goggles = LeyRopes.goggles(mc.player);
        if (!lensActive && !goggles) {
            if (readingMode != LeyLensItem.OFF) reset();
            return;
        }
        int mode = lensActive ? LeyLensItem.mode(lens) : LeyLensItem.LEY;
        if (readingLevel != mc.level || readingPlayer != mc.player || readingMode != mode) {
            reset();
            readingLevel = mc.level;
            readingPlayer = mc.player;
            readingMode = mode;
        }
        // Pulse mode lists a row per machine, so the panel grows to fit what it actually found.
        LensPulsePayload reading = LensPulsePayload.latest;
        java.util.List<LensPulsePayload.Entry> rows = mode == LeyLensItem.PULSE
                ? reading.machines() : java.util.List.of();
        boolean more = mode == LeyLensItem.PULSE && reading.count() > rows.size();
        int rowBlock = rows.isEmpty() ? 0 : 6 + rows.size() * 10 + (more ? 10 : 0);
        int width = mode == LeyLensItem.PULSE ? 188 : mode == LeyLensItem.LEY ? 148 : 116;
        int height = mode == LeyLensItem.PULSE ? 64 + rowBlock : mode == LeyLensItem.LEY ? 58 : 46;
        int x = mc.getWindow().getGuiScaledWidth() - width - 12, y = mc.getWindow().getGuiScaledHeight() - 69 - height - 4;
        var g = event.getGuiGraphics();
        g.fill(x, y, x + width, y + height, 0xD9101B22);
        g.fill(x, y, x + 2, y + height, 0xFF74DBCB);
        g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.mode." + mode), x + 8, y + 4, 0xFFE7DCC1, false);
        long time = mc.level.getGameTime();
        if (mode == LeyLensItem.LEY) {
            // The reading takes a sweep of the surrounding blocks and the weather; a frame is far too often.
            if (factors == null || time != leyReadAt) {
                leyReadAt = time;
                factors = LeyMath.glimpse(mc.level, mc.player.blockPosition());
                factorTags = tags(factors);
            }
            LeyMath.Factors ley = factors;
            boolean due = time >= nextScan || time < nextScan - 20;
            if (due) {
                nextScan = time + 20;
                net.neoforged.neoforge.network.PacketDistributor.sendToServer(LeySightPayload.empty());
            }
            LeySightPayload sight = LeySightPayload.latest;
            int percent = LeySightPayload.seen
                    ? (int) Math.round(sight.gain() * 100.0 / LeyMath.MAX_GAIN)
                    : (int) Math.round(ley.strength() * 100);
            Vector3f c = LeyLensItem.colour(percent / 100.0);
            int colour = 0xFF000000 | ((int) (c.x * 255) << 16) | ((int) (c.y * 255) << 8) | (int) (c.z * 255);
            g.drawString(mc.font, Component.translatable("gui.tribalpower.ley", percent), x + 8, y + 16, 0xFFE7DCC1, false);
            int span = width - 16;
            g.fill(x + 8, y + 28, x + 8 + span, y + 31, 0xFF30494A);
            g.fill(x + 8, y + 28, x + 8 + Math.round(span * (percent / 100.0F)), y + 31, colour);
            g.drawString(mc.font, factorTags, x + 8, y + 34, 0xFF99C9BD, false);
            Component veins = !LeySightPayload.seen ? Component.translatable("gui.tribalpower.lens.reading") : sight.lines() <= 0
                    ? Component.translatable("gui.tribalpower.lens.lines_none")
                    : Component.translatable("gui.tribalpower.lens.lines", sight.lines());
            g.drawString(mc.font, veins, x + 8, y + 46, sight.lines() > 0 ? 0xFF74DBCB : 0xFF667A80, false);
            var surge = tk.darrow.tribalpower.event.LeySurges.voice(mc.level);
            if (surge != null) g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.surge",
                    Component.translatable("attunement.tribalpower." + surge.getSerializedName())), x + 8 + 60, y + 4, 0xFFF0D080, false);
            return;
        }
        var pos = mc.player.blockPosition();
        int r = tk.darrow.tribalpower.lattice.LatticeNetwork.DEFAULT_RADIUS;
        long now = time;
        boolean due = now >= nextScan || now < nextScan - 20;
        if (due) nextScan = now + 20;
        if (mode == LeyLensItem.PULSE) {
            // Pulse stores are server-side only; ask once a second.
            if (due) net.neoforged.neoforge.network.PacketDistributor.sendToServer(LensPulsePayload.empty());
            if (reading == LensPulsePayload.EMPTY) {
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.reading"), x + 8, y + 16, 0xFF99C9BD, false);
                return;
            }
            // The network you stand on: the one of your nearest Lattice Conductor. Off the lattice, say how to join it.
            if (reading.conductors() <= 0) {
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.no_lattice"), x + 8, y + 16, 0xFFF0C95E, false);
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.no_lattice.hint", r), x + 8, y + 28, 0xFF99C9BD, false);
            } else {
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.lattice", reading.conductors(), reading.rate()),
                        x + 8, y + 16, 0xFF99C9BD, false);
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.tap",
                                Component.translatable("item.tribalpower.spiritgear.rank." + reading.tapRank()), reading.tapRate(), reading.tapCarried()),
                        x + 8, y + 28, reading.tapCarried() >= reading.tapRate() ? 0xFFE07A6A : 0xFF99C9BD, false);
            }
            g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.pulse", reading.stored(), reading.capacity(), reading.count()), x + 8, y + 40, 0xFF65D7C0, false);
            int flowColour = reading.incoming() >= reading.outgoing() ? 0xFF65D7C0 : 0xFFE07A6A;
            g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.flow", reading.incoming(), reading.outgoing()),
                    x + 8, y + 52, flowColour, false);
            int rowY = y + 64;
            for (LensPulsePayload.Entry entry : rows) {
                machineRow(mc, g, entry, x, rowY, width);
                rowY += 10;
            }
            if (reading.count() > rows.size())
                g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.more", reading.count() - rows.size()),
                        x + 8, rowY, 0xFF667A80, false);
        } else if (mode == LeyLensItem.VOICE) {
            if (due || voices == null) {
                voices = tk.darrow.tribalpower.lattice.LatticeNetwork.collectAttunements(mc.level, pos, r);
                // Named once a second with the scan, not joined again every frame.
                voiceNames = voices.isEmpty() ? Component.translatable("gui.tribalpower.lens.voices_none").getString()
                        : voices.stream().map(v -> Component.translatable("attunement.tribalpower." + v.getSerializedName()).getString())
                        .reduce((a, b) -> a + " " + b).orElse("");
            }
            g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.voices", voices.size()), x + 8, y + 16, 0xFF99C9BD, false);
            g.drawString(mc.font, mc.font.plainSubstrByWidth(voiceNames, 100), x + 8, y + 28, 0xFF74DBCB, false);
        } else {
            // Counting the machines walks every block entity in four chunks: once a second is plenty.
            if (due || counts == null) {
                int stations = 0, relays = 0, caches = 0;
                for (var be : nearby(mc, pos, r)) {
                    if (be instanceof tk.darrow.tribalpower.blockentity.EchoStationBlockEntity) stations++;
                    else if (be instanceof tk.darrow.tribalpower.blockentity.WirelessRelayBlockEntity) relays++;
                    else if (be instanceof tk.darrow.tribalpower.blockentity.AncestralCacheBlockEntity) caches++;
                }
                counts = new int[]{stations, relays, caches};
            }
            g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.machines", counts[0], counts[1], counts[2]), x + 8, y + 16, 0xFF99C9BD, false);
            g.drawString(mc.font, Component.translatable("gui.tribalpower.lens.hint"), x + 8, y + 28, 0xFF667A80, false);
        }
    }

    /**
     * One machine: its name on the left, what it holds and what it is making on the right. The store is
     * tinted by how full it is, so a row of them reads as a gauge without needing a bar each.
     */
    private static void machineRow(Minecraft mc, net.minecraft.client.gui.GuiGraphics g,
                                   LensPulsePayload.Entry entry, int x, int rowY, int width) {
        String value = entry.capacity() > 0 ? entry.stored() + "/" + entry.capacity() : "";
        int signed = entry.perSecond() > 0 ? entry.perSecond() : -entry.draw();
        String rate = signed > 0 ? "  +" + signed + "/s" : signed < 0 ? "  " + signed + "/s" : "";
        int valueWidth = mc.font.width(value + rate);
        float fill = entry.capacity() <= 0 ? 0F : Math.min(1F, (float) entry.stored() / entry.capacity());
        int store = 0xFF000000 | (lerp(0xC9, 0x65, fill) << 16) | (lerp(0x7A, 0xD7, fill) << 8) | lerp(0x80, 0xC0, fill);
        Component name = mc.level == null ? Component.empty()
                : mc.level.getBlockState(entry.pos()).getBlock().getName();
        g.drawString(mc.font, mc.font.plainSubstrByWidth(name.getString(), Math.max(24, width - 20 - valueWidth)),
                x + 8, rowY, 0xFFE7DCC1, false);
        if (!value.isEmpty())
            g.drawString(mc.font, value, x + width - 8 - valueWidth, rowY, store, false);
        if (!rate.isEmpty())
            g.drawString(mc.font, rate, x + width - 8 - mc.font.width(rate), rowY, signed > 0 ? 0xFFF0C95E : 0xFFE07A6A, false);
    }

    private static int lerp(int from, int to, float t) {
        return Math.round(from + (to - from) * t);
    }

    private static java.util.List<net.minecraft.world.level.block.entity.BlockEntity> nearby(Minecraft mc, net.minecraft.core.BlockPos origin, int r) {
        java.util.List<net.minecraft.world.level.block.entity.BlockEntity> out = new java.util.ArrayList<>();
        if (mc.level == null) return out;
        int minCx = (origin.getX() - r) >> 4, maxCx = (origin.getX() + r) >> 4;
        int minCz = (origin.getZ() - r) >> 4, maxCz = (origin.getZ() + r) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++)
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!mc.level.hasChunk(cx, cz)) continue;
                for (var be : mc.level.getChunk(cx, cz).getBlockEntities().values()) {
                    var p = be.getBlockPos();
                    if (Math.abs(p.getX() - origin.getX()) > r || Math.abs(p.getY() - origin.getY()) > r || Math.abs(p.getZ() - origin.getZ()) > r) continue;
                    out.add(be);
                }
            }
        return out;
    }
}
