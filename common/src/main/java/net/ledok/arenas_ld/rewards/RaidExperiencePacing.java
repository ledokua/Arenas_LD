package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.config.ArenasLdConfig;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.puffish.skillsmod.api.Category;
import net.puffish.skillsmod.api.Experience;
import net.puffish.skillsmod.api.SkillsAPI;
import org.jetbrains.annotations.Nullable;

/**
 * Raid XP pacing and the player's class level (4.49.0). First shipped as the live hotfix 4.48.0-raid-xp.1 (built outside
 * this repo, 2026-12-03), ported here unchanged: a raid win pays at most what takes a level-matched player
 * {@code raid_xp_min_wins_per_level} wins to level up, after every reward modifier and conversion. Needs Puffish Skills
 * (callers check it is loaded): the class tree is {@code puffish_skills_tree_id}.
 */
public final class RaidExperiencePacing {
    private RaidExperiencePacing() {
    }

    /**
     * {@code payout} capped for {@code player}'s current class level, or for {@code previewLevel} when there is no player
     * (the reward dry run); unchanged when pacing is off or the class tree isn't there.
     */
    public static RewardPayout limit(RewardPayout payout, @Nullable ServerPlayer player, int previewLevel) {
        int wins = ArenasLdConfig.getInstance().raid_xp_min_wins_per_level;
        if (wins < 2 || payout.xp() <= 0 || (player == null && previewLevel < 0)) {
            return payout;
        }
        Experience experience = experience();
        if (experience == null) {
            return payout;
        }
        int required = player == null ? experience.getRequired(previewLevel)
            : experience.getRequired(player, experience.getLevel(player));
        return payout.withXpCap(maximumXp(required, wins),
            "base".equals(ArenasLdConfig.getInstance().raid_xp_cap_applies_to));
    }

    /** The player's class level on the configured tree, or -1 when it can't be read. */
    public static int classLevel(ServerPlayer player) {
        Experience experience = experience();
        return experience == null ? -1 : experience.getLevel(player);
    }

    @Nullable
    private static Experience experience() {
        ResourceLocation categoryId = ResourceLocation.tryParse(ArenasLdConfig.getInstance().puffish_skills_tree_id);
        if (categoryId == null) {
            return null;
        }
        return SkillsAPI.getCategory(categoryId).flatMap(Category::getExperience).orElse(null);
    }

    /** The most one win may pay so that win N levels up and N−1 wins stay below the threshold. */
    static int maximumXp(int required, int wins) {
        if (required <= 0) {
            return 0;
        }
        return Math.min(Math.ceilDiv(required, wins), (required - 1) / (wins - 1));
    }
}
