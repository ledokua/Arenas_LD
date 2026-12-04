package net.ledok.arenas_ld.rewards;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * A data-driven completion reward file ({@code data/<ns>/arenas_ld/reward_tables/<path>.json}, loaded by
 * {@link RewardTables}): extra pools a won dungeon or raid of the bound activities pays each winner, on top of
 * (or, with {@link #replaceTierLoot}, instead of) the tier's own loot table.
 *
 * <p>Why files and not one more controller field: the rewards then live in the pack repo, survive a
 * controller that was broken and re-placed, and one file can serve several dungeons. The tier's currency, XP and
 * reward commands keep coming from the controller; a table only adds items.
 *
 * <p>Pools are not scaled by default: a guaranteed chase item (one Void Thorn on Nightmare) is never doubled by
 * hardcore or halved by the rental cut. A pool with {@code scaled: true} takes the run's loot multipliers (the
 * same "more"/"increased" loot modifiers the base rolls get), but never flat "+N rolls" bonuses or loot-to-XP
 * conversions: those belong to the tier's own rolls.
 *
 * @param activities      the activity ids this table pays for; empty = the file's own id
 * @param replaceTierLoot for a tier this table has a pool for, skip the tier's own loot table (currency, XP and
 *                        commands still pay); off = the pools add to it
 * @param pools           what is paid, in file order
 */
public record RewardTable(List<ResourceLocation> activities, boolean replaceTierLoot, List<Pool> pools) {
    /** Most draws one pool may make per winner, so a typo ("rolls": 1000) can't flood an inventory. */
    public static final double MAX_POOL_ROLLS = 64;

    public RewardTable {
        activities = List.copyOf(activities);
        pools = List.copyOf(pools);
    }

    /**
     * One pool. Each winner gets {@code rolls} draws (a fraction is a chance at one more), each draw rolling
     * {@code lootTable} and handing out {@code items}; {@code chance} first decides whether the pool pays at all.
     *
     * @param id        a name for logs and the Rewards tab; blank = "pool N"; a gated pool's claims are saved under it
     * @param tiers     the tiers it pays on; empty = every tier
     * @param lootTable a loot table rolled per draw, or empty
     * @param items     exact stacks handed out per draw (components kept), or none
     * @param rolls     draws per winner, 0 to {@link #MAX_POOL_ROLLS}
     * @param chance    the chance the pool pays at all, 0 to 1
     * @param scaled    the draws take the run's loot multipliers
     * @param firstClear  pays each player once per tier, on the first completion it pays at all ({@link RewardClaims})
     * @param weeklyLimit pays each player at most this often per week (Monday, server time); 0 = no limit
     * @param pity        after this many completions in a row that the pool paid a player nothing, the next one pays at
     *                    least one draw; 0 = off
     * @param requiresContribution a contribution floor: a winner below it gets {@link ContributionGate#belowFactor} of
     *                    the draws (0 = none); empty = everyone pays alike
     * @param distribution who the pool pays: every winner, or only the top damage dealer
     */
    public record Pool(String id, Set<DifficultyTier> tiers, Optional<ResourceLocation> lootTable, List<ItemStack> items,
                       double rolls, double chance, boolean scaled, boolean firstClear, int weeklyLimit, int pity,
                       Optional<ContributionGate> requiresContribution, Distribution distribution) {
        /** An ungated pool (no first clear, weekly limit or pity). */
        public Pool(String id, Set<DifficultyTier> tiers, Optional<ResourceLocation> lootTable, List<ItemStack> items,
                    double rolls, double chance, boolean scaled) {
            this(id, tiers, lootTable, items, rolls, chance, scaled, false, 0, 0);
        }

        /** A pool every winner gets alike (no contribution floor, no top-damage distribution). */
        public Pool(String id, Set<DifficultyTier> tiers, Optional<ResourceLocation> lootTable, List<ItemStack> items,
                    double rolls, double chance, boolean scaled, boolean firstClear, int weeklyLimit, int pity) {
            this(id, tiers, lootTable, items, rolls, chance, scaled, firstClear, weeklyLimit, pity, Optional.empty(),
                Distribution.EACH);
        }

        public Pool {
            id = id == null ? "" : id;
            requiresContribution = requiresContribution == null ? Optional.empty() : requiresContribution;
            distribution = distribution == null ? Distribution.EACH : distribution;
            tiers = tiers.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(tiers));
            List<ItemStack> copies = new ArrayList<>(items.size());
            for (ItemStack stack : items) {
                copies.add(stack.copy());
            }
            items = List.copyOf(copies);
        }

