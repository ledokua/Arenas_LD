package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.config.ArenasLdConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.49.0: the XP level window (LeDok's numbers) and the raid XP pacing ported from the live 4.48.0-raid-xp.1 hotfix. */
class XpLevelWindowTest {

    @Test
    void defaultStepsMatchLeDoksNumbers() {
        ArenasLdConfig.XpLevelWindowConfig config = new ArenasLdConfig.XpLevelWindowConfig();
        assertEquals(1.0, XpLevelWindow.share(config, 0));
        assertEquals(1.0, XpLevelWindow.share(config, 4));
        assertEquals(0.25, XpLevelWindow.share(config, 5));
        assertEquals(0.25, XpLevelWindow.share(config, 9));
        assertEquals(0.0, XpLevelWindow.share(config, 10));
        assertEquals(0.0, XpLevelWindow.share(config, 40));
        assertEquals(1.0, XpLevelWindow.share(config, -6), "below the run level pays full XP");
        config.enabled = false;
        assertEquals(1.0, XpLevelWindow.share(config, 20), "off: full XP");
    }

    @Test
    void shareCutsOnlyXp() {
        RewardPayout original = new RewardPayout(3, 5, 5, 1000, 1500, 4000, 8000, List.of(), false, false);
        RewardPayout quarter = original.withXpShare(0.25, "xp_level_window", XpLevelWindow.NAME_KEY + "|7");
        assertEquals(2000, quarter.xp());
        assertEquals(1500, quarter.currency());
        assertEquals(5, quarter.rolls());
        assertTrue(quarter.modifiers().stream().anyMatch(m -> m.source().equals("xp_level_window")));
        assertEquals(0, original.withXpShare(0.0, "xp_level_window", XpLevelWindow.NAME_KEY + "|12").xp());
        assertSame(original, original.withXpShare(1.0, "xp_level_window", "x"), "a full share changes nothing");
    }

    @Test
    void raidCapMatchesTheLiveHotfix() {
        // The hotfix's own smoke check: level 45 needs 30,755 XP; with 5 wins per level the cap is 6,151.
        assertEquals(6151, RaidExperiencePacing.maximumXp(30755, 5));
        // Live runs 10 wins per level.
        int cap = RaidExperiencePacing.maximumXp(30755, 10);
        assertTrue(cap * 9 < 30755 && cap * 10 >= 30755, "win 10 levels up, win 9 does not: " + cap);
        assertEquals(0, RaidExperiencePacing.maximumXp(0, 10));
        RewardPayout original = new RewardPayout(3, 5, 5, 1000, 1500, 5126, 19000, List.of(), true, false);
        RewardPayout limited = original.withXpCap(6151);
        assertEquals(6151, limited.xp());
        assertEquals(1500, limited.currency());
        assertEquals(5, limited.rolls());
        assertTrue(limited.lootConverted());
        assertSame(limited, limited.withXpCap(8000));
        assertEquals(0, limited.withXpCap(0).xp());
    }
}
