package tk.darrow.tribalpower.tribe;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.MoveTowardsRestrictionGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;

import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import tk.darrow.tribalpower.api.pulse.PulseHandler;
import tk.darrow.tribalpower.blockentity.DrumheartBlockEntity;
import tk.darrow.tribalpower.blockentity.LeyCollectorBlockEntity;
import tk.darrow.tribalpower.blockentity.PulseResonatorBlockEntity;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Tribal Kin: one entity type, tribe + role data. Neutral, never despawns, lives within 16 blocks of its camp anchor.
 * NBT: {@code Tribe} int 0-8, {@code Role} string ELDER|DRUMMER|HUNTER|WEAVER, {@code Anchor} long (optional).
 */
public class TribalKinEntity extends PathfinderMob implements Merchant {
    public static final String NBT_TRIBE = TribeDefinition.NBT_KEY;
    public static final String NBT_ROLE = "Role";
    public static final String NBT_ANCHOR = "Anchor";
    public static final String NBT_STALL = "Stall";
    public static final String NBT_STALL_ID = "StallId";
    public static final int WANDER_RADIUS = 16;
    public static final int STALL_RADIUS = 2;
    public static final int HUNT_RADIUS = 12;
    public static final byte EVENT_BEAT = 64;
    /** The camp's anger reaches this far; one conditions object, since the goal asks every tick while a Hunter is angry. */
    private static final int ANGER_RANGE = 24;
    private static final TargetingConditions ANGER_CONDITIONS = TargetingConditions.forCombat().range(ANGER_RANGE);
    /** Weaver loom goal: search radius around the anchor, cooldown window (ticks) and working time at the loom. */
    public static final int LOOM_RADIUS = 12;
    public static final int LOOM_COOLDOWN_MIN = 800, LOOM_COOLDOWN_MAX = 1800;
    public static final int LOOM_WORK_TICKS = 120;

    private static final EntityDataAccessor<Integer> TRIBE = SynchedEntityData.defineId(TribalKinEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> ROLE = SynchedEntityData.defineId(TribalKinEntity.class, EntityDataSerializers.INT);
    /** True while a Weaver stands at a loom; the model raises the arms into the weaving pose. */
    private static final EntityDataAccessor<Boolean> WORKING = SynchedEntityData.defineId(TribalKinEntity.class, EntityDataSerializers.BOOLEAN);

    @Nullable private BlockPos anchor;
    private boolean stall;
    private String stallId = DockShop.DEFAULT_STALL;
    private int drumTimer;
    @Nullable private UUID angerTarget;
    private long angerUntil;
    @Nullable private Player tradingPlayer;
    @Nullable private MerchantOffers offers;
    /** Rank the current {@link #offers} were built for; offers are rebuilt only when the customer's rank differs. */
    @Nullable private TribeRank offersRank;
    /** Uses spent per entry of {@link TribeDefinition#trades()}; persisted so closing the screen does not restock. */
    private int[] tradeUses = new int[0];
    private final Map<ResourceLocation, Integer> stallUses = new HashMap<>();
    private List<DockShop.Listing> stallTable = List.of();
    private List<DockShop.Listing> stallListings = List.of();
    /** Minecraft day of the last restock: like villagers, Elders restock once per day. */
    private long restockDay = -1;
    /** Client-side beat animation countdown. */
    public int beatTicks;

    public TribalKinEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        setPersistenceRequired();
        xpReward = 0;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 30.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.28D)
                .add(Attributes.FOLLOW_RANGE, 24.0D)
                .add(Attributes.ATTACK_DAMAGE, 4.0D)
                .add(Attributes.ARMOR, 2.0D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(TRIBE, 0);
        builder.define(ROLE, KinRole.WEAVER.ordinal());
        builder.define(WORKING, false);
    }

    // ---- data ----