        /** Whether this pool reads or writes {@link RewardClaims} (all three options are opt-in per pool). */
        public boolean gated() {
            return firstClear || weeklyLimit > 0 || pity > 0;
        }

        public boolean appliesTo(DifficultyTier tier) {
            return tiers.isEmpty() || tiers.contains(tier);
        }

        /** Fresh copies of the exact stacks, safe to hand out (the table's own stay untouched). */
        public List<ItemStack> itemCopies() {
            List<ItemStack> out = new ArrayList<>(items.size());
            for (ItemStack stack : items) {
                out.add(stack.copy());
            }
            return out;
        }

        /** The name shown for this pool: its id, else "pool N" by its place in the file. */
        public String displayName(int index) {
            return id.isBlank() ? "pool " + (index + 1) : id;
        }

        static final Codec<DifficultyTier> TIER = Codec.STRING.comapFlatMap(Pool::parseTier,
            tier -> tier.name().toLowerCase(Locale.ROOT));

        /** Unlike {@code DifficultyTier.CODEC} an unknown name fails, so a typo is a loud load error, not "normal". */
        private static DataResult<DifficultyTier> parseTier(String raw) {
            String name = raw.trim().toUpperCase(Locale.ROOT);
            // Raids call the top tier "legendary" in places; it is the same NIGHTMARE slot.
            if (name.equals("LEGENDARY")) {
                return DataResult.success(DifficultyTier.NIGHTMARE);
            }
            for (DifficultyTier tier : DifficultyTier.values()) {
                if (tier.name().equals(name)) {
                    return DataResult.success(tier);
                }
            }
            return DataResult.error(() -> "unknown tier '" + raw + "' (easy, normal, hard, nightmare)");
        }

