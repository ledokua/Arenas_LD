package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.DataResult;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class TierConfigTest {

    @Test
    void defaultForReturnsExpectedConstants() {
        assertSame(TierConfig.EASY_DEFAULT, TierConfig.defaultFor(DifficultyTier.EASY));
        assertSame(TierConfig.NORMAL_DEFAULT, TierConfig.defaultFor(DifficultyTier.NORMAL));
        assertSame(TierConfig.HARD_DEFAULT, TierConfig.defaultFor(DifficultyTier.HARD));
        assertSame(TierConfig.NIGHTMARE_DEFAULT, TierConfig.defaultFor(DifficultyTier.NIGHTMARE));
    }

    @Test
    void defaultConstantsHaveExpectedValues() {
        assertEquals(0.75, TierConfig.EASY_DEFAULT.healthMultiplier());
        assertEquals(0.75, TierConfig.EASY_DEFAULT.damageMultiplier());
        assertEquals(true, TierConfig.EASY_DEFAULT.enabled());

        assertEquals(1.0, TierConfig.NORMAL_DEFAULT.healthMultiplier());
        assertEquals(1.0, TierConfig.NORMAL_DEFAULT.damageMultiplier());
        assertEquals("", TierConfig.NORMAL_DEFAULT.perPlayerLootTable());
        assertEquals(600, TierConfig.NORMAL_DEFAULT.dungeonTimeSeconds());

        assertEquals(1.5, TierConfig.HARD_DEFAULT.healthMultiplier());
        assertEquals(2.5, TierConfig.NIGHTMARE_DEFAULT.healthMultiplier());
    }

    @Test
    void codecRoundTripsPopulatedInstance() {
        TierConfig original = new TierConfig(2.7, 3.1, "arenas_ld:dungeon/test_table", 450, true, 250L, 150);
        Tag encoded = TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        DataResult<TierConfig> decoded = TierConfig.CODEC.parse(NbtOps.INSTANCE, encoded);
        assertEquals(original, decoded.getOrThrow());
    }

    @Test
    void codecRoundTripsEmptyLootTable() {
        TierConfig original = new TierConfig(1.0, 1.0, "", 600, true, 0L, 100);
        Tag encoded = TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        TierConfig decoded = TierConfig.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals("", decoded.perPlayerLootTable());
    }

    @Test
    void codecRoundTripsRewardCommands() {
        TierConfig original = new TierConfig(1.0, 1.0, "", 600, true, 0L, 100,
            List.of("give @dungeonplayer diamond", "say won"));
        Tag encoded = TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        assertEquals(original, TierConfig.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow());
    }

    @Test
    void oldDataWithoutCommandsLoadsWithNone() {
        CompoundTag tag = (CompoundTag) TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, TierConfig.HARD_DEFAULT).getOrThrow();
        tag.remove("rewardCommands");
        TierConfig decoded = TierConfig.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
        assertEquals(List.of(), decoded.rewardCommands());
        assertEquals(TierConfig.HARD_DEFAULT, decoded);
    }

    @Test
    void oldDataWithoutRunLevelParsesTheTable() {
        CompoundTag tag = (CompoundTag) TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, TierConfig.HARD_DEFAULT).getOrThrow();
        tag.remove("runLevel");
        assertEquals(-1, TierConfig.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow().runLevel());
    }

    @Test
    void runLevelSurvivesTheCodecAndTheWithers() {
        TierConfig set = TierConfig.NORMAL_DEFAULT.withRunLevel(35);
        Tag encoded = TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, set).getOrThrow();
        assertEquals(35, TierConfig.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow().runLevel());
        // A screen or command that changes another field must not reset the explicit level.
        assertEquals(35, set.withRewardCommands(List.of("say hi")).withAllowBlockBreaking(true).runLevel());
        assertEquals(-1, set.withRunLevel(-5).runLevel());
    }
}
