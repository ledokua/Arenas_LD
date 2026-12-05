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

/**
 * 4.53.1 (LeDok 2026-12-05): Prime's flat "+2 loot rolls" ({@code arenas_ld.loot_flat}, per mode
 * {@code arenas_ld.<mode>.loot_flat}) at a run's completion only, before percentages, and replacing the old roll keys.
 */
class LuckPermsFlatLootTest {

    private static RewardModifiers.Meta meta(Map<String, String> values) {
        return new RewardModifiers.Meta() {
            @Override
            public OptionalDouble number(String key) {
                String v = values.get(key);
                return v == null ? OptionalDouble.empty() : OptionalDouble.of(Double.parseDouble(v));
            }

            @Override
            public OptionalInt integer(String key) {
                String v = values.get(key);
                return v == null ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(v));
            }

            @Override
            public Optional<String> text(String key) {
                return Optional.ofNullable(values.get(key));
            }
        };
    }

    private static double flat(List<RewardModifier> mods) {
        return RewardMath.flat(mods, Stat.LOOT);
    }

    private static boolean hasLootPercent(List<RewardModifier> mods) {
        return mods.stream().anyMatch(m -> m.stat() == Stat.LOOT && m.kind() == Kind.INCREASED);
    }

    @Test
    void flatReplacesTheOldRollKeysAndShowsTheBonusName() {
        // Prime after the switch still carrying its old dungeon_loot_rolls 5: the flat bonus wins, no +66.7%.
        var prime = meta(Map.of("arenas_ld.loot_flat", "2", "arenas_ld.dungeon_loot_rolls", "5",
            "arenas_ld.currency_bonus", "0.5", "arenas_ld.bonus_name", "Prime"));
        List<RewardModifier> mods = RewardModifiers.fromMeta(prime, RewardModifiers.Mode.DUNGEON);
        assertEquals(2.0, flat(mods), 1e-9);
        assertTrue(!hasLootPercent(mods), "the old roll key is not read next to a flat bonus: " + mods);
        assertTrue(mods.stream().allMatch(m -> m.name().equals("Prime")), "shown as Prime: " + mods);
        assertEquals("+2", RewardMath.amount(mods.stream().filter(m -> m.kind() == Kind.FLAT).findFirst().orElseThrow()));
    }

    @Test
    void perModeKeyOnlyInItsMode() {
        var raidOnly = meta(Map.of("arenas_ld.raid.loot_flat", "2"));
        assertEquals(2.0, flat(RewardModifiers.fromMeta(raidOnly, RewardModifiers.Mode.RAID)), 1e-9);
        assertEquals(0.0, flat(RewardModifiers.fromMeta(raidOnly, RewardModifiers.Mode.DUNGEON)), 1e-9);
        // A mode key replaces the general one.
        var both = meta(Map.of("arenas_ld.loot_flat", "2", "arenas_ld.arena.loot_flat", "0"));
        assertEquals(0.0, flat(RewardModifiers.fromMeta(both, RewardModifiers.Mode.ARENA)), 1e-9);
        assertEquals(2.0, flat(RewardModifiers.fromMeta(both, RewardModifiers.Mode.DUNGEON)), 1e-9);
    }

    @Test
    void completionOnlyAndBeforePercentages() {
        var prime = meta(Map.of("arenas_ld.loot_flat", "2"));
        List<RewardModifier> mods = RewardModifiers.fromMeta(prime, RewardModifiers.Mode.DUNGEON);
        assertEquals(5.0, RewardPayout.compute(3, 0, 0, mods, true, RandomSource.create(1)).expectedRolls(), 1e-9,
            "a dungeon completion: 3 + 2");
        assertEquals(1.0, RewardPayout.compute(1, 0, 0, mods, false, RandomSource.create(1)).expectedRolls(), 1e-9,
            "a room clear: no flat bonus");
        List<RewardModifier> withEvent = RewardPayout.join(mods,
            List.of(RewardModifier.increased(Stat.LOOT, 0.5, "event", "Event")));
        assertEquals(6.0, RewardPayout.compute(2, 0, 0, withEvent, true, RandomSource.create(1)).expectedRolls(), 1e-9,
            "a raid with a +50% event: (2 + 2) × 1.5");
    }
}
