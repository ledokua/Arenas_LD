package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.rewards.RewardModifier.Kind;
import net.ledok.arenas_ld.rewards.RewardModifier.Stat;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Audit L19: extreme multipliers stay in bounds, and LuckPerms bonuses are clamped. */
class RewardOverflowTest {
    private static RewardModifier mod(Stat stat, Kind kind, double value) {
        return new RewardModifier(stat, kind, value, "t", "t");
    }

    @Test
    void hugeMultipliersAreCapped() {
        List<RewardModifier> mods = List.of(mod(Stat.XP, Kind.MORE, 1e12), mod(Stat.CURRENCY, Kind.MORE, 1e18),
            mod(Stat.XP, Kind.INCREASED, 1e9));
        RewardPayout payout = RewardPayout.compute(3, 1_000_000, 1_000_000, mods, true, RandomSource.create(1));
        assertEquals(RewardMath.MAX_XP, payout.xp());
        assertEquals(RewardMath.MAX_CURRENCY, payout.currency());
    }

    @Test
    void normalPlusConversionXpCannotWrap() {
        // Both parts near the cap: their sum used to overflow an int and go negative.
        List<RewardModifier> mods = List.of(mod(Stat.XP, Kind.MORE, 1e9), mod(Stat.CURRENCY, Kind.CONVERT, 1e9));
        RewardPayout payout = RewardPayout.compute(0, 100, 1_000_000, mods, true, RandomSource.create(1));
        assertTrue(payout.xp() > 0 && payout.xp() <= RewardMath.MAX_XP, "xp " + payout.xp());
    }

    @Test
    void hugeFlatBonusesDoNotWrap() {
        List<RewardModifier> mods = List.of(mod(Stat.XP, Kind.FLAT, 1e15), mod(Stat.CURRENCY, Kind.FLAT, 1e30));
        RewardPayout payout = RewardPayout.compute(0, Long.MAX_VALUE - 5, Integer.MAX_VALUE - 5, mods, true,
            RandomSource.create(1));
        assertEquals(RewardMath.MAX_XP, payout.xp());
        assertEquals(RewardMath.MAX_CURRENCY, payout.currency());
        RewardPayout negative = RewardPayout.compute(0, 10, 10, List.of(mod(Stat.XP, Kind.FLAT, -1e15),
            mod(Stat.CURRENCY, Kind.FLAT, Double.NaN)), true, RandomSource.create(1));
        assertEquals(0, negative.xp());
        assertEquals(0, negative.currency());
    }

    @Test
    void luckPermsBonusesAreClamped() {
        RewardModifiers.Meta meta = new RewardModifiers.Meta() {
            final Map<String, Double> values = Map.of("arenas_ld.xp_bonus", 5000.0, "arenas_ld.currency_bonus", -7.0,
                "arenas_ld.loot_bonus", Double.POSITIVE_INFINITY);

            @Override
            public OptionalDouble number(String key) {
                Double v = values.get(key);
                return v == null ? OptionalDouble.empty() : OptionalDouble.of(v);
            }

            @Override
            public OptionalInt integer(String key) {
                return OptionalInt.empty();
            }

            @Override
            public Optional<String> text(String key) {
                return Optional.empty();
            }
        };
        List<RewardModifier> mods = RewardModifiers.fromMeta(meta, RewardModifiers.Mode.DUNGEON);
        assertEquals(RewardModifiers.MAX_BONUS, value(mods, Stat.XP), 1e-9);
        assertEquals(RewardModifiers.MIN_BONUS, value(mods, Stat.CURRENCY), 1e-9);
        assertTrue(mods.stream().noneMatch(m -> m.stat() == Stat.LOOT), "an infinite bonus counts as none: " + mods);
    }

    private static double value(List<RewardModifier> mods, Stat stat) {
        return mods.stream().filter(m -> m.stat() == stat).mapToDouble(RewardModifier::value).sum();
    }
}
