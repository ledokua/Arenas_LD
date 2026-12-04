package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.config.ArenasLdConfig;
import org.jetbrains.annotations.Nullable;

/**
 * The XP level window (4.49.0, LeDok 2026-12-04, after Dungeon Quest Reborn): a winner whose class level is above the
 * tier's run level gets a share of the XP — by default 0–4 levels above 100%, 5–9 above 25%, 10+ above 0%. Loot and
 * currency stay the same. Config {@code xp_level_window} (steps, applies_to "raid"/"dungeon"); applied after every reward
 * modifier, Prime and the raid pacing cap.
 */
public final class XpLevelWindow {
    /** The modifier's name key; its argument is the level gap. */
    public static final String NAME_KEY = "message.arenas_ld.reward.source.xp_level_window";

    private XpLevelWindow() {
    }

    /** Whether the window applies to {@code mode} ("raid", "dungeon"). */
    public static boolean appliesTo(String mode) {
        ArenasLdConfig.XpLevelWindowConfig config = ArenasLdConfig.getInstance().xp_level_window;
        return config != null && config.enabled && config.applies_to.contains(mode);
    }

    /** The XP share for a player {@code above} levels over the run level: the highest step reached, else 1. */
    public static double share(int above) {
        return share(ArenasLdConfig.getInstance().xp_level_window, above);
    }

    static double share(ArenasLdConfig.XpLevelWindowConfig config, int above) {
        if (config == null || !config.enabled || above <= 0) {
            return 1.0;
        }
        ArenasLdConfig.XpLevelWindowStep best = null;
        for (ArenasLdConfig.XpLevelWindowStep step : config.steps) {
            if (above >= step.above && (best == null || step.above > best.above)) {
                best = step;
            }
        }
        return best == null ? 1.0 : best.share;
    }

    /**
     * {@code payout} after the window for a winner at {@code classLevel} in a tier of {@code runLevel}; unchanged when
     * either is unknown (-1), the mode isn't covered, or the player isn't above the run level enough.
     */
    public static RewardPayout apply(RewardPayout payout, String mode, int classLevel, int runLevel) {
        if (classLevel < 0 || runLevel < 0 || !appliesTo(mode)) {
            return payout;
        }
        int above = classLevel - runLevel;
        double share = share(above);
        return payout.withXpShare(share, "xp_level_window", NAME_KEY + "|" + above);
    }

    /** The share a player at {@code classLevel} gets on a tier of {@code runLevel} in {@code mode}, or null when none applies. */
    @Nullable
    public static Double previewShare(String mode, int classLevel, int runLevel) {
        if (classLevel < 0 || runLevel < 0 || !appliesTo(mode)) {
            return null;
        }
        double share = share(classLevel - runLevel);
        return share >= 1.0 ? null : share;
    }
}
