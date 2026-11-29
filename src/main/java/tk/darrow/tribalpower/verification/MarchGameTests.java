package tk.darrow.tribalpower.verification;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import tk.darrow.tribalpower.boss.TheUnsungEntity;
import tk.darrow.tribalpower.item.ModItems;
import tk.darrow.tribalpower.world.MarchRetrogen;
import tk.darrow.tribalpower.world.structure.LoreTabletBlock;
import tk.darrow.tribalpower.world.structure.MarchRegistry;
import tk.darrow.tribalpower.world.structure.SilentDrumBlockEntity;

/** The March: Silent Drum rhythm, The Unsung's phases and drops, structure templates (design §3). */
@GameTestHolder("tribalpower")
@PrefixGameTestTemplate(false)
public class MarchGameTests {
    @GameTest(template = "empty")
    public static void marchMigrationResumesInTheSameArchive(GameTestHelper h) throws IOException {
        var root = Files.createTempDirectory("tribalpower-march-test-");
        try {
            var march = Files.createDirectory(root.resolve("march"));
            var backup = Files.createDirectories(root.resolve("tribalpower_backups/the_march_worldgen_1"));
            Files.createDirectories(backup.resolve("region"));
            Files.writeString(backup.resolve("region/r.0.0.mca"), "already archived terrain");
            Files.createDirectories(march.resolve("entities"));
            Files.writeString(march.resolve("entities/r.0.0.mca"), "entities still to archive");
            var marker = root.resolve("tribalpower_march_worldgen.txt");
            Files.writeString(marker, "version=1\nreset=false\ngeneration=0");
            var journal = root.resolve("tribalpower_march_worldgen.txt.pending");
            Files.write(journal, List.of(backup.getFileName().toString(), Integer.toString(MarchRetrogen.WORLDGEN_VERSION), "1"));

            h.assertTrue(MarchRetrogen.migrate(root, march, false) == 1, "Resume a pending reset even after the opt-out changes");
            h.assertTrue(Files.readString(backup.resolve("region/r.0.0.mca")).equals("already archived terrain"),
                    "The resumed migration preserves the already archived terrain");
            h.assertTrue(Files.readString(backup.resolve("entities/r.0.0.mca")).equals("entities still to archive"),
                    "The remaining files move to the same archive");
            h.assertFalse(Files.exists(journal), "The committed marker clears the pending journal");
            h.assertTrue(MarchRetrogen.migrate(root, march, true) == 1, "The committed reset does not repeat");
            h.succeed();
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    @GameTest(template = "empty")
    public static void marchBiomesHaveConsistentFeatureOrder(GameTestHelper h) {
        var biomes = h.getLevel().registryAccess().registryOrThrow(Registries.BIOME).holders()
                .filter(holder -> holder.key().location().getNamespace().equals("tribalpower"))
                .toList();
        h.assertTrue(biomes.size() >= 6, "Check every March biome together");
        net.minecraft.world.level.biome.FeatureSorter.buildFeaturesPerStep(
                biomes, holder -> holder.value().getGenerationSettings().features(), true);
        h.succeed();
    }

    private static final List<String> TEMPLATES = List.of(
            "tribe_camp_soil", "tribe_camp_stone", "tribe_camp_sprout", "tribe_camp_claw", "tribe_camp_spark",
            "tribe_camp_clock", "tribe_camp_swarm", "tribe_camp_sigil", "tribe_camp_spindle",
            "ancestor_hall", "drum_circle", "crystal_spire",
            "frozen_longhall", "ice_cairn", "hunters_lodge", "aurora_watch", "ember_forge",
            "cinder_spire", "slag_ring", "ash_tomb", "remnant_den", "wayfarers_shrine",
            "grazing_stones", "abandoned_waystation", "fallen_drum_tower", "watchfire_beacon", "echo_quarry",
            "storm_altar", "seal_carvers_retreat", "old_gate_ruin",
            "shattered_observatory", "resonance_obelisk", "loom_ruin", "crystal_grotto", "stilt_village_ruin",
            "sunken_shrine", "reed_weir", "bog_barrow", "spirit_well",
            "slag_throne", "drowned_root", "cairn_ring", "singing_fracture", "sealed_gate", "tide_stone", "trampled_ring", "roost");

    private static SilentDrumBlockEntity drum(GameTestHelper h, BlockPos pos) {
        h.setBlock(pos, MarchRegistry.SILENT_DRUM.get());
        return (SilentDrumBlockEntity) h.getBlockEntity(pos);
    }

    /** The circle's altar: the cap under the drum, and a candle on each corner beside it. */
    private static void altar(GameTestHelper h, BlockPos drum) {
        h.setBlock(drum.below(), Blocks.POLISHED_DEEPSLATE);
        for (int dx : new int[] {-1, 1}) {
            for (int dz : new int[] {-1, 1}) h.setBlock(drum.offset(dx, 0, dz), Blocks.CANDLE.defaultBlockState().setValue(net.minecraft.world.level.block.CandleBlock.LIT, true));
        }
    }

    private static List<TheUnsungEntity> bosses(GameTestHelper h) {
        return h.getLevel().getEntitiesOfClass(TheUnsungEntity.class, h.getBounds().inflate(8));
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void silentDrumWakesOnRhythmAndIgnoresWrongOne(GameTestHelper h) {
        var pos = new BlockPos(2, 2, 2);
        drum(h, pos);
        altar(h, pos);
        // four beats 20 ticks apart: the rhythm lands and The Unsung rises bound to this drum
        for (int i = 0; i < 4; i++) h.runAtTickTime(1 + i * 20L, () -> ((SilentDrumBlockEntity) h.getBlockEntity(pos)).strike(null));
        h.runAtTickTime(70, () -> {
            var alive = bosses(h);
            h.assertTrue(alive.size() == 1, "A correct four-beat must wake exactly one Unsung, found " + alive.size());
            var boss = alive.get(0);
            h.assertTrue(h.absolutePos(pos).equals(boss.drumPos()), "The Unsung must be bound to the drum that woke it");
            h.assertTrue(boss.phase() == TheUnsungEntity.PHASE_BEAT, "A fresh Unsung starts in the Beat phase");
            h.assertTrue(((SilentDrumBlockEntity) h.getBlockEntity(pos)).resting(), "The drum must rest after a wake");
        });
        // a second correct rhythm while it lives is ignored (no second boss)
        for (int i = 0; i < 4; i++) h.runAtTickTime(72 + i * 20L, () -> ((SilentDrumBlockEntity) h.getBlockEntity(pos)).strike(null));
        h.runAtTickTime(160, () -> {
            h.assertTrue(bosses(h).size() == 1, "A second wake while The Unsung lives must be ignored");
            bosses(h).forEach(TheUnsungEntity::discard);
        });
        // a second drum struck with a broken rhythm (gap of 8, then 40 ticks) never completes
        var wrong = new BlockPos(6, 2, 6);
        drum(h, wrong);
        h.runAtTickTime(1, () -> ((SilentDrumBlockEntity) h.getBlockEntity(wrong)).strike(null));
        h.runAtTickTime(21, () -> h.assertTrue(((SilentDrumBlockEntity) h.getBlockEntity(wrong)).strike(null) == 2, "Second beat in time counts"));
        h.runAtTickTime(29, () -> h.assertTrue(((SilentDrumBlockEntity) h.getBlockEntity(wrong)).strike(null) == 0, "A beat 8 ticks after the last resets the rhythm"));
        h.runAtTickTime(69, () -> h.assertTrue(((SilentDrumBlockEntity) h.getBlockEntity(wrong)).strike(null) == 1, "A beat 40 ticks later starts over"));
        h.runAtTickTime(170, () -> {
            h.assertTrue(bosses(h).isEmpty(), "A wrong rhythm must never wake The Unsung");
            h.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 120)
    public static void aDrumWithoutAnAltarDoesNotWake(GameTestHelper h) {
        var pos = new BlockPos(2, 2, 2);
        drum(h, pos);
        for (int i = 0; i < 4; i++) h.runAtTickTime(1 + i * 20L, () -> ((SilentDrumBlockEntity) h.getBlockEntity(pos)).strike(null));
        h.runAtTickTime(90, () -> {
            h.assertTrue(bosses(h).isEmpty(), "A correct four-beat on a drum with no altar must not wake The Unsung");
            h.assertFalse(((SilentDrumBlockEntity) h.getBlockEntity(pos)).resting(), "A refused wake must not start the drum's rest");
            h.succeed();
        });
    }

    /** A drum must not adopt an Unsung that rose for some other drum, altar or not. */
    @GameTest(template = "empty", timeoutTicks = 120)
    public static void aDrumDoesNotClaimAnUnsungBoundElsewhere(GameTestHelper h) {
        var pos = new BlockPos(2, 2, 2);
        drum(h, pos);
        altar(h, pos);
        var stranger = h.spawn(MarchRegistry.THE_UNSUNG.get(), new BlockPos(6, 2, 2));
        stranger.bindDrum(h.absolutePos(new BlockPos(8, 2, 8)));
        for (int i = 0; i < 4; i++) h.runAtTickTime(1 + i * 20L, () -> ((SilentDrumBlockEntity) h.getBlockEntity(pos)).strike(null));
        h.runAtTickTime(90, () -> {
            var alive = bosses(h);
            h.assertTrue(alive.size() == 2, "This drum wakes its own Unsung and leaves the other, found " + alive.size());
            h.assertTrue(alive.stream().anyMatch(boss -> h.absolutePos(pos).equals(boss.drumPos())),
                    "The woken Unsung must be bound to this drum");
            h.assertTrue(alive.stream().anyMatch(boss -> h.absolutePos(new BlockPos(8, 2, 8)).equals(boss.drumPos())),
                    "The other Unsung must stay bound where it was");
            alive.forEach(TheUnsungEntity::discard);
            h.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void bossPhaseTransitionsAtHealthThresholds(GameTestHelper h) {
        h.setBlock(3, 1, 3, Blocks.STONE);
        var boss = h.spawn(MarchRegistry.THE_UNSUNG.get(), new BlockPos(3, 2, 3));
        boss.bindDrum(h.absolutePos(new BlockPos(3, 2, 3)));
        h.assertTrue(boss.getMaxHealth() == 400F, "The Unsung has 400 health");
        h.assertTrue(boss.fireImmune(), "The Unsung is immune to fire");
        h.assertTrue(TheUnsungEntity.phaseFor(400, 400) == TheUnsungEntity.PHASE_BEAT
                && TheUnsungEntity.phaseFor(260, 400) == TheUnsungEntity.PHASE_CHORUS
                && TheUnsungEntity.phaseFor(130, 400) == TheUnsungEntity.PHASE_SILENCE, "Phase thresholds sit at 66% and 33%");
        h.runAtTickTime(5, () -> {
            h.assertTrue(boss.phase() == TheUnsungEntity.PHASE_BEAT, "Full health is the Beat phase");
            boss.setHealth(200F);
        });
        h.runAtTickTime(10, () -> {
            h.assertTrue(boss.phase() == TheUnsungEntity.PHASE_CHORUS, "Below 66% The Unsung enters Chorus, got " + boss.phase());
            h.assertTrue(boss.hurt(h.getLevel().damageSources().magic(), 10F), "In Chorus it can still be hurt");
            boss.setHealth(100F);
        });
        h.runAtTickTime(15, () -> {
            h.assertTrue(boss.phase() == TheUnsungEntity.PHASE_SILENCE, "Below 33% The Unsung falls Silent, got " + boss.phase());
            h.assertTrue(!boss.vulnerable(), "During Silence it is invulnerable");
            h.assertTrue(!boss.hurt(h.getLevel().damageSources().magic(), 10F) && boss.getHealth() == 100F, "Silence must swallow ordinary damage");
            h.assertTrue(boss.resync(), "The four-beat resyncs a silent Unsung");
            h.assertTrue(boss.isStunned() && boss.vulnerable(), "A resynced Unsung is stunned and open");
            h.assertTrue(!boss.resync(), "A second resync during the window is ignored");
            boss.invulnerableTime = 0;
            h.assertTrue(boss.hurt(h.getLevel().damageSources().magic(), 10F), "A stunned Unsung can be hurt");
            h.assertTrue(Math.abs(boss.getHealth() - 80F) < 0.01F, "Stunned it takes double damage, health " + boss.getHealth());
        });
        h.runAtTickTime(20, () -> { boss.discard(); h.succeed(); });
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void bossDropsUnsungHeart(GameTestHelper h) {
        h.setBlock(3, 1, 3, Blocks.STONE);
        var boss = h.spawn(MarchRegistry.THE_UNSUNG.get(), new BlockPos(3, 2, 3));
        h.runAtTickTime(5, () -> boss.kill());
        h.runAtTickTime(40, () -> {
            var items = h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, h.getBounds().inflate(6));
            int heart = 0, thread = 0, core = 0, disc = 0;
            for (var item : items) {
                var stack = item.getItem();
                if (stack.is(ModItems.UNSUNG_HEART.get())) heart += stack.getCount();
                if (stack.is(ModItems.LOOM_THREAD.get())) thread += stack.getCount();
                if (stack.is(ModItems.RESONANT_CORE.get())) core += stack.getCount();
                if (stack.is(ModItems.MUSIC_DISC_DRUM_CIRCLE.get())) disc += stack.getCount();
            }
            h.assertTrue(heart == 1, "The Unsung drops exactly one Unsung Heart, found " + heart);
            h.assertTrue(thread >= 16 && thread <= 24, "The Unsung drops 16–24 Loom Thread, found " + thread);
            h.assertTrue(core == 4, "The Unsung drops four Resonant Cores, found " + core);
            h.assertTrue(disc == 1, "The Unsung drops the Drum Circle music disc, found " + disc);
            h.assertTrue(bosses(h).isEmpty(), "The Unsung must be gone after death");
            h.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void bossRemembersItsWeaversAcrossSave(GameTestHelper h) {
        h.setBlock(3, 1, 3, Blocks.STONE);
        var boss = h.spawn(MarchRegistry.THE_UNSUNG.get(), new BlockPos(3, 2, 3));
        var weaverType = tk.darrow.tribalpower.entity.CreatureEntities.type(tk.darrow.tribalpower.entity.CreatureProfile.ECHO_WEAVER);
        h.runAtTickTime(5, () -> boss.setHealth(200F)); // Chorus: the first summon lands ~60 ticks later
        h.runAtTickTime(90, () -> {
            var level = h.getLevel();
            h.assertTrue(boss.weaversAlive(level) == 2, "The first Chorus summon calls two Echo Weavers, found " + boss.weaversAlive(level));
            var tag = new net.minecraft.nbt.CompoundTag();
            boss.addAdditionalSaveData(tag);
            h.assertTrue(tag.getList("Weavers", net.minecraft.nbt.Tag.TAG_INT_ARRAY).size() == 2, "Weaver ids must be saved with the boss");
            var reloaded = MarchRegistry.THE_UNSUNG.get().create(level);
            reloaded.readAdditionalSaveData(tag);
            h.assertTrue(reloaded.weaversAlive(level) == 2, "A reloaded Unsung must still count its own Weavers toward the cap");
            reloaded.resetAndDespawn(level);
            boss.discard();
        });
        h.runAtTickTime(95, () -> {
            long left = level(h).getEntities(weaverType, h.getBounds().inflate(16), e -> e.isAlive()).size();
            h.assertTrue(left == 0, "A reset after reload must discard the Weavers it summoned before saving, " + left + " left");
            h.succeed();
        });
    }

    private static net.minecraft.server.level.ServerLevel level(GameTestHelper h) { return h.getLevel(); }

    @GameTest(template = "empty")
    public static void structureTemplatesReferencedByPoolsExist(GameTestHelper h) {
        var manager = h.getLevel().getStructureManager();
        var pools = h.getLevel().registryAccess().registryOrThrow(Registries.TEMPLATE_POOL);
        var structures = h.getLevel().registryAccess().registryOrThrow(Registries.STRUCTURE);
        var sets = h.getLevel().registryAccess().registryOrThrow(Registries.STRUCTURE_SET);
        for (String name : TEMPLATES) {
            var id = ResourceLocation.fromNamespaceAndPath("tribalpower", name);
            var template = manager.get(id);
            h.assertTrue(template.isPresent(), "Structure template must load: " + id);
            var size = template.get().getSize();
            h.assertTrue(size.getX() > 8 && size.getY() > 4 && size.getZ() > 8, "Template " + name + " must have a real footprint, got " + size);
            h.assertTrue(pools.containsKey(id), "Template pool must exist for " + id);
            h.assertTrue(structures.containsKey(id), "Structure must exist for " + id);
            h.assertTrue(sets.containsKey(id), "Structure set must exist for " + id);
        }
        var drum = manager.get(ResourceLocation.fromNamespaceAndPath("tribalpower", "drum_circle")).orElseThrow();
        boolean hasDrum = drum.filterBlocks(BlockPos.ZERO, new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings(), MarchRegistry.SILENT_DRUM.get())
                .stream().anyMatch(info -> info.state().is(MarchRegistry.SILENT_DRUM.get()));
        h.assertTrue(hasDrum, "The Drum Circle must carry a Silent Drum at its centre");
        boolean hasChest = !drum.filterBlocks(BlockPos.ZERO, new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings(), Blocks.CHEST).isEmpty();
        h.assertTrue(hasChest, "The Drum Circle must keep a chest for the music disc");
        var hall = manager.get(ResourceLocation.fromNamespaceAndPath("tribalpower", "ancestor_hall")).orElseThrow();
        long tablets = hall.filterBlocks(BlockPos.ZERO, new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings(), MarchRegistry.LORE_TABLET.get()).size();
        h.assertTrue(tablets == 4, "The Ancestor Hall must hang four Lore Tablets, found " + tablets);
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void theDrumCircleDiscPlaysInAJukebox(GameTestHelper h) {
        var stack = new ItemStack(ModItems.MUSIC_DISC_DRUM_CIRCLE.get());
        h.assertTrue(stack.has(DataComponents.JUKEBOX_PLAYABLE), "The Drum Circle disc must be jukebox-playable");
        var song = h.getLevel().registryAccess().registryOrThrow(Registries.JUKEBOX_SONG).get(ModItems.DRUM_CIRCLE_SONG);
        h.assertTrue(song != null, "jukebox_song tribalpower:drum_circle must load");
        h.assertTrue(song.lengthInTicks() > 20 * 30, "The disc must be a real track, not a stub (" + song.lengthInTicks() + " ticks)");
        h.assertTrue(song.comparatorOutput() == 12, "Twelve pillars, comparator 12, got " + song.comparatorOutput());
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void marchSoilsTillToFarmlandWhenAirAbove(GameTestHelper h) {
        var player = h.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var pos = new BlockPos(2, 2, 2);
        h.setBlock(pos, tk.darrow.tribalpower.block.ModBlocks.MARCH_SOIL.get());
        h.setBlock(pos.above(), Blocks.AIR);
        var hoe = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_HOE);
        var hit = new net.minecraft.world.phys.BlockHitResult(
                net.minecraft.world.phys.Vec3.atCenterOf(h.absolutePos(pos)),
                net.minecraft.core.Direction.UP, h.absolutePos(pos), false);
        var ctx = new net.minecraft.world.item.context.UseOnContext(
                h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND, hoe, hit);
        var event = new net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent(
                h.getBlockState(pos), ctx, net.neoforged.neoforge.common.ItemAbilities.HOE_TILL, true);
        tk.darrow.tribalpower.block.ModBlocks.tillMarchSoil(event);
        h.assertTrue(event.getFinalState().is(tk.darrow.tribalpower.block.ModBlocks.MARCH_FARMLAND.get()),
                "March soil with air above must hoe into March farmland");
        h.setBlock(pos, tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get());
        h.setBlock(pos.above(), Blocks.STONE);
        var blocked = new net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent(
                h.getBlockState(pos),
                new net.minecraft.world.item.context.UseOnContext(
                        h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND, hoe, hit),
                net.neoforged.neoforge.common.ItemAbilities.HOE_TILL, true);
        tk.darrow.tribalpower.block.ModBlocks.tillMarchSoil(blocked);
        h.assertTrue(blocked.getFinalState().is(tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get()),
                "March grass with a block above must not till");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.ANIMALS_SPAWNABLE_ON),
                "March grass must accept animal spawns so pad-runners can appear");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_SOIL.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.ANIMALS_SPAWNABLE_ON),
                "March soil must accept animal spawns");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.FOXES_SPAWNABLE_ON),
                "March grass must take foxes");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_STONE.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.GOATS_SPAWNABLE_ON),
                "March stone must take goats in the highlands");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_MOSS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.FROGS_SPAWNABLE_ON),
                "March moss must take frogs in the reed fen");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.RABBITS_SPAWNABLE_ON),
                "March grass must take rabbits");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LEAF.get().defaultBlockState().getCollisionShape(
                        h.getLevel(), h.absolutePos(pos)).isEmpty(),
                "March leaf is a plant; walking the steppe must not bounce off it");
        var ores = net.minecraft.tags.TagKey.create(Registries.BLOCK,
                ResourceLocation.fromNamespaceAndPath("c", "ores"));
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_ORE.get().defaultBlockState().is(ores),
                "March ore must sit in c:ores so JEI and crushers see it");
        h.setBlock(pos, tk.darrow.tribalpower.block.ModBlocks.MARCH_PATH.get());
        h.setBlock(pos.above(), Blocks.AIR);
        var pathTill = new net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent(
                h.getBlockState(pos), ctx, net.neoforged.neoforge.common.ItemAbilities.HOE_TILL, true);
        tk.darrow.tribalpower.block.ModBlocks.tillMarchSoil(pathTill);
        h.assertTrue(pathTill.getFinalState().is(tk.darrow.tribalpower.block.ModBlocks.MARCH_FARMLAND.get()),
                "March path with air above must hoe into March farmland");
        var farm = new BlockPos(4, 2, 4);
        h.setBlock(farm, tk.darrow.tribalpower.block.ModBlocks.MARCH_FARMLAND.get().defaultBlockState());
        h.setBlock(farm.above(), Blocks.STONE);
        h.getBlockState(farm).tick(h.getLevel(), h.absolutePos(farm), h.getLevel().random);
        h.assertTrue(h.getBlockState(farm).is(tk.darrow.tribalpower.block.ModBlocks.MARCH_SOIL.get()),
                "Blocked March farmland must revert to March soil, not dirt");
        h.setBlock(farm, tk.darrow.tribalpower.block.ModBlocks.MARCH_FARMLAND.get().defaultBlockState());
        h.assertTrue(h.getBlockState(farm).getBlock() instanceof net.minecraft.world.level.block.FarmBlock,
                "March farmland must be a FarmBlock so vanilla crops plant");
        h.setBlock(pos, tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get());
        h.setBlock(pos.above(), Blocks.AIR);
        var shovel = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_SHOVEL);
        var flatten = new net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent(
                h.getBlockState(pos),
                new net.minecraft.world.item.context.UseOnContext(
                        h.getLevel(), player, net.minecraft.world.InteractionHand.MAIN_HAND, shovel, hit),
                net.neoforged.neoforge.common.ItemAbilities.SHOVEL_FLATTEN, true);
        tk.darrow.tribalpower.block.ModBlocks.flattenMarchSoil(flatten);
        h.assertTrue(flatten.getFinalState().is(tk.darrow.tribalpower.block.ModBlocks.MARCH_PATH.get()),
                "March grass with air above must shovel into March path");
        var path = new BlockPos(1, 2, 1);
        h.setBlock(path, tk.darrow.tribalpower.block.ModBlocks.MARCH_PATH.get());
        h.setBlock(path.above(), Blocks.STONE);
        h.getBlockState(path).tick(h.getLevel(), h.absolutePos(path), h.getLevel().random);
        h.assertTrue(h.getBlockState(path).is(tk.darrow.tribalpower.block.ModBlocks.MARCH_SOIL.get()),
                "Blocked March path must revert to March soil, not dirt");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LOG.get().defaultBlockState()
                        .hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS),
                "March logs must have an axis so trunks stand upright");
        var covered = new BlockPos(5, 2, 1);
        h.setBlock(covered, tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get());
        h.setBlock(covered.above(), Blocks.STONE);
        h.getBlockState(covered).randomTick(h.getLevel(), h.absolutePos(covered), h.getLevel().random);
        h.assertTrue(h.getBlockState(covered).is(tk.darrow.tribalpower.block.ModBlocks.MARCH_SOIL.get()),
                "Covered March grass must die to March soil, not dirt");
        h.setBlock(covered, tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get());
        h.setBlock(covered.above(), Blocks.AIR);
        h.setBlock(covered.above(2), Blocks.GLOWSTONE);
        h.setBlock(covered.above(), tk.darrow.tribalpower.block.ModBlocks.MARCH_SAPLING.get());
        h.assertTrue(h.getBlockState(covered.above()).getBlock() instanceof net.minecraft.world.level.block.SaplingBlock,
                "March saplings must be saplings so bone meal and grove work grow them");
        h.assertTrue(h.getBlockState(covered.above()).canSurvive(h.getLevel(), h.absolutePos(covered.above())),
                "A March sapling must take March grass");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_ORE.get() instanceof net.minecraft.world.level.block.DropExperienceBlock,
                "March ore must drop experience when mined");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LEAVES.get() instanceof net.minecraft.world.level.block.LeavesBlock,
                "March leaves must decay like vanilla leaves");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LEAVES.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.LEAVES),
                "March leaves must be in #minecraft:leaves so canopies count as leaves");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_PLANKS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.PLANKS),
                "March planks must be in #minecraft:planks so sticks and wooden recipes take them");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_SAPLING.get().defaultBlockState()
                        .hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.STAGE),
                "March saplings must have a growth stage");
        h.assertTrue(new net.minecraft.world.item.ItemStack(tk.darrow.tribalpower.item.ModItems.MARCH_COBBLE.get())
                        .is(net.minecraft.tags.ItemTags.STONE_CRAFTING_MATERIALS),
                "March cobble must craft furnaces and stone recipes");
        h.assertTrue(new net.minecraft.world.item.ItemStack(tk.darrow.tribalpower.item.ModItems.MARCH_COBBLE.get())
                        .is(net.minecraft.tags.ItemTags.STONE_TOOL_MATERIALS),
                "March cobble must craft stone tools");
        var stone = new BlockPos(6, 2, 1);
        h.setBlock(stone, tk.darrow.tribalpower.block.ModBlocks.MARCH_STONE.get());
        var pick = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE);
        var cobbleDrops = net.minecraft.world.level.block.Block.getDrops(
                h.getBlockState(stone), h.getLevel(), h.absolutePos(stone), null, player, pick);
        h.assertTrue(cobbleDrops.stream().anyMatch(s -> s.is(tk.darrow.tribalpower.item.ModItems.MARCH_COBBLE.get())),
                "March stone without silk must drop cobble");
        var grassDrop = new BlockPos(6, 2, 2);
        h.setBlock(grassDrop, tk.darrow.tribalpower.block.ModBlocks.MARCH_GRASS.get());
        var soilDrops = net.minecraft.world.level.block.Block.getDrops(
                h.getBlockState(grassDrop), h.getLevel(), h.absolutePos(grassDrop), null, player, shovel);
        h.assertTrue(soilDrops.stream().anyMatch(s -> s.is(tk.darrow.tribalpower.item.ModItems.MARCH_SOIL.get())),
                "March grass without silk must drop soil");
        var door = tk.darrow.tribalpower.block.ModBlocks.SPIRIT_DOOR.get();
        var facing = net.minecraft.world.level.block.HorizontalDirectionalBlock.FACING;
        var playerBox = new AABB(0.2, 0.0, 0.2, 0.8, 1.8, 0.8);
        h.setBlock(pos, door.defaultBlockState().setValue(facing, net.minecraft.core.Direction.NORTH));
        h.assertTrue(h.getBlockState(pos).getCollisionShape(h.getLevel(), h.absolutePos(pos))
                        .toAabbs().stream().noneMatch(box -> box.intersects(playerBox)),
                "A player must fit through a north Spirit Door");
        h.setBlock(pos, door.defaultBlockState().setValue(facing, net.minecraft.core.Direction.EAST));
        h.assertTrue(h.getBlockState(pos).getCollisionShape(h.getLevel(), h.absolutePos(pos))
                        .toAabbs().stream().noneMatch(box -> box.intersects(playerBox)),
                "A player must fit through an east Spirit Door");
        var floor = new BlockPos(4, 2, 5);
        var crystal = floor.above();
        h.setBlock(floor, tk.darrow.tribalpower.block.ModBlocks.MARCH_STONE.get());
        h.setBlock(crystal, tk.darrow.tribalpower.block.ModBlocks.MARCH_CRYSTAL.get());
        h.assertTrue(h.getBlockState(crystal).canSurvive(h.getLevel(), h.absolutePos(crystal)),
                "March Crystal must sit on a sturdy floor");
        h.setBlock(floor, Blocks.AIR);
        h.assertTrue(h.getBlockState(crystal).isAir(), "March Crystal must pop when its floor is gone");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_PATH.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.COMBINATION_STEP_SOUND_BLOCKS),
                "March path must blend step sounds like dirt path");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_MOSS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.DAMPENS_VIBRATIONS),
                "March moss must hush sculk like moss");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LOG.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.OVERWORLD_NATURAL_LOGS),
                "March logs must count as overworld logs");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LOG.get().defaultBlockState().ignitedByLava(),
                "March logs must catch from lava like oak");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_LEAVES.get().defaultBlockState().ignitedByLava(),
                "March leaves must catch from lava");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_MOSS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.MINEABLE_WITH_HOE),
                "March moss must take a hoe, like moss");
        h.assertTrue(tk.darrow.tribalpower.block.ModBlocks.MARCH_MOSS.get().defaultBlockState()
                        .is(net.minecraft.tags.BlockTags.OCCLUDES_VIBRATION_SIGNALS),
                "March moss must occlude sculk, like moss");
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void loreTabletRecordsReadsInPersistentData(GameTestHelper h) {
        var player = h.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        h.assertTrue(LoreTabletBlock.readCount(player) == 0, "A new player has read no tablets");
        h.assertTrue(LoreTabletBlock.markRead(player, 4), "First read of a tablet is new");
        h.assertTrue(!LoreTabletBlock.markRead(player, 4), "Re-reading the same tablet is not new");
        LoreTabletBlock.markRead(player, 11);
        h.assertTrue(LoreTabletBlock.readCount(player) == 2 && LoreTabletBlock.hasRead(player, 11) && !LoreTabletBlock.hasRead(player, 0),
                "The TribalTabletsRead bitmask must track exactly the tablets read");
        h.assertTrue(player.getPersistentData().getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG).getInt(LoreTabletBlock.READ_KEY) == ((1 << 4) | (1 << 11)),
                "Reads are stored under PlayerPersisted/TribalTabletsRead");
        h.succeed();
    }

    /** No structure carries the Seal-carvers' Rite: The Unsung drops it, and placing it gives that tablet. */
    @GameTest(template = "empty")
    public static void theUnsungDropsTheSealCarversRite(GameTestHelper h) {
        var level = h.getLevel();
        var unsung = MarchRegistry.THE_UNSUNG.get().create(level);
        h.assertTrue(unsung != null, "The Unsung must be creatable");
        var key = net.minecraft.resources.ResourceKey.create(Registries.LOOT_TABLE, ResourceLocation.parse("tribalpower:entities/the_unsung"));
        var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, unsung)
                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, h.absoluteVec(new net.minecraft.world.phys.Vec3(2, 2, 2)))
                .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DAMAGE_SOURCE, level.damageSources().generic())
                .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.ENTITY);
        List<ItemStack> drops = level.getServer().reloadableRegistries().getLootTable(key).getRandomItems(params);
        ItemStack tablet = drops.stream().filter(s -> s.is(MarchRegistry.LORE_TABLET_ITEM.get())).findFirst().orElse(ItemStack.EMPTY);
        h.assertTrue(!tablet.isEmpty(), "The Unsung must drop a Lore Tablet, dropped " + drops);

        BlockPos pos = new BlockPos(2, 2, 2);
        h.setBlock(pos, MarchRegistry.LORE_TABLET.get());
        net.minecraft.world.item.BlockItem.updateCustomBlockEntityTag(level, null, h.absolutePos(pos), tablet);
        var placed = (tk.darrow.tribalpower.world.structure.LoreTabletBlockEntity) level.getBlockEntity(h.absolutePos(pos));
        h.assertTrue(placed.tablet() == 7, "The dropped tablet must place as tablet 7, the Seal-carvers' Rite, but was " + placed.tablet());
        h.succeed();
    }
}
