package net.ledok.arenas_ld.rewards;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What each player has claimed from the gated pools of the {@link RewardTable reward tables} (4.47.0): the tiers a
 * {@code first_clear} pool already paid on, how often a {@code weekly_limit} pool paid this week, and how many
 * completions in a row a {@code pity} pool paid nothing.
 *
 * <p>Keyed by player, then by {@code <activity>#<pool id>}: a pool keeps its claims when the file is reordered (the
 * loader refuses a gated pool without an id for that reason), and two activities sharing one file count apart.
 * Only gated pools write here, so a server without them keeps an empty file. World {@link SavedData} like
 * {@link net.ledok.arenas_ld.util.PlayerStatsStore}.
 *
 * <p>A SavedData is written at world save, so a crash between a payout and the next save would forget a claim. For a
 * first clear (a showcase item that must pay once) that would mean a second copy, so {@link #saveNow} writes the
 * file right after a payout that made one. The item must be saved with the claim: the payout writes online winners'
 * player files at the same moment (an offline winner's item is in the Economy inbox, saved outside the world), so a
 * crash can't keep the claim while the inventory rolls back. Weekly counts and pity misses only drift by one run and
 * wait for the save.
 */
public final class RewardClaims extends SavedData {
    private static final String DATA_ID = "arenas_ld_reward_claims";
    private static final String KEY_LIST = "players";
    private static final String KEY_UUID = "uuid";
    private static final String KEY_CLAIMS = "claims";

    /**
     * The week a weekly limit counts in: it starts Monday 00:00 in the server's own time zone (the zone its daily
     * restart and players' "this week" live in), and is stored as that Monday's epoch day.
     */
    public static long currentWeek() {
        return LocalDate.now(ZoneId.systemDefault()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toEpochDay();
    }

    /** The day the current week's limits reset, for the skip line ("resets 2026-12-07"). */
    public static LocalDate nextReset() {
        return LocalDate.ofEpochDay(currentWeek()).plusWeeks(1);
    }

    /**
     * One player's claims on one pool.
     *
     * @param firstClears the tiers a first-clear pool already paid on
     * @param week        the week {@link #weekCount} belongs to ({@link #currentWeek}); an older week counts as 0
     * @param weekCount   how often the pool paid in {@code week}
     * @param misses      completions in a row the pool paid nothing (pity), reset when it pays
     */
    public record Claim(Set<DifficultyTier> firstClears, long week, int weekCount, int misses) {
        public static final Claim EMPTY = new Claim(Set.of(), 0, 0, 0);

        public Claim {
            firstClears = firstClears.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(firstClears));
        }

        static final Codec<Claim> CODEC = RecordCodecBuilder.create(i -> i.group(
            DifficultyTier.CODEC.listOf().optionalFieldOf("first_clears", List.of()).<Set<DifficultyTier>>xmap(
                list -> list.isEmpty() ? Set.of() : EnumSet.copyOf(list), List::copyOf).forGetter(Claim::firstClears),
            Codec.LONG.optionalFieldOf("week", 0L).forGetter(Claim::week),
            Codec.INT.optionalFieldOf("week_count", 0).forGetter(Claim::weekCount),
            Codec.INT.optionalFieldOf("misses", 0).forGetter(Claim::misses)
        ).apply(i, Claim::new));

        /** How often the pool paid in {@code week} (0 once a new week started). */
        public int countIn(long currentWeek) {
            return week == currentWeek ? weekCount : 0;
        }

        boolean isEmpty() {
            return firstClears.isEmpty() && weekCount == 0 && misses == 0;
        }
    }

    private static final Factory<RewardClaims> FACTORY = new Factory<>(RewardClaims::new, RewardClaims::load, null);

    private final Map<UUID, Map<String, Claim>> claims = new HashMap<>();

    public static RewardClaims get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_ID);
    }

    /** The claim key of a pool: {@code <activity>#<pool id>}. */
    public static String key(ResourceLocation activity, String poolId) {
        return activity + "#" + poolId;
    }

    public Claim claim(UUID player, String key) {
        Map<String, Claim> mine = claims.get(player);
        return mine == null ? Claim.EMPTY : mine.getOrDefault(key, Claim.EMPTY);
    }

    /** Every claim of {@code player}, key order (the admin list). */
    public Map<String, Claim> claims(UUID player) {
        Map<String, Claim> mine = claims.get(player);
        return mine == null ? Map.of() : new TreeMap<>(mine);
    }

    private void put(UUID player, String key, Claim claim) {
        if (claim.isEmpty()) {
            Map<String, Claim> mine = claims.get(player);
            if (mine != null) {
                mine.remove(key);
                if (mine.isEmpty()) {
                    claims.remove(player);
                }
            }
        } else {
            claims.computeIfAbsent(player, u -> new LinkedHashMap<>()).put(key, claim);
        }
        setDirty();
    }

    /**
     * The pool paid {@code player}: the first clear of {@code tier} is taken (when {@code firstClear}), the week's
     * count goes up and the pity counter starts over.
     */
    public void paid(UUID player, String key, DifficultyTier tier, boolean firstClear) {
        Claim old = claim(player, key);
        long week = currentWeek();
        Set<DifficultyTier> clears = old.firstClears();
        if (firstClear && !clears.contains(tier)) {
            EnumSet<DifficultyTier> more = clears.isEmpty() ? EnumSet.noneOf(DifficultyTier.class) : EnumSet.copyOf(clears);
            more.add(tier);
            clears = more;
        }
        put(player, key, new Claim(clears, week, old.countIn(week) + 1, 0));
    }

    /** The pool applied but paid {@code player} nothing (its chance failed or the draws rounded to none). */
    public void missed(UUID player, String key) {
        Claim old = claim(player, key);
        put(player, key, new Claim(old.firstClears(), old.week(), old.weekCount(), old.misses() + 1));
    }

    /**
     * Staff forgets claims ({@code /arenasld activity rewards reset}): every claim of {@code player} (null: of every
     * player), or only those of {@code activity}, or only that one pool.
     *
     * @return how many pool claims were removed
     */
    public int reset(@Nullable UUID player, @Nullable ResourceLocation activity, @Nullable String poolId) {
        int removed = 0;
        for (var players = claims.entrySet().iterator(); players.hasNext(); ) {
            var entry = players.next();
            if (player != null && !player.equals(entry.getKey())) {
                continue;
            }
            for (var keys = entry.getValue().keySet().iterator(); keys.hasNext(); ) {
                String key = keys.next();
                if (activity == null || (poolId == null ? key.startsWith(activity + "#") : key.equals(key(activity, poolId)))) {
                    keys.remove();
                    removed++;
                }
            }
            if (entry.getValue().isEmpty()) {
                players.remove();
            }
        }
        if (removed > 0) {
            setDirty();
        }
        return removed;
    }

    /** How many players have any claim (the "everyone" reset's preview). */
    public int playerCount() {
        return claims.size();
    }

    /**
     * Writes this file now instead of at the next world save (see the class note). A few hundred bytes, written only
     * after a payout that took a first clear; a failure is logged and the normal save still follows.
     */
    public void saveNow(MinecraftServer server) {
        try {
            // The overworld's data folder, where DimensionDataStorage keeps it.
            File file = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(DATA_ID + ".dat").toFile();
            save(file, server.registryAccess());
        } catch (RuntimeException e) {
            ArenasLdMod.LOGGER.warn("[Arenas] Could not write the reward claims early; the world save writes them", e);
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Map.Entry<UUID, Map<String, Claim>> entry : claims.entrySet()) {
            CompoundTag element = new CompoundTag();
            element.putUUID(KEY_UUID, entry.getKey());
            CompoundTag pools = new CompoundTag();
            for (Map.Entry<String, Claim> claim : entry.getValue().entrySet()) {
                Claim.CODEC.encodeStart(NbtOps.INSTANCE, claim.getValue()).result()
                    .ifPresent(encoded -> pools.put(claim.getKey(), encoded));
            }
            element.put(KEY_CLAIMS, pools);
            list.add(element);
        }
        tag.put(KEY_LIST, list);
        return tag;
    }

    private static RewardClaims load(CompoundTag tag, HolderLookup.Provider registries) {
        RewardClaims store = new RewardClaims();
        ListTag list = tag.getList(KEY_LIST, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag element = list.getCompound(i);
            if (!element.hasUUID(KEY_UUID)) {
                continue;
            }
            UUID uuid = element.getUUID(KEY_UUID);
            CompoundTag pools = element.getCompound(KEY_CLAIMS);
            Map<String, Claim> mine = new LinkedHashMap<>();
            for (String key : pools.getAllKeys()) {
                Claim.CODEC.parse(NbtOps.INSTANCE, pools.get(key)).result().ifPresent(c -> mine.put(key, c));
            }
            if (!mine.isEmpty()) {
                store.claims.put(uuid, mine);
            }
        }
        return store;
    }
}
