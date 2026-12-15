package net.ledok.arenas_ld.rewards;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.53.3 currency cap: 25 × run level, after every modifier; shown as "cap N". */
class CurrencyCapTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void capScalesWithLevel() {
        assertEquals(1500, CurrencyCap.of(60, 25, 0));
        assertEquals(1000, CurrencyCap.of(40, 25, 0));
        assertEquals(250, CurrencyCap.of(10, 25, 0));
        assertEquals(0, CurrencyCap.of(-1, 25, 0), "no run level, no flat cap: none");
        assertEquals(800, CurrencyCap.of(-1, 25, 800), "no run level: the flat cap");
        assertEquals(0, CurrencyCap.of(40, 0, 0), "off");
    }

    @Test
    void capAppliesAfterEveryModifier() {
        // Void Blossom nightmare: 60000 base, hardcore ×2, rank +50%.
        RewardPayout payout = RewardPayout.compute(3, 60000, 100, List.of(
            RewardModifier.more(RewardModifier.Stat.CURRENCY, 2, "hardcore", "Hardcore"),
            RewardModifier.increased(RewardModifier.Stat.CURRENCY, 0.5, "rank", "Rank")), true, RandomSource.create(1));
        assertEquals(180000, payout.currency());
        RewardPayout capped = payout.withCurrencyCap(CurrencyCap.of(40, 25, 0));
        assertEquals(1000, capped.currency());
        assertEquals(payout.rolls(), capped.rolls(), "loot unchanged");
        assertEquals(payout.xp(), capped.xp(), "XP unchanged");
        String line = capped.lines(false).getFirst().getString();
        assertTrue(line.contains("message.arenas_ld.reward.cap") || line.contains("cap"), line);
        assertTrue(line.endsWith("1000"), line);
        assertSame(payout, payout.withCurrencyCap(0), "0 = no cap");
        assertSame(capped, capped.withCurrencyCap(5000), "under the cap: unchanged");
    }
}
