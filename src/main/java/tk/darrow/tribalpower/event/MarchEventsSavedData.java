package tk.darrow.tribalpower.event;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import tk.darrow.tribalpower.api.pulse.Attunement;

/**
 * What the March is doing on its own: which weathers run and until when, which voice surges, when the last
 * rolls were, and who has joined which festival. Dirtied only when something changes.
 */
public class MarchEventsSavedData extends SavedData {
    public static final String FILE_ID = "tribalpower_march_events";
    private final long[] weatherUntil = new long[MarchWeather.values().length];
    /** When each weather sets in: announced at the roll, felt from here. Zero with no weather rolled. */
    private final long[] weatherFrom = new long[MarchWeather.values().length];
    private int surgeVoice = -1;
    private long surgeFrom, surgeUntil, lastSurgeEnd, lastWeatherRoll, lastFestivalDay = -1;
    private final Map<UUID, Set<Long>> festivals = new HashMap<>();

    /** One factory: the weather and surge are asked of this on every collector beat and March generator check. */
    private static final Factory<MarchEventsSavedData> FACTORY = new Factory<>(MarchEventsSavedData::new, MarchEventsSavedData::load);

    public static MarchEventsSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, FILE_ID);
    }

    // ---- weather ----
    public boolean weatherActive(MarchWeather weather, long now) { return weatherUntil[weather.ordinal()] > now && weatherFrom[weather.ordinal()] <= now; }
    /** Rolled and announced, not yet felt. */
    public boolean weatherPending(MarchWeather weather, long now) { return weatherUntil[weather.ordinal()] > now && weatherFrom[weather.ordinal()] > now; }
    public long weatherUntil(MarchWeather weather) { return weatherUntil[weather.ordinal()]; }
    public long weatherFrom(MarchWeather weather) { return weatherFrom[weather.ordinal()]; }
    /** A weather felt at once, until the given time. */
    public void setWeather(MarchWeather weather, long until) { setWeather(weather, 0, until); }
    /** A weather that sets in at {@code from} and runs until {@code until}. */
    public void setWeather(MarchWeather weather, long from, long until) { weatherFrom[weather.ordinal()] = from; weatherUntil[weather.ordinal()] = until; setDirty(); }
    public long lastWeatherRoll() { return lastWeatherRoll; }
    /**
     * Bookkeeping for the scheduler's once-per-check roll, set every five seconds. It rides along with the next
     * real change instead of dirtying the file itself: a stale value after a restart only means the first check
     * rolls, which it would have anyway, since checks are a whole {@code CHECK} apart.
     */
    public void setLastWeatherRoll(long at) { lastWeatherRoll = at; }

    /** Drops weathers that have run out; true when any did. */
    public boolean expireWeather(long now) {
        boolean changed = false;
        for (int i = 0; i < weatherUntil.length; i++)
            if (weatherUntil[i] != 0 && weatherUntil[i] <= now) { weatherUntil[i] = 0; weatherFrom[i] = 0; changed = true; }
        if (changed) setDirty();
        return changed;
    }

    // ---- surge ----
    public Attunement surgeVoice(long now) { return surgeVoice >= 0 && surgeUntil > now && surgeFrom <= now ? Attunement.values()[surgeVoice] : null; }
    /** The voice of a surge rolled and announced but not yet running, or null. */
    public Attunement surgePending(long now) { return surgeVoice >= 0 && surgeUntil > now && surgeFrom > now ? Attunement.values()[surgeVoice] : null; }
    public long surgeUntil() { return surgeUntil; }
    public long surgeFrom() { return surgeFrom; }
    public long lastSurgeEnd() { return lastSurgeEnd; }
    /** A surge running at once. */
    public void setSurge(Attunement voice, long until) { setSurge(voice, 0, until); }
    public void setSurge(Attunement voice, long from, long until) {
        surgeVoice = voice == null ? -1 : voice.ordinal();
        surgeFrom = from;
        surgeUntil = until;
        setDirty();
    }
    /** Ends a surge that has run out; true when one did. */
    public boolean expireSurge(long now) {
        if (surgeVoice < 0 || surgeUntil > now) return false;
        surgeVoice = -1;
        lastSurgeEnd = now;
        setDirty();
        return true;
    }
    public void setLastSurgeEnd(long at) { lastSurgeEnd = at; setDirty(); }

    // ---- festivals ----
    public long lastFestivalDay() { return lastFestivalDay; }
    public void setLastFestivalDay(long day) { lastFestivalDay = day; setDirty(); }
    // five bits for the slot: the nine tribes' joins sit below 16 and their feasts at tribe + 16, so a feast key
    // can never collide with a join key of an odd day the way a four-bit slot let it
    private static long festivalKey(int tribe, long day) { return (day << 5) | (tribe & 31); }
    public boolean joined(UUID player, int tribe, long day) {
        Set<Long> set = festivals.get(player);
        return set != null && set.contains(festivalKey(tribe, day));
    }
    public boolean join(UUID player, int tribe, long day) {
        Set<Long> set = festivals.computeIfAbsent(player, k -> new HashSet<>());
        boolean added = set.add(festivalKey(tribe, day));
        // keys older than a whole cycle can never be asked about again
        long oldest = day - Math.max(9, tk.darrow.tribalpower.config.TribalConfig.festivalCycleDays()) - 1;
        boolean pruned = set.removeIf(key -> (key >> 5) < oldest);
        if (added || pruned) setDirty();
        return added;
    }

    public static MarchEventsSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        MarchEventsSavedData data = new MarchEventsSavedData();
        long[] until = tag.getLongArray("Weather");
        System.arraycopy(until, 0, data.weatherUntil, 0, Math.min(until.length, data.weatherUntil.length));
        int voice = tag.contains("SurgeVoice") ? tag.getInt("SurgeVoice") : -1;
        data.surgeVoice = voice >= 0 && voice < Attunement.values().length ? voice : -1;
        data.surgeUntil = tag.getLong("SurgeUntil");
        data.surgeFrom = tag.getLong("SurgeFrom");
        long[] from = tag.getLongArray("WeatherFrom");
        System.arraycopy(from, 0, data.weatherFrom, 0, Math.min(from.length, data.weatherFrom.length));
        data.lastSurgeEnd = tag.getLong("LastSurgeEnd");
        data.lastWeatherRoll = tag.getLong("LastWeatherRoll");
        data.lastFestivalDay = tag.contains("LastFestivalDay") ? tag.getLong("LastFestivalDay") : -1;
        boolean unversioned = !tag.contains("FestivalKeyBits");
        for (Tag entry : tag.getList("Festivals", Tag.TAG_COMPOUND)) {
            CompoundTag record = (CompoundTag) entry;
            if (!record.hasUUID("Player")) continue;
            Set<Long> set = new HashSet<>();
            for (long key : record.getLongArray("Joined")) set.add(key);
            if (unversioned) recoverLegacyFestival(set, data.lastFestivalDay);
            data.festivals.put(NbtUtils.loadUUID(record.get("Player")), set);
        }
        if (unversioned && !data.festivals.isEmpty()) data.setDirty();
        return data;
    }

    /**
     * Both the old four-bit and the first five-bit saves were unversioned. Preserve the five-bit
     * history and recover a claim for the last festival day only when its five-bit date is outside
     * the recent claim window. On odd days an old join and feast shared a key, so credit the join.
     */
    private static void recoverLegacyFestival(Set<Long> claims, long day) {
        if (day < 0) return;
        var tribe = Festivals.scheduledTribe(day);
        if (tribe == null) return;
        long oldJoin = (day << 4) | tribe.ordinal();
        long oldest = day - Math.max(9, tk.darrow.tribalpower.config.TribalConfig.festivalCycleDays()) - 1;
        if ((oldJoin >> 5) < oldest && claims.contains(oldJoin))
            claims.add(festivalKey(tribe.ordinal(), day));
        if ((day & 1) == 0) {
            long oldFeast = oldJoin | 16;
            if ((oldFeast >> 5) < oldest && claims.contains(oldFeast))
                claims.add(festivalKey(tribe.ordinal() + 16, day));
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLongArray("Weather", weatherUntil.clone());
        tag.putInt("SurgeVoice", surgeVoice);
        tag.putLong("SurgeUntil", surgeUntil);
        tag.putLong("SurgeFrom", surgeFrom);
        tag.putLongArray("WeatherFrom", weatherFrom.clone());
        tag.putLong("LastSurgeEnd", lastSurgeEnd);
        tag.putLong("LastWeatherRoll", lastWeatherRoll);
        tag.putLong("LastFestivalDay", lastFestivalDay);
        tag.putInt("FestivalKeyBits", 5);
        ListTag list = new ListTag();
        for (var entry : festivals.entrySet()) {
            CompoundTag record = new CompoundTag();
            record.put("Player", NbtUtils.createUUID(entry.getKey()));
            record.putLongArray("Joined", entry.getValue().stream().mapToLong(Long::longValue).toArray());
            list.add(record);
        }
        tag.put("Festivals", list);
        return tag;
    }
}
