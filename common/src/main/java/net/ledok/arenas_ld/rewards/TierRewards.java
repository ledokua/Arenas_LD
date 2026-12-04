package net.ledok.arenas_ld.rewards;

import java.util.List;

/**
 * What one tier pays each winner on a completion, the same for dungeons and raids. It is a view of the tier's
 * reward fields ({@code TierConfig.rewards()}, {@code RaidTierConfig.rewards()}), not saved on its own: the tier
 * codecs keep their own keys ({@code perPlayerLootTable}, {@code rewardCurrency}, {@code skillExperiencePerWin},
 * {@code rewardCommands}), so live controllers and the admin screens' data load exactly as before.
 *
 * <p>Everything that pays a completion ({@link CompletionPayout}, the reward dry run) reads these four values
 * through this record, so a dungeon and a raid with the same numbers pay the same.
 *
 * @param lootTable     loot table id rolled per winner; empty = no loot
 * @param currency      Economy_LD currency per winner before modifiers; 0 = none
 * @param skillXp       Puffish skills XP per winner before modifiers; 0 = none
 * @param commands      commands run as the server on the win (see {@link net.ledok.arenas_ld.util.RewardCommands})
 * @param runLevel      the tier's run level (4.49.0, for the XP level window); -1 = unknown
 */
public record TierRewards(String lootTable, long currency, int skillXp, List<String> commands, int runLevel) {
    /** A tier that pays nothing. */
    public static final TierRewards NONE = new TierRewards("", 0L, 0, List.of());

    /** Without a run level (the shape before 4.49.0). */
    public TierRewards(String lootTable, long currency, int skillXp, List<String> commands) {
        this(lootTable, currency, skillXp, commands, -1);
    }

    public TierRewards {
        lootTable = lootTable == null ? "" : lootTable;
        commands = commands == null ? List.of() : List.copyOf(commands);
    }

    /** Whether the tier names a loot table (rolled or not, the Rewards tab then shows a loot line). */
    public boolean hasLoot() {
        return !lootTable.isEmpty();
    }
}