    public TribeDefinition tribe() { return TribeDefinition.byOrdinal(entityData.get(TRIBE)); }
    public void setTribe(TribeDefinition tribe) { entityData.set(TRIBE, tribe.ordinal()); }
    public KinRole role() { return KinRole.byOrdinal(entityData.get(ROLE)); }
    public void setRole(KinRole role) { entityData.set(ROLE, role.ordinal()); }
    public boolean isWorking() { return entityData.get(WORKING); }
    public void setWorking(boolean working) { entityData.set(WORKING, working); }
    public BlockPos anchor() { return anchor == null ? blockPosition() : anchor; }
    public void setAnchor(BlockPos pos) { anchor = pos.immutable(); restrictTo(anchor, wanderRadius()); }
    public boolean stall() { return stall; }
    public void setStall(boolean value) { stall = value; if (anchor != null) restrictTo(anchor, wanderRadius()); }
    public String stallId() { return stallId == null || stallId.isBlank() ? DockShop.DEFAULT_STALL : stallId; }
    public void setStallId(String id) {
        String next = id == null || id.isBlank() ? DockShop.DEFAULT_STALL : id;
        if (!stallId().equals(next)) { stallId = next; offers = null; }
    }
    public int wanderRadius() { return stall ? STALL_RADIUS : festival ? FESTIVAL_RADIUS : WANDER_RADIUS; }
    /** On the tribe's festival day the Kin keep to the hearth. */
    private static final int FESTIVAL_RADIUS = 5;
    private boolean festival;

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new TradeGoal());
        goalSelector.addGoal(2, new MeleeAttackGoal(this, 1.1D, true) {
            @Override public boolean canUse() { return role() == KinRole.HUNTER && super.canUse(); }
        });
        goalSelector.addGoal(2, new LoomGoal());
        goalSelector.addGoal(3, new MoveTowardsRestrictionGoal(this, 1.0D));
        goalSelector.addGoal(4, new WaterAvoidingRandomStrollGoal(this, 0.7D) {
            @Override public boolean canUse() { return !stall() && super.canUse(); }
        });
        goalSelector.addGoal(5, new LookAtPlayerGoal(this, Player.class, 8.0F));
        goalSelector.addGoal(6, new RandomLookAroundGoal(this));
        targetSelector.addGoal(1, new AngerTargetGoal());
        targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Monster.class, 10, true, false,
                e -> role() == KinRole.HUNTER && tk.darrow.tribalpower.familiar.FamiliarRoster.hostile(e) && e.distanceToSqr(this) <= HUNT_RADIUS * HUNT_RADIUS) {
            // Only Hunters hunt: the Elders, Drummers and Weavers skip the monster search over the follow range entirely.
            @Override public boolean canUse() { return role() == KinRole.HUNTER && super.canUse(); }
        });
    }

    @Override
    public SpawnGroupData finalizeSpawn(ServerLevelAccessor level, net.minecraft.world.DifficultyInstance difficulty,
                                        MobSpawnType reason, @Nullable SpawnGroupData data) {
        if (anchor == null) setAnchor(blockPosition());
        if (stall() && tradingPlayer instanceof ServerPlayer customer && stallTable != DockShop.listings()) {
            if (busyTrading()) customer.closeContainer();
        }
        return super.finalizeSpawn(level, difficulty, reason, data);
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) {
            if (beatTicks > 0) beatTicks--;
            return;
        }
        if (anchor == null) setAnchor(blockPosition());
        if (tickCount % 200 == 0 && tk.darrow.tribalpower.event.Festivals.active(tribe(), level()) != festival) {
            festival = !festival;
            restrictTo(anchor, wanderRadius());
        }
        else if (!hasRestriction()) restrictTo(anchor, wanderRadius());
        if (role() == KinRole.DRUMMER && ++drumTimer >= tk.darrow.tribalpower.config.TribalConfig.kinDrumIntervalTicks()) {
            drumTimer = random.nextInt(20);
            drum();
        }
        if (angerTarget != null && level().getGameTime() > angerUntil) { angerTarget = null; setTarget(null); }
    }

    /** Drummer beat: basedrum note, tribe-coloured ring and kinDrumPulse into each generator within kinDrumRadius (TribalConfig). */
    public void drum() {
        if (!(level() instanceof ServerLevel server)) return;
        server.playSound(null, blockPosition(), tk.darrow.tribalpower.sound.ModSounds.KIN_DRUM.get(), SoundSource.NEUTRAL, 0.8F, 0.85F);
        server.broadcastEntityEvent(this, EVENT_BEAT);
        DustParticleOptions dust = new DustParticleOptions(tribe().particleColour(), 0.9F);
        double phase = server.getGameTime() * 0.05;
        for (int i = 0; i < 12; i++) {
            double a = phase + i * Math.PI * 2 / 12;
            server.sendParticles(dust, getX() + Math.cos(a) * 1.4, getY() + 0.3, getZ() + Math.sin(a) * 1.4, 1, 0, 0, 0, 0);
        }
        BlockPos origin = blockPosition();
        // The drummers walk with the camp, so this beat runs wherever they wander: read the loaded chunks'
        // block-entity maps rather than probing all 4,913 positions of the cube.
        int pulse = tk.darrow.tribalpower.config.TribalConfig.kinDrumPulse();
        for (BlockEntity be : tk.darrow.tribalpower.lattice.LatticeNetwork.blockEntitiesAround(server, origin, tk.darrow.tribalpower.config.TribalConfig.kinDrumRadius())) {
            if (be instanceof PulseHandler handler && (be instanceof DrumheartBlockEntity
                    || be instanceof LeyCollectorBlockEntity || be instanceof PulseResonatorBlockEntity))
                handler.insertPulse(pulse, false);
        }
        tk.darrow.tribalpower.lattice.Keeping.livingBeat(server, origin);
    }

    @Override
    public void handleEntityEvent(byte id) {
        if (id == EVENT_BEAT) beatTicks = 10;
        else super.handleEntityEvent(id);
    }

    /** 0..1 beat animation progress for the model. */
    public float beatProgress(float partial) {
        return beatTicks <= 0 ? 0 : Math.max(0, (beatTicks - partial) / 10F);
    }

    // ---- anger: hurting Kin turns the camp's Hunters on the attacker for 60 s ----

    public void setAngryAt(@Nullable LivingEntity target, int ticks) {
        if (target == null) { angerTarget = null; return; }
        angerTarget = target.getUUID();
        angerUntil = level().getGameTime() + ticks;
        if (role() == KinRole.HUNTER) setTarget(target);
    }

    public boolean isAngryAt(Entity entity) {
        return angerTarget != null && angerTarget.equals(entity.getUUID()) && level().getGameTime() <= angerUntil;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean hurt = super.hurt(source, amount);
        if (hurt && !level().isClientSide && source.getEntity() instanceof ServerPlayer player && !player.isCreative()) {
            TribeStanding.add(player, tribe(), TribeStanding.lossHurtKin());
            for (TribalKinEntity kin : level().getEntitiesOfClass(TribalKinEntity.class, getBoundingBox().inflate(24),
                    k -> k.tribe() == tribe()))
                kin.setAngryAt(player, TribeStanding.hunterAngerTicks());
        }
        return hurt;
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        return (role() == KinRole.HUNTER || isAngryAt(target)) && super.canAttack(target);
    }

    // ---- interaction ----

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (level().isClientSide) return InteractionResult.SUCCESS;
        if (!(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
        TribeDefinition tribe = tribe();
        if (!TribeHooks.hasMet(sp, tribe)) {
            TribeHooks.markMet(sp, tribe);
            sp.sendSystemMessage(Component.translatable("message.tribalpower.kin.greeting", tribe.displayNameComponent())
                    .withStyle(TribeStanding.colour(tribe)));
            sp.sendSystemMessage(tribe.marginComponent().withStyle(net.minecraft.ChatFormatting.ITALIC, net.minecraft.ChatFormatting.GRAY));
        }
        TribeRank rank = TribeRank.of(tk.darrow.tribalpower.camp.identity.CampStanding.effectiveStanding(sp, tribe));
        if (stall() && role() == KinRole.ELDER) {
            if (!busyTrading()) {
                sp.sendSystemMessage(Component.translatable("message.tribalpower.kin.stall.line1", tribe.displayNameComponent()));
                sp.sendSystemMessage(Component.translatable("message.tribalpower.kin.stall.line2"));
                MerchantOffers offers = stallOffers();
                if (offers.isEmpty()) {
                    sp.displayClientMessage(Component.translatable("message.tribalpower.kin.stall.empty"), true);
                    return InteractionResult.CONSUME;
                }
                setTradingPlayer(sp);
                openTradingScreen(sp, Component.translatable("entity.tribalpower.tribal_kin.stall", tribe.displayNameComponent()), 0);
            }
            return InteractionResult.CONSUME;
        }
        if (role() == KinRole.ELDER) {
            if (tk.darrow.tribalpower.quest.DialogueSession.talks(this) && !busyTrading()
                    && tk.darrow.tribalpower.quest.DialogueSession.begin(sp, this)) {
                grantMarkIfVoice(sp, tribe, rank);
                return InteractionResult.CONSUME;
            }
            if (rank == TribeRank.VOICE) {
                TribeStandingSavedData data = TribeStandingSavedData.get(sp.server);
                if (!data.hasMark(sp.getUUID(), tribe)) {
                    data.grantMark(sp.getUUID(), tribe);
                    ItemStack mark = tribe.stamped(TribeRegistry.TRIBE_MARK.get());
                    tk.darrow.tribalpower.item.SpiritgearHelper.give(sp, mark);
                    sp.sendSystemMessage(Component.translatable("message.tribalpower.kin.mark", tribe.displayNameComponent())
                            .withStyle(TribeStanding.colour(tribe)));
                    tk.darrow.tribalpower.camp.CampHooks.award(sp.serverLevel(), sp.getUUID(), "tribes/mark");
                    CodexUnlocksPayload.sync(sp);
                }
            }
            if (!busyTrading()) {
                MerchantOffers offers = offersFor(rank);
                if (offers.isEmpty()) {
                    sp.displayClientMessage(Component.translatable("message.tribalpower.kin.stranger", tribe.displayNameComponent()), true);
                    return InteractionResult.CONSUME;
                }
                setTradingPlayer(sp);
                openTradingScreen(sp, Component.translatable("entity.tribalpower.tribal_kin.elder", tribe.displayNameComponent()), rank.ordinal());
            }
            return InteractionResult.CONSUME;
        }
        sp.sendSystemMessage(Component.translatable("dialogue.tribalpower." + tribe.id() + "." + role().id()).withStyle(net.minecraft.ChatFormatting.ITALIC).withStyle(TribeStanding.colour(tribe)));
        sp.displayClientMessage(Component.translatable("message.tribalpower.kin.role." + role().id(),
                tribe.displayNameComponent(), Component.translatable(rank.translationKey())), true);
        return InteractionResult.CONSUME;
    }

    private void grantMarkIfVoice(ServerPlayer sp, TribeDefinition tribe, TribeRank rank) {
        if (rank != TribeRank.VOICE) return;
        TribeStandingSavedData data = TribeStandingSavedData.get(sp.server);
        if (data.hasMark(sp.getUUID(), tribe)) return;
        data.grantMark(sp.getUUID(), tribe);
        tk.darrow.tribalpower.item.SpiritgearHelper.give(sp, tribe.stamped(TribeRegistry.TRIBE_MARK.get()));
        sp.sendSystemMessage(Component.translatable("message.tribalpower.kin.mark", tribe.displayNameComponent()).withStyle(TribeStanding.colour(tribe)));
        tk.darrow.tribalpower.camp.CampHooks.award(sp.serverLevel(), sp.getUUID(), "tribes/mark");
        CodexUnlocksPayload.sync(sp);
    }

    /**
     * Whether a customer still has this Kin's counter open. A customer who left, died, or closed the screen without
     * the Kin noticing (a Kin without AI never runs its trade goal) is forgotten here, so the Kin talks again.
     */
    private boolean busyTrading() {
        Player p = getTradingPlayer();
        if (p == null) return false;
        if (!p.isAlive() || p.isSpectator() || !(p.containerMenu instanceof net.minecraft.world.inventory.MerchantMenu) || distanceToSqr(p) > 64) {
            setTradingPlayer(null);
            return false;
        }
        return true;
    }

    /** Opens the Elder's counter for a player, from a conversation. */
    public void openTrades(ServerPlayer sp) {
        if (busyTrading()) return;
        TribeRank rank = TribeRank.of(tk.darrow.tribalpower.camp.identity.CampStanding.effectiveStanding(sp, tribe()));
        MerchantOffers offers = stall() ? stallOffers() : offersFor(rank);
        if (offers.isEmpty()) {
            sp.displayClientMessage(Component.translatable("message.tribalpower.kin.stranger", tribe().displayNameComponent()), true);
            return;
        }
        setTradingPlayer(sp);
        openTradingScreen(sp, Component.translatable("entity.tribalpower.tribal_kin.elder", tribe().displayNameComponent()), rank.ordinal());
    }

    // ---- Merchant ----

    /** Fresh offers for {@code rank} with no uses spent (does not touch the Elder's persisted stock). */
    public MerchantOffers buildOffers(TribeRank rank) {
        return buildOffers(rank, new int[0]);
    }

    private MerchantOffers buildOffers(TribeRank rank, int[] uses) {
        MerchantOffers list = new MerchantOffers();
        List<TribeDefinition.Offer> all = tribe().trades();
        for (int i = 0; i < all.size(); i++) {
            TribeDefinition.Offer spec = all.get(i);
            if (rank.ordinal() < spec.rank().ordinal()) continue;
            ItemStack cost = spec.cost().get();
            Optional<ItemCost> costB = spec.costB() == null ? Optional.empty()
                    : Optional.of(new ItemCost(spec.costB().get().getItem(), spec.costB().get().getCount()));
            int used = i < uses.length ? Math.min(uses[i], spec.maxUses()) : 0;
            list.add(new MerchantOffer(new ItemCost(cost.getItem(), cost.getCount()), costB, spec.result().get(), used, spec.maxUses(), 2, 0.05F));
        }
        return list;
    }

    /** Stall stock follows each datapack listing's resource ID and restocks with the day. */
    public MerchantOffers stallOffers() {
        long day = level().getDayTime() / 24000L;
        if (restockDay != day) {
            restockDay = day;
            tradeUses = new int[0];
            stallUses.clear();
            offers = null;
        }
        var table = DockShop.listings();
        if (offers == null || offersRank != null || stallTable != table) {
            stallTable = table;
            stallListings = table.stream().filter(listing -> listing.stall().equals(stallId())).toList();
            // Old saves only know the sorted position. Resolve it against the first available table.
            if (tradeUses.length > 0 && !stallListings.isEmpty()) {
                for (int i = 0; i < Math.min(tradeUses.length, stallListings.size()); i++) {
                    if (tradeUses[i] > 0) stallUses.putIfAbsent(stallListings.get(i).id(), tradeUses[i]);
                }
                tradeUses = new int[0];
            }
            offers = new MerchantOffers();
            for (var listing : stallListings)
                offers.add(listing.offer(stallUses.getOrDefault(listing.id(), 0)));
            offersRank = null;
        }
        return offers;
    }

    /**
     * The Elder's stock for a customer of {@code rank}: uses spent survive closing the screen, saving and reloading,
     * and rank changes (the same six offers are just filtered); stock restocks once per Minecraft day.
     */
    public MerchantOffers offersFor(TribeRank rank) {
        if (stall()) return stallOffers();
        int count = tribe().trades().size();
        if (tradeUses.length != count) tradeUses = Arrays.copyOf(tradeUses, count);
        long day = level().getDayTime() / 24000L;
        if (restockDay != day) { restockDay = day; Arrays.fill(tradeUses, 0); offers = null; }
        if (offers == null || offersRank != rank) { offers = buildOffers(rank, tradeUses); offersRank = rank; }
        return offers;
    }

    /** Index into {@link TribeDefinition#trades()} of a live offer, or -1. */
    private int tradeIndex(MerchantOffer offer) {
        if (offers == null) return -1;
        int slot = offers.indexOf(offer);
        if (slot < 0 || offersRank == null) return -1;
        List<TribeDefinition.Offer> all = tribe().trades();
        for (int i = 0, seen = 0; i < all.size(); i++) {
            if (offersRank.ordinal() < all.get(i).rank().ordinal()) continue;
            if (seen++ == slot) return i;
        }
        return -1;
    }

    @Override public void setTradingPlayer(@Nullable Player player) { tradingPlayer = player; }
    @Override @Nullable public Player getTradingPlayer() { return tradingPlayer; }
    // As AbstractVillager: dropping the customer invalidates the open MerchantMenu, which then closes.
    @Override public void die(DamageSource cause) { super.die(cause); setTradingPlayer(null); }
    @Override public void remove(RemovalReason reason) { setTradingPlayer(null); super.remove(reason); }

    @Override
    public MerchantOffers getOffers() {
        if (stall() && !level().isClientSide && (offers == null || tradingPlayer == null)) return stallOffers();
        if (offers == null) return offersFor(offersRank == null ? TribeRank.STRANGER : offersRank);
        return offers;
    }

    @Override public void overrideOffers(MerchantOffers offers) { this.offers = offers; }

    @Override
    public void notifyTrade(MerchantOffer offer) {
        offer.increaseUses();
        if (stall()) {
            int slot = offers == null ? -1 : offers.indexOf(offer);
            if (slot >= 0 && slot < stallListings.size()) stallUses.put(stallListings.get(slot).id(), offer.getUses());
            return;
        }
        int index = tradeIndex(offer);
        if (index >= 0 && index < tradeUses.length) tradeUses[index] = offer.getUses();
        if (tradingPlayer instanceof ServerPlayer sp) {
            TribeStanding.add(sp, tribe(), TribeStanding.gainTrade());
        }
    }

    @Override public void notifyTradeUpdated(ItemStack stack) { ambientSoundTime = -getAmbientSoundInterval(); }
    @Override public int getVillagerXp() { return 0; }
    @Override public void overrideXp(int xp) {}
    @Override public boolean showProgressBar() { return false; }
    @Override public SoundEvent getNotifyTradeSound() { return tk.darrow.tribalpower.sound.ModSounds.KIN_YES.get(); }
    @Override public boolean isClientSide() { return level().isClientSide; }

    // ---- persistence ----

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt(NBT_TRIBE, tribe().ordinal());
        tag.putString(NBT_ROLE, role().name());
        if (anchor != null) tag.putLong(NBT_ANCHOR, anchor.asLong());
        tag.putBoolean(NBT_STALL, stall);
        tag.putString(NBT_STALL_ID, stallId());
        tag.putIntArray("TradeUses", tradeUses);
        if (stall()) {
            var uses = new CompoundTag();
            stallUses.forEach((id, count) -> uses.putInt(id.toString(), count));
            tag.put("StallUses", uses);
        }
        tag.putLong("RestockDay", restockDay);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        setTribe(TribeDefinition.byOrdinal(tag.getInt(NBT_TRIBE)));
        if (tag.contains(NBT_ROLE, net.minecraft.nbt.Tag.TAG_STRING)) setRole(KinRole.byName(tag.getString(NBT_ROLE)));
        else if (tag.contains(NBT_ROLE)) setRole(KinRole.byOrdinal(tag.getInt(NBT_ROLE)));
        if (tag.contains(NBT_ANCHOR)) setAnchor(BlockPos.of(tag.getLong(NBT_ANCHOR)));
        setStall(tag.getBoolean(NBT_STALL));
        if (tag.contains(NBT_STALL_ID, net.minecraft.nbt.Tag.TAG_STRING)) setStallId(tag.getString(NBT_STALL_ID));
        tradeUses = tag.getIntArray("TradeUses").clone();
        stallUses.clear();
        var uses = tag.getCompound("StallUses");
        for (String key : uses.getAllKeys()) {
            ResourceLocation id = ResourceLocation.tryParse(key);
            int count = uses.getInt(key);
            if (id != null && count > 0) stallUses.put(id, count);
        }
        restockDay = tag.contains("RestockDay") ? tag.getLong("RestockDay") : -1;
        offers = null;
    }

    @Override public boolean removeWhenFarAway(double distance) { return false; }
    @Override protected boolean shouldDespawnInPeaceful() { return false; }
    @Override public boolean isPersistenceRequired() { return true; }
    @Override protected SoundEvent getHurtSound(DamageSource source) { return tk.darrow.tribalpower.sound.ModSounds.KIN.get("hurt").get(); }
    @Override protected SoundEvent getDeathSound() { return tk.darrow.tribalpower.sound.ModSounds.KIN.get("death").get(); }
    @Override public int getAmbientSoundInterval() { return 240; }
    @Override protected SoundEvent getAmbientSound() { return role() == KinRole.DRUMMER ? null : tk.darrow.tribalpower.sound.ModSounds.KIN.get("ambient").get(); }

    @Override
    public Component getTypeName() {
        return Component.translatable("entity.tribalpower.tribal_kin." + role().id(), tribe().displayNameComponent());
    }

    // ---- goals ----

    /** Elders stand still and face their customer while a trade screen is open. */
    private final class TradeGoal extends Goal {
        TradeGoal() { setFlags(EnumSet.of(Flag.JUMP, Flag.MOVE)); }
        @Override public boolean canUse() {
            Player p = getTradingPlayer();
            return isAlive() && p != null && p.isAlive() && !p.isSpectator() && p.containerMenu instanceof net.minecraft.world.inventory.MerchantMenu
                    && distanceToSqr(p) <= 16 && !isInWater();
        }
        @Override public void start() { getNavigation().stop(); }
        @Override public void stop() { setTradingPlayer(null); }
        @Override public void tick() { Player p = getTradingPlayer(); if (p != null) getLookControl().setLookAt(p, 30F, 30F); }
    }

    /**
     * Weavers walk to the nearest loom (or Song Bench) within {@link #LOOM_RADIUS} of the camp anchor every 40-90 s
     * and work it for six seconds: a soft loom sound, arms in the weaving pose ({@link #isWorking()}).
     */
    private final class LoomGoal extends Goal {
        private int cooldown = 200 + random.nextInt(400);
        @Nullable private BlockPos loom;
        private int walkTicks, workTicks, soundTicks;

        LoomGoal() { setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK)); }

        @Override public boolean canUse() {
            if (role() != KinRole.WEAVER || getTradingPlayer() != null || isInWater() || getTarget() != null) return false;
            if (--cooldown > 0) return false;
            cooldown = 100;
            loom = findLoom();
            return loom != null;
        }

        @Override public boolean canContinueToUse() {
            return loom != null && isAlive() && role() == KinRole.WEAVER && workTicks < LOOM_WORK_TICKS && walkTicks < 400
                    && isLoom(level().getBlockState(loom)) && getTarget() == null;
        }

        @Override public void start() { walkTicks = 0; workTicks = 0; soundTicks = 0; getNavigation().moveTo(loom.getX() + 0.5, loom.getY(), loom.getZ() + 0.5, 0.75D); }

        @Override public void stop() {
            if (workTicks > 0 && level() instanceof ServerLevel server)
                server.playSound(null, loom, tk.darrow.tribalpower.sound.ModSounds.KIN_LOOM.get(), SoundSource.NEUTRAL, 0.45F, 1.0F);
            setWorking(false);
            getNavigation().stop();
            loom = null;
            cooldown = LOOM_COOLDOWN_MIN + random.nextInt(LOOM_COOLDOWN_MAX - LOOM_COOLDOWN_MIN + 1);
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override public void tick() {
            if (loom == null) return;
            getLookControl().setLookAt(loom.getX() + 0.5, loom.getY() + 0.6, loom.getZ() + 0.5, 30F, 30F);
            if (workTicks == 0 && distanceToSqr(loom.getX() + 0.5, loom.getY(), loom.getZ() + 0.5) > 2.6 * 2.6) {
                walkTicks++;
                if (getNavigation().isDone()) getNavigation().moveTo(loom.getX() + 0.5, loom.getY(), loom.getZ() + 0.5, 0.75D);
                return;
            }
            if (workTicks == 0) { getNavigation().stop(); setWorking(true); }
            workTicks++;
            if (++soundTicks >= 30 && level() instanceof ServerLevel server) {
                soundTicks = 0;
                server.playSound(null, loom, tk.darrow.tribalpower.sound.ModSounds.KIN_LOOM.get(), SoundSource.NEUTRAL, 0.35F, 0.9F + random.nextFloat() * 0.2F);
            }
        }

        private boolean isLoom(net.minecraft.world.level.block.state.BlockState state) {
            return state.is(net.minecraft.world.level.block.Blocks.LOOM) || state.is(tk.darrow.tribalpower.block.ModBlocks.SONG_BENCH.get());
        }

        /** Nearest vanilla loom to the anchor within {@link #LOOM_RADIUS}; a Song Bench only when no loom exists. */
        @Nullable private BlockPos findLoom() {
            BlockPos origin = anchor();
            BlockPos best = null, bench = null;
            double bestDist = Double.MAX_VALUE, benchDist = Double.MAX_VALUE;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            for (int dx = -LOOM_RADIUS; dx <= LOOM_RADIUS; dx++)
                for (int dy = -3; dy <= 3; dy++)
                    for (int dz = -LOOM_RADIUS; dz <= LOOM_RADIUS; dz++) {
                        cursor.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                        if (!level().hasChunkAt(cursor)) continue;
                        net.minecraft.world.level.block.state.BlockState state = level().getBlockState(cursor);
                        double d = cursor.distSqr(origin);
                        if (state.is(net.minecraft.world.level.block.Blocks.LOOM)) { if (d < bestDist) { bestDist = d; best = cursor.immutable(); } }
                        else if (state.is(tk.darrow.tribalpower.block.ModBlocks.SONG_BENCH.get()) && d < benchDist) { benchDist = d; bench = cursor.immutable(); }
                    }
            return best != null ? best : bench;
        }
    }

    /** Targets the player the camp is angry at while the anger timer runs. */
    private final class AngerTargetGoal extends TargetGoal {
        AngerTargetGoal() { super(TribalKinEntity.this, false, false); setFlags(EnumSet.of(Flag.TARGET)); }
        @Override public boolean canUse() {
            if (role() != KinRole.HUNTER || angerTarget == null || level().getGameTime() > angerUntil) return false;
            Player p = level().getPlayerByUUID(angerTarget);
            if (p == null || !p.isAlive() || p.isCreative() || p.isSpectator() || distanceToSqr(p) > ANGER_RANGE * ANGER_RANGE) return false;
            return ANGER_CONDITIONS.test(TribalKinEntity.this, p);
        }
        @Override public void start() { setTarget(angerTarget == null ? null : level().getPlayerByUUID(angerTarget)); super.start(); }
        @Override public boolean canContinueToUse() { return canUse() && super.canContinueToUse(); }
    }

    /** Camp-wide search helper used by hooks. */
    public static AABB campBox(BlockPos center, double radius) { return new AABB(center).inflate(radius); }
}
