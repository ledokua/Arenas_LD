package net.ledok.arenas_ld.rewards;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 4.61.0 (audit M15): a winner who can't be paid XP keeps the loot and currency a "to XP" modifier would take. */
class OfflineConversionTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final List<RewardModifier> TO_XP = List.of(
        new RewardModifier(RewardModifier.Stat.LOOT, RewardModifier.Kind.CONVERT, 0.1, "items_to_xp", "Items to XP"),
        new RewardModifier(RewardModifier.Stat.CURRENCY, RewardModifier.Kind.CONVERT, 0.5, "currency_to_xp", "Currency to XP"));

    @Test
    void onlineWinnerConverts() {
        RewardPayout online = RewardPayout.compute(3, 500, 100, RewardPayout.conversionsIfXpPaid(TO_XP, true), true,
            RandomSource.create(1));
        assertEquals(0, online.rolls(), "loot became XP");
        assertEquals(0, online.currency(), "currency became XP");
        assertSame(TO_XP, RewardPayout.conversionsIfXpPaid(TO_XP, true));
    }

    @Test
    void offlineWinnerKeepsLootAndCurrency() {
        RewardPayout offline = RewardPayout.compute(3, 500, 100, RewardPayout.conversionsIfXpPaid(TO_XP, false), true,
            RandomSource.create(1));
        assertEquals(3, offline.rolls(), "loot kept");
        assertEquals(500, offline.currency(), "currency kept");
    }
}
