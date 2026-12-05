package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.rewards.RewardModifier.Stat;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 4.49.1: the raid XP cap and the XP level window never cut XP from conversions (players pay loot or currency for it).
 * Kohaj's live case (2026-12-04): «Забутий король» Normal L20 at class level 22, base 185, hardcore +25%, frozen ground
 * +15%, speed run +10%, items to XP +80%, cap 203 (next level 2,025 ÷ 10).
 */
class RaidXpCapConversionTest {

    private static RewardPayout kohaj() {
        List<RewardModifier> modifiers = List.of(
            RewardModifier.increased(Stat.XP, 0.25, "hardcore", "Hardcore"),
            RewardModifier.increased(Stat.XP, 0.15, "frozen_ground", "Frozen ground"),
            RewardModifier.increased(Stat.XP, 0.10, "speed_run", "Speed run"),
            // items_to_xp: 1 loot roll converted at 0.8 → +80% XP
            new RewardModifier(Stat.LOOT, RewardModifier.Kind.CONVERT, 0.8, "items_to_xp", "Items to XP"));
        return RewardPayout.compute(1, 0, 185, modifiers, true, RandomSource.create(1));
    }

    @Test
    void conversionIsPaidOnTopOfTheCappedXp() {
        RewardPayout payout = kohaj();
        assertTrue(payout.lootConverted());
        assertEquals(278, payout.normalXp(), "185 × 1.5");
        assertEquals(148, payout.conversionXp(), "185 × 0.8");
        RewardPayout capped = payout.withXpCap(203);
        assertEquals(203 + 148, capped.xp(), "the cap limits base and bonuses only; the conversion is paid in full");
        // The cap line comes before the conversion line in the breakdown.
        List<String> sources = capped.modifiers().stream().filter(m -> m.stat() == Stat.XP).map(RewardModifier::source).toList();
        assertTrue(sources.indexOf("raid_xp_cap") < sources.indexOf("convert:loot"), sources.toString());
    }

    @Test
    void baseOnlyCapLetsEveryBonusCount() {
        RewardPayout payout = kohaj();
        // base 185 is under the cap 203, so nothing is cut: every bonus counts.
        assertEquals(payout.xp(), payout.withXpCap(203, true).xp());
        // A cap under the base: 150 × 1.5 = 225, plus the conversion.
        assertEquals(225 + 148, payout.withXpCap(150, true).xp());
    }

    @Test
    void windowSparesConversionsToo() {
        RewardPayout payout = kohaj();
        assertEquals(148, payout.withXpShare(0.0, "xp_level_window", XpLevelWindow.NAME_KEY + "|12").xp(),
            "10+ levels above: normal XP 0, the bought conversion XP stays");
        assertEquals(69 + 148, payout.withXpShare(0.25, "xp_level_window", XpLevelWindow.NAME_KEY + "|7").xp());
        // Cap, then window, as the payout does it.
        assertEquals(50 + 148, payout.withXpCap(203).withXpShare(0.25, "xp_level_window", XpLevelWindow.NAME_KEY + "|7").xp());
    }

    @Test
    void noConversionBehavesAsBefore() {
        RewardPayout plain = RewardPayout.compute(0, 0, 185, List.of(
            RewardModifier.increased(Stat.XP, 0.25, "hardcore", "Hardcore")), true, RandomSource.create(1));
        assertEquals(231, plain.xp());
        assertEquals(0, plain.conversionXp());
        assertEquals(203, plain.withXpCap(203).xp());
    }

    /** 4.49.2 (LeDok 2026-12-05): a winner who gets no XP keeps the loot instead of converting it into nothing. */
    @Test
    void noXpMeansNoConversion() {
        var config = new net.ledok.arenas_ld.config.ArenasLdConfig.XpLevelWindowConfig();
        List<RewardModifier> modifiers = List.of(
            RewardModifier.increased(Stat.XP, 0.25, "hardcore", "Hardcore"),
            new RewardModifier(Stat.LOOT, RewardModifier.Kind.CONVERT, 0.8, "items_to_xp", "Items to XP"));
        // 12 levels above: share 0, so the conversion is dropped and the loot rolls stay.
        List<RewardModifier> over = XpLevelWindow.conversionsFor(config, modifiers, "raid", 32, 20);
        assertEquals(1, over.size());
        RewardPayout payout = RewardPayout.compute(1, 0, 185, over, true, RandomSource.create(1));
        assertTrue(!payout.lootConverted());
        assertEquals(1, payout.rolls());
        assertEquals(0, payout.withXpShare(0.0, "xp_level_window", XpLevelWindow.NAME_KEY + "|12").xp());
        // 7 levels above (share 0.25) and level-matched: the conversion stays.
        assertEquals(modifiers, XpLevelWindow.conversionsFor(config, modifiers, "raid", 27, 20));
        assertEquals(modifiers, XpLevelWindow.conversionsFor(config, modifiers, "dungeon", 20, 20));
        // Unknown class level: unchanged.
        assertEquals(modifiers, XpLevelWindow.conversionsFor(config, modifiers, "raid", -1, 20));
    }
}
