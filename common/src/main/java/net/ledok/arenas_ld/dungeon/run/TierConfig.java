package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.List;

/**
 * Per-tier dungeon configuration. Owned by DungeonController, snapshotted onto a DungeonRun
 * at run start (so admin edits during a run don't affect that run).
 *
 * @param healthMultiplier scales max_health of every spawned mob (including the boss). Should be > 0.
 * @param damageMultiplier scales incoming damage to players in this run, applied via LivingEntityMixin. Should be > 0.
 * @param perPlayerLootTable loot table ID rolled per player on win. Empty string = no loot.
 * @param dungeonTimeSeconds total time for the run at this tier. Should be > 0.
 * @param enabled whether this tier appears in the lobby tier picker and can be selected.
 * @param rewardCurrency Economy_LD currency delivered to each loot-eligible player's inbox on win. 0 = none.
 * @param skillExperiencePerWin Puffish skills XP granted to each loot-eligible player on win. 0 = none.
 * @param allowBlockBreaking run players may break the run's breakable blocks ({@code run_breakable_blocks}).
 * @param rewardCommands commands run as the server on win (see {@link net.ledok.arenas_ld.util.RewardCommands}).
 * @param runLevel the tier's run level (rental kit cap, run records, lobby card), set by the admin; -1 = read it from
 *                 the loot table id ({@code level_N}, the shape before 4.47.0). See {@link #effectiveRunLevel()}.
 */
public record TierConfig(
    double healthMultiplier,
    double damageMultiplier,
    String perPlayerLootTable,
    int dungeonTimeSeconds,
    boolean enabled,
    long rewardCurrency,
    int skillExperiencePerWin,
    List<String> rewardCommands,
    boolean allowBlockBreaking,
    int runLevel
) {
    public TierConfig {
        rewardCommands = rewardCommands == null ? List.of() : List.copyOf(rewardCommands);
    }

    /** Highest run level an admin can set; well past any real level, it only stops typos. */
    public static final int MAX_RUN_LEVEL = 10_000;

    /*
     * No convenience constructor without runLevel on purpose: a field edit that rebuilt the record from its other
     * components would silently reset an explicit level to "parse". Change one field through a with-er instead.
     */

    /** A tier without block breaking (the shape before 4.23.0). */
    public TierConfig(double healthMultiplier, double damageMultiplier, String perPlayerLootTable,
                      int dungeonTimeSeconds, boolean enabled, long rewardCurrency, int skillExperiencePerWin,
                      List<String> rewardCommands) {
        this(healthMultiplier, damageMultiplier, perPlayerLootTable, dungeonTimeSeconds, enabled, rewardCurrency,
            skillExperiencePerWin, rewardCommands, false, -1);
    }

    /** A tier with no reward commands (the shape before 4.11.0). */
    public TierConfig(double healthMultiplier, double damageMultiplier, String perPlayerLootTable,
                      int dungeonTimeSeconds, boolean enabled, long rewardCurrency, int skillExperiencePerWin) {
        this(healthMultiplier, damageMultiplier, perPlayerLootTable, dungeonTimeSeconds, enabled, rewardCurrency,
            skillExperiencePerWin, List.of());
    }

    public static final TierConfig EASY_DEFAULT =
        new TierConfig(0.75, 0.75, "", 600, true, 0L, 100);
    public static final TierConfig NORMAL_DEFAULT =
        new TierConfig(1.0, 1.0, "", 600, true, 0L, 100);
    public static final TierConfig HARD_DEFAULT =
        new TierConfig(1.5, 1.5, "", 600, true, 0L, 100);
    public static final TierConfig NIGHTMARE_DEFAULT =
        new TierConfig(2.5, 2.5, "", 600, true, 0L, 100);

    public static final Codec<TierConfig> CODEC = RecordCodecBuilder.create(instance ->
        instance.group(
            Codec.DOUBLE.fieldOf("healthMultiplier").forGetter(TierConfig::healthMultiplier),
            Codec.DOUBLE.fieldOf("damageMultiplier").forGetter(TierConfig::damageMultiplier),
            Codec.STRING.fieldOf("perPlayerLootTable").forGetter(TierConfig::perPlayerLootTable),
            Codec.INT.fieldOf("dungeonTimeSeconds").forGetter(TierConfig::dungeonTimeSeconds),
            Codec.BOOL.optionalFieldOf("enabled", true).forGetter(TierConfig::enabled),
            Codec.LONG.optionalFieldOf("rewardCurrency", 0L).forGetter(TierConfig::rewardCurrency),
            Codec.INT.optionalFieldOf("skillExperiencePerWin", 100).forGetter(TierConfig::skillExperiencePerWin),
            Codec.STRING.listOf().optionalFieldOf("rewardCommands", List.of()).forGetter(TierConfig::rewardCommands),
            Codec.BOOL.optionalFieldOf("allowBlockBreaking", false).forGetter(TierConfig::allowBlockBreaking),
            // 4.47.0: -1 (missing in older saves) keeps the level_N parse, so nothing changes until an admin sets it.
            Codec.INT.optionalFieldOf("runLevel", -1).forGetter(TierConfig::runLevel)
        ).apply(instance, TierConfig::new)
    );

    /**
     * What this tier pays each winner, in the shape dungeons and raids share
     * (see {@link net.ledok.arenas_ld.rewards.CompletionPayout}).
     */
    public net.ledok.arenas_ld.rewards.TierRewards rewards() {
        return new net.ledok.arenas_ld.rewards.TierRewards(perPlayerLootTable, rewardCurrency, skillExperiencePerWin,
            rewardCommands, effectiveRunLevel());
    }

    /** This tier with other reward commands. */
    public TierConfig withRewardCommands(List<String> commands) {
        return new TierConfig(healthMultiplier, damageMultiplier, perPlayerLootTable, dungeonTimeSeconds, enabled,
            rewardCurrency, skillExperiencePerWin, commands, allowBlockBreaking, runLevel);
    }

    /** This tier with block breaking on or off. */
    public TierConfig withAllowBlockBreaking(boolean allow) {
        return new TierConfig(healthMultiplier, damageMultiplier, perPlayerLootTable, dungeonTimeSeconds, enabled,
            rewardCurrency, skillExperiencePerWin, rewardCommands, allow, runLevel);
    }

    /** This tier with an explicit run level; -1 (or any negative) = read it from the loot table id again. */
    public TierConfig withRunLevel(int level) {
        return new TierConfig(healthMultiplier, damageMultiplier, perPlayerLootTable, dungeonTimeSeconds, enabled,
            rewardCurrency, skillExperiencePerWin, rewardCommands, allowBlockBreaking, Math.max(-1, level));
    }

    /** The run level this tier stands for: the explicit one, else the loot table's {@code level_N}, else -1. */
    public int effectiveRunLevel() {
        return net.ledok.arenas_ld.stats.RunGear.levelFor(runLevel, perPlayerLootTable);
    }

    /**
     * Returns the built-in default configuration for the given tier.
     * Used by controllers on first placement to populate sane initial values.
     */
    public static TierConfig defaultFor(DifficultyTier tier) {
        return switch (tier) {
            case EASY -> EASY_DEFAULT;
            case NORMAL -> NORMAL_DEFAULT;
            case HARD -> HARD_DEFAULT;
            case NIGHTMARE -> NIGHTMARE_DEFAULT;
        };
    }
}