        private static final Codec<Pool> RAW = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("id", "").forGetter(Pool::id),
            TIER.listOf().optionalFieldOf("tiers", List.of()).<Set<DifficultyTier>>xmap(
                list -> list.isEmpty() ? Set.of() : EnumSet.copyOf(list), List::copyOf).forGetter(Pool::tiers),
            ResourceLocation.CODEC.optionalFieldOf("loot_table").forGetter(Pool::lootTable),
            ItemStack.CODEC.listOf().optionalFieldOf("items", List.of()).forGetter(Pool::items),
            Codec.DOUBLE.optionalFieldOf("rolls", 1.0).forGetter(Pool::rolls),
            Codec.DOUBLE.optionalFieldOf("chance", 1.0).forGetter(Pool::chance),
            Codec.BOOL.optionalFieldOf("scaled", false).forGetter(Pool::scaled),
            Codec.BOOL.optionalFieldOf("first_clear", false).forGetter(Pool::firstClear),
            Codec.INT.optionalFieldOf("weekly_limit", 0).forGetter(Pool::weeklyLimit),
            Codec.INT.optionalFieldOf("pity", 0).forGetter(Pool::pity),
            ContributionGate.CODEC.optionalFieldOf("requires_contribution").forGetter(Pool::requiresContribution),
            Distribution.CODEC.optionalFieldOf("distribution", Distribution.EACH).forGetter(Pool::distribution)
        ).apply(i, Pool::new));

        public static final Codec<Pool> CODEC = RAW.validate(Pool::validate);

        private static DataResult<Pool> validate(Pool pool) {
            if (pool.lootTable().isEmpty() && pool.items().isEmpty()) {
                return DataResult.error(() -> "pool '" + pool.id() + "' has neither loot_table nor items");
            }
            if (!(pool.rolls() >= 0 && pool.rolls() <= MAX_POOL_ROLLS)) {
                return DataResult.error(() -> "pool '" + pool.id() + "': rolls must be 0 to " + (int) MAX_POOL_ROLLS);
            }
            if (!(pool.chance() >= 0 && pool.chance() <= 1)) {
                return DataResult.error(() -> "pool '" + pool.id() + "': chance must be 0 to 1");
            }
            if (pool.weeklyLimit() < 0 || pool.pity() < 0) {
                return DataResult.error(() -> "pool '" + pool.id() + "': weekly_limit and pity must be 0 or more");
            }
            // Claims are saved under the pool's id: "pool N" would hand a reordered file's claims to another pool.
            if (pool.gated() && pool.id().isBlank()) {
                return DataResult.error(() -> "a pool with first_clear, weekly_limit or pity needs an id");
            }
            return DataResult.success(pool);
        }
    }

    /** Who a pool pays. */
    public enum Distribution {
        /** Every winner rolls the pool (the default). */
        EACH("each"),
        /**
         * Only the winner who dealt the most damage rolls it (a raid's single showcase item); without run stats, a
         * random winner. Tanks and healers never win it, which is why it is opt-in per pool.
         */
        TOP_DAMAGE("top_damage");

        public final String id;

        Distribution(String id) {
            this.id = id;
        }

        static final Codec<Distribution> CODEC = Codec.STRING.comapFlatMap(raw -> {
            for (Distribution d : values()) {
                if (d.id.equals(raw.trim().toLowerCase(Locale.ROOT))) {
                    return DataResult.success(d);
                }
            }
            return DataResult.error(() -> "unknown distribution '" + raw + "' (each, top_damage)");
        }, d -> d.id);
    }

    /**
     * A pool's contribution floor ({@code requires_contribution}, 4.47.0): the minimum shares, any one of which is
     * enough (OR, so a tank, a healer and a damage dealer each have their own way in). Shares are relative to the other
     * winners ({@link Contribution.Shares}); 0 leaves a measure out. A measure the party has no data for is ignored, and
     * a winner with no stats at all always passes.
     *
     * <p>Soft by default: a winner below the floor gets {@code below_factor} (0.5) of the pool's expected draws, not
     * nothing, because the counters can't see everything a player did (crowd control, buffs, a hardcore player downed
     * early) and rental runs already pay less. {@code below_factor: 0} makes it a hard gate.
     */
    public record ContributionGate(double damageShare, double healingShare, double tankedShare, double aliveShare,
                                   double bossTimeShare, double belowFactor) {
        private static final Codec<ContributionGate> RAW = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.optionalFieldOf("damage_share", 0.0).forGetter(ContributionGate::damageShare),
            Codec.DOUBLE.optionalFieldOf("healing_share", 0.0).forGetter(ContributionGate::healingShare),
            Codec.DOUBLE.optionalFieldOf("tanked_share", 0.0).forGetter(ContributionGate::tankedShare),
            Codec.DOUBLE.optionalFieldOf("alive_share", 0.0).forGetter(ContributionGate::aliveShare),
            Codec.DOUBLE.optionalFieldOf("boss_time_share", 0.0).forGetter(ContributionGate::bossTimeShare),
            Codec.DOUBLE.optionalFieldOf("below_factor", 0.5).forGetter(ContributionGate::belowFactor)
        ).apply(i, ContributionGate::new));

        public static final Codec<ContributionGate> CODEC = RAW.validate(ContributionGate::validate);

        private static DataResult<ContributionGate> validate(ContributionGate gate) {
            double[] all = {gate.damageShare, gate.healingShare, gate.tankedShare, gate.aliveShare, gate.bossTimeShare,
                gate.belowFactor};
            for (double value : all) {
                if (!(value >= 0 && value <= 1)) {
                    return DataResult.error(() -> "requires_contribution: every share and below_factor must be 0 to 1");
                }
            }
            if (gate.damageShare + gate.healingShare + gate.tankedShare + gate.aliveShare + gate.bossTimeShare <= 0) {
                return DataResult.error(() -> "requires_contribution needs at least one share above 0 "
                    + "(damage_share, healing_share, tanked_share, alive_share, boss_time_share)");
            }
            return DataResult.success(gate);
        }

        /**
         * Whether {@code shares} meet the floor: any set measure with data at or above its minimum passes; with no
         * set measure having data (no stats, a measure nobody in the party has), everyone passes.
         */
        public boolean passes(Contribution.Shares shares) {
            boolean anyData = false;
            double[][] pairs = {{damageShare, shares.damage()}, {healingShare, shares.healing()},
                {tankedShare, shares.tanked()}, {aliveShare, shares.alive()}, {bossTimeShare, shares.bossTime()}};
            for (double[] pair : pairs) {
                if (pair[0] <= 0 || Double.isNaN(pair[1])) {
                    continue;
                }
                anyData = true;
                // A hair of float slack, so "0.25" is met by exactly a quarter of the damage.
                if (pair[1] + 1e-9 >= pair[0]) {
                    return true;
                }
            }
            return !anyData;
        }
    }

    private static final Codec<RewardTable> RAW = RecordCodecBuilder.create(i -> i.group(
        ResourceLocation.CODEC.listOf().optionalFieldOf("activities", List.of()).forGetter(RewardTable::activities),
        Codec.BOOL.optionalFieldOf("replace_tier_loot", false).forGetter(RewardTable::replaceTierLoot),
        Pool.CODEC.listOf().fieldOf("pools").forGetter(RewardTable::pools)
    ).apply(i, RewardTable::new));

    public static final Codec<RewardTable> CODEC = RAW.validate(RewardTable::validate);

    private static DataResult<RewardTable> validate(RewardTable table) {
        // Gated pools keep their claims under "<activity>#<pool id>": two with one id would share a weekly count, a
        // pity counter and first clears, and skip each other with no hint why. Ungated pools never write claims.
        Set<String> seen = new HashSet<>();
        for (Pool pool : table.pools()) {
            if (pool.gated() && !seen.add(pool.id())) {
                return DataResult.error(() -> "pool id '" + pool.id() + "' is used twice; gated pools need unique ids");
            }
        }
        return DataResult.success(table);
    }

    /** Whether any pool pays on {@code tier}. */
    public boolean hasPoolsFor(DifficultyTier tier) {
        for (Pool pool : pools) {
            if (pool.appliesTo(tier)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the tier's own loot table is skipped on {@code tier} (only where this table pays something). */
    public boolean replacesTierLoot(DifficultyTier tier) {
        return replaceTierLoot && hasPoolsFor(tier);
    }

    /** The pool loot tables for {@code tier} (null: every tier), for "possible drops". */
    public List<String> lootTables(@Nullable DifficultyTier tier) {
        List<String> out = new ArrayList<>();
        for (Pool pool : pools) {
            if (tier == null || pool.appliesTo(tier)) {
                pool.lootTable().ifPresent(id -> out.add(id.toString()));
            }
        }
        return out;
    }

    /** The exact pool stacks for {@code tier} (null: every tier), for "possible drops". */
    public List<ItemStack> fixedItems(@Nullable DifficultyTier tier) {
        List<ItemStack> out = new ArrayList<>();
        for (Pool pool : pools) {
            if (tier == null || pool.appliesTo(tier)) {
                out.addAll(pool.itemCopies());
            }
        }
        return out;
    }
}
