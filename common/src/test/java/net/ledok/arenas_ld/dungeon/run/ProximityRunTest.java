package net.ledok.arenas_ld.dungeon.run;

import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.63.0: a proximity run's progress is saved with the run, by room key. */
class ProximityRunTest {
    private static final UUID ZOMBIE = UUID.fromString("aaaaaaaa-0000-0000-0000-00000000000a");
    private static final UUID BOSS = UUID.fromString("bbbbbbbb-0000-0000-0000-00000000000b");

    private static DungeonRun freshRun() {
        return new DungeonRun(DifficultyTier.HARD, TierConfig.HARD_DEFAULT, false, new BlockPos(100, 64, 200),
            Level.OVERWORLD, 12345L, "Owner");
    }

    private static DungeonRun roundTrip(DungeonRun run) {
        CompoundTag encoded = (CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        return DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
    }

    @Test
    void otherRunsSaveNoProximityKeys() {
        DungeonRun run = freshRun();
        CompoundTag encoded = (CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        assertFalse(encoded.contains("proximity"));
        assertFalse(encoded.contains("testNoPayout"));
        DungeonRun decoded = roundTrip(run);
        assertNull(decoded.proximity());
        assertFalse(decoded.testNoPayout());
        assertFalse(decoded.paysNothing());
    }

    @Test
    void aWarningComesBackDormant() {
        DungeonRun run = freshRun();
        ProximityRun progress = ProximityRun.start("court");
        ProximityMachine.Settings settings = new ProximityMachine.Settings(60, 1, 1, 40, 5);
        assertEquals(ProximityMachine.Action.WARN, progress.machine().tick(settings, () -> 1));
        run.setProximity(progress);
        run.setTestNoPayout(true);

        DungeonRun decoded = roundTrip(run);
        assertTrue(decoded.testNoPayout());
        assertTrue(decoded.paysNothing());
        ProximityRun restored = decoded.proximity();
        assertEquals("court", restored.current());
        assertEquals(ProximityMachine.State.DORMANT, restored.machine().state(), "nothing spawns for an old warning");
    }

    @Test
    void anActivePackAndClearedEncountersAreKept() {
        DungeonRun run = freshRun();
        ProximityRun progress = ProximityRun.start("court");
        progress.packSpawned(List.of(ZOMBIE), null);
        progress.machine().committed();
        progress.machine().cleared();
        progress.advance("keep");
        progress.packSpawned(List.of(ZOMBIE, BOSS), BOSS);
        progress.machine().committed();
        progress.recordBossDeath();
        run.setProximity(progress);

        ProximityRun restored = roundTrip(run).proximity();
        assertEquals("keep", restored.current());
        assertEquals(List.of("court"), restored.cleared());
        assertEquals(ProximityMachine.State.ACTIVE, restored.machine().state());
        assertEquals(List.of(ZOMBIE, BOSS), restored.spawned());
        assertEquals(BOSS, restored.boss());
        assertTrue(restored.bossDied());
        assertEquals(progress.saveHash(), restored.saveHash());
    }

    @Test
    void blockedTriesSurviveARestart() {
        ProximityRun progress = ProximityRun.start("hall");
        ProximityMachine.Settings settings = new ProximityMachine.Settings(0, 1, 1, 40, 5);
        progress.machine().tick(settings, () -> 1);
        progress.machine().tick(settings, () -> 1);
        progress.machine().blocked(settings);
        DungeonRun run = freshRun();
        run.setProximity(progress);
        ProximityRun restored = roundTrip(run).proximity();
        assertEquals(ProximityMachine.State.DORMANT, restored.machine().state());
        assertEquals(1, restored.machine().blockedCount());
    }
}
