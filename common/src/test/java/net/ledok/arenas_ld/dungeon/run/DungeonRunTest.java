package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.DataResult;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DungeonRunTest {

    private static final UUID UUID_A = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID UUID_B = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    private static final UUID UUID_C = UUID.fromString("cccccccc-0000-0000-0000-000000000003");

    private DungeonRun freshRun() {
        return new DungeonRun(
            DifficultyTier.HARD,
            TierConfig.HARD_DEFAULT,
            false,
            new BlockPos(100, 64, 200),
            Level.OVERWORLD,
            12345L,
            "Owner"
        );
    }

    @Test
    void initialStateIsCorrect() {
        DungeonRun run = freshRun();
        assertEquals(DungeonPhase.STARTING, run.phase());
        assertEquals(DungeonOutcome.IN_PROGRESS, run.outcome());
        assertEquals(DifficultyTier.HARD, run.tier());
        assertEquals(TierConfig.HARD_DEFAULT, run.resolvedTierConfig());
        assertFalse(run.hardcoreEnabled());
        assertEquals(new BlockPos(100, 64, 200), run.dbsPos());
        assertEquals(Level.OVERWORLD, run.dbsDimension());
        assertEquals(0, run.currentRoomIndex());
        assertEquals(12000, run.dungeonTimerTicks());
        assertEquals(0, run.closeTimerTicks());
        assertEquals(12345L, run.startTick());
        assertTrue(run.participants().isEmpty());
        assertTrue(run.returnPoints().isEmpty());
        assertTrue(run.downedPlayers().isEmpty());
        assertFalse(run.isFinished());
    }

    @Test
    void mapGettersReturnUnmodifiableViews() {
        DungeonRun run = freshRun();
        assertThrows(UnsupportedOperationException.class,
            () -> run.participants().put(UUID_A, null));
        assertThrows(UnsupportedOperationException.class,
            () -> run.returnPoints().clear());
        assertThrows(UnsupportedOperationException.class,
            () -> run.downedPlayers().put(UUID_A, null));
    }

    @Test
    void activeParticipantUuidsFiltersByStatus() {
        DungeonRun run = freshRun();
        run.addParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.ACTIVE, 0L));
        run.addParticipant(new RunParticipant(UUID_B, "Bob", ParticipantStatus.DOWNED, 0L));
        run.addParticipant(new RunParticipant(UUID_C, "Cara", ParticipantStatus.DISCONNECTED, 0L));

        Set<UUID> active = run.activeParticipantUuids();
        assertEquals(Set.of(UUID_A), active);
    }

    @Test
    void lootEligibleUuidsExcludesRemoved() {
        DungeonRun run = freshRun();
        run.addParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.ACTIVE, 0L));
        run.addParticipant(new RunParticipant(UUID_B, "Bob", ParticipantStatus.DOWNED, 0L));
        run.addParticipant(new RunParticipant(UUID_C, "Cara", ParticipantStatus.REMOVED, 0L));

        Set<UUID> eligible = run.lootEligibleUuids();
        assertEquals(Set.of(UUID_A, UUID_B), eligible);
    }

    @Test
    void updateParticipantReplacesByUuid() {
        DungeonRun run = freshRun();
        run.addParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.ACTIVE, 0L));
        run.updateParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.DOWNED, 100L));

        RunParticipant updated = run.participants().get(UUID_A);
        assertEquals(ParticipantStatus.DOWNED, updated.status());
        assertEquals(100L, updated.lastSeenTick());
        assertEquals(1, run.participants().size());
    }

    @Test
    void isFinishedTrueOnlyWhenPhaseDone() {
        DungeonRun run = freshRun();
        assertFalse(run.isFinished());
        run.setPhase(DungeonPhase.RUNNING);
        assertFalse(run.isFinished());
        run.setPhase(DungeonPhase.CLOSING);
        assertFalse(run.isFinished());
        run.setPhase(DungeonPhase.DONE);
        assertTrue(run.isFinished());
    }

    @Test
    void codecRoundTripsPopulatedRun() {
        DungeonRun original = freshRun();
        original.setPhase(DungeonPhase.RUNNING);
        original.setCurrentRoomIndex(2);
        original.setDungeonTimerTicks(8400);

        original.addParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.ACTIVE, 100L));
        original.addParticipant(new RunParticipant(UUID_B, "Bob", ParticipantStatus.DOWNED, 150L));
        original.addParticipant(new RunParticipant(UUID_C, "Cara", ParticipantStatus.DISCONNECTED, 200L));

        original.setReturnPoint(UUID_A, new PlayerReturnPoint(
            Level.OVERWORLD, new net.minecraft.world.phys.Vec3(0, 64, 0), 0f, 0f, GameType.SURVIVAL, false));
        original.setReturnPoint(UUID_B, new PlayerReturnPoint(
            Level.OVERWORLD, new net.minecraft.world.phys.Vec3(10, 64, 10), 90f, 0f, GameType.SURVIVAL, false));
        original.setReturnPoint(UUID_C, new PlayerReturnPoint(
            Level.OVERWORLD, new net.minecraft.world.phys.Vec3(20, 64, 20), 180f, -10f, GameType.SURVIVAL, false));

        original.setDowned(new DownedPlayer(UUID_B, 25));

        Tag encoded = DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        DataResult<DungeonRun> decodedResult = DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded);
        DungeonRun decoded = decodedResult.getOrThrow();

        assertEquals(DungeonPhase.RUNNING, decoded.phase());
        assertEquals(DungeonOutcome.IN_PROGRESS, decoded.outcome());
        assertEquals(DifficultyTier.HARD, decoded.tier());
        assertEquals(TierConfig.HARD_DEFAULT, decoded.resolvedTierConfig());
        assertEquals(false, decoded.hardcoreEnabled());
        assertEquals(new BlockPos(100, 64, 200), decoded.dbsPos());
        assertEquals(Level.OVERWORLD, decoded.dbsDimension());
        assertEquals(2, decoded.currentRoomIndex());
        assertEquals(8400, decoded.dungeonTimerTicks());
        assertEquals(0, decoded.closeTimerTicks());
        assertEquals(12345L, decoded.startTick());

        assertEquals(3, decoded.participants().size());
        assertEquals(ParticipantStatus.DOWNED, decoded.participants().get(UUID_B).status());
        assertEquals(3, decoded.returnPoints().size());
        assertEquals(1, decoded.downedPlayers().size());
        assertEquals(25, decoded.downedPlayers().get(UUID_B).ticksRemaining());
    }

    @Test
    void chunkTicketsKeyIsWrittenAndOldSavesStillLoad() {
        DungeonRun fresh = freshRun();
        net.minecraft.nbt.CompoundTag encoded = (net.minecraft.nbt.CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, fresh).getOrThrow();
        // Still written (true) so a rollback to a build before 4.47.0 doesn't read the run as a pre-4.7.0 one.
        assertTrue(encoded.getBoolean("chunkTickets"));

        // A run saved before 4.7.0 has no chunkTickets key; since 4.47.0 that is simply ignored.
        net.minecraft.nbt.CompoundTag old = encoded.copy();
        old.remove("chunkTickets");
        assertEquals(fresh.startTick(), DungeonRun.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow().startTick());
    }

    @Test
    void sharedRunCoreKeysStayAtTheTopLevel() {
        DungeonRun run = freshRun();
        run.addParticipant(new RunParticipant(UUID_A, "Alice", ParticipantStatus.ACTIVE, 0L));
        run.markDisconnected(UUID_A, 77L);
        run.setRunModifiers(java.util.List.of("hardcore_run"));
        net.minecraft.nbt.CompoundTag encoded = (net.minecraft.nbt.CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        // RunCore is flattened: saves keep the keys the three run classes always used.
        assertTrue(encoded.contains("participants"));
        assertTrue(encoded.contains("returnPoints"));
        assertTrue(encoded.contains("downedPlayers"));
        assertTrue(encoded.contains("disconnectedAt"));
        assertTrue(encoded.contains("runModifiers"));
        DungeonRun decoded = DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(77L, decoded.disconnectedAt().get(UUID_A));
        assertEquals(java.util.List.of("hardcore_run"), decoded.runModifiers());
    }

    /** 4.61.0 (audit M4): file runs save their rooms by key and move them to the keys' new positions. */
    @Test
    void fileRoomKeysAreSavedAndFollowTheFile() {
        BlockPos hall = new BlockPos(1, 64, 1);
        BlockPos crypt = new BlockPos(20, 64, 1);
        BlockPos boss = new BlockPos(40, 64, 1);
        Object instance = new Object();
        DungeonRun run = freshRun();
        run.setPhase(DungeonPhase.RUNNING);
        assertTrue(run.followRoomKeys(instance, java.util.Map.of(hall, "hall", crypt, "crypt", boss, "boss")));
        assertFalse(run.followRoomKeys(instance, java.util.Map.of()), "the same instance: nothing to do");
        run.addClearedRoom(hall);
        run.addClearedRoom(new BlockPos(99, 64, 99)); // a lost room: no key
        run.setCurrentRoomPos(crypt);
        run.setCurrentRoomDoors(java.util.List.of(new BlockPos(10, 64, 1)));
        run.setEntranceDetectionCache(java.util.Map.of());

        Tag encoded = DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        DungeonRun decoded = DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(crypt, decoded.currentRoomPos());
        assertEquals(java.util.List.of(new BlockPos(10, 64, 1)), decoded.currentRoomDoors());
        // Saved again before its first tick: the keys read from the save are written back.
        DungeonRun again = DungeonRun.CODEC.parse(NbtOps.INSTANCE,
            DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, decoded).getOrThrow()).getOrThrow();

        // The file changed across the restart: "crypt" and "hall" moved, "boss" is gone.
        BlockPos hallNow = new BlockPos(1, 70, 1);
        BlockPos cryptNow = new BlockPos(20, 70, 1);
        assertTrue(again.followRoomKeys(new Object(), java.util.Map.of(hallNow, "hall", cryptNow, "crypt")));
        assertEquals(cryptNow, again.currentRoomPos());
        assertEquals(java.util.List.of(new BlockPos(10, 64, 1)), again.currentRoomDoors(), "the same room keeps its doors");
        assertEquals(Set.of(hallNow, new BlockPos(99, 64, 99)), again.clearedRooms());

        // A rebuild mid-run moves them from the instance the run had.
        BlockPos cryptLater = new BlockPos(20, 80, 1);
        assertTrue(again.followRoomKeys(new Object(), java.util.Map.of(hallNow, "hall", cryptLater, "crypt")));
        assertEquals(cryptLater, again.currentRoomPos());

        // The live run: a new instance drops the entrance detection cache.
        assertTrue(run.followRoomKeys(new Object(), java.util.Map.of(hall, "hall", crypt, "crypt")));
        assertEquals(null, run.entranceDetectionCache());
    }

    /** 4.61.0 (audit M4): saves from before room keys load as before (positions only). */
    @Test
    void roomProgressWithoutKeysStillLoads() {
        DungeonRun run = freshRun();
        BlockPos room = new BlockPos(5, 64, 5);
        run.setCurrentRoomPos(room);
        run.addClearedRoom(new BlockPos(6, 64, 6));
        net.minecraft.nbt.CompoundTag encoded = (net.minecraft.nbt.CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        net.minecraft.nbt.CompoundTag progress = encoded.getCompound("roomProgress");
        assertFalse(progress.contains("currentRoomKey"));
        assertFalse(progress.contains("clearedRoomKeys"));
        DungeonRun decoded = DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertTrue(decoded.followRoomKeys(new Object(), java.util.Map.of(new BlockPos(0, 0, 0), "hall")));
        assertEquals(room, decoded.currentRoomPos(), "no key saved: the position stays");
        assertEquals(Set.of(new BlockPos(6, 64, 6)), decoded.clearedRooms());
    }

    /** Audit L8: the owner is saved; a save from before has none. */
    @Test
    void ownerNameIsSaved() {
        net.minecraft.nbt.CompoundTag encoded = (net.minecraft.nbt.CompoundTag) DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, freshRun()).getOrThrow();
        assertEquals("Owner", DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow().ownerName());
        net.minecraft.nbt.CompoundTag old = encoded.copy();
        old.remove("ownerName");
        assertEquals("", DungeonRun.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow().ownerName());
    }

    /** Audit L6: the mode fixed at run start is saved and wins over the markers; a save from before reads it once. */
    @Test
    void branchingModeIsFixedAndSaved() {
        DungeonRun run = freshRun();
        run.setBranching(true);
        assertTrue(run.branching(() -> false), "the mode from the start wins over the markers now");
        Tag encoded = DungeonRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        DungeonRun decoded = DungeonRun.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(Boolean.TRUE, decoded.branchingOrNull());

        net.minecraft.nbt.CompoundTag old = ((net.minecraft.nbt.CompoundTag) encoded).copy();
        old.remove("branching");
        DungeonRun legacy = DungeonRun.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
        assertEquals(null, legacy.branchingOrNull(), "a save from before has no mode");
        assertFalse(legacy.branching(() -> false), "read once from the markers");
        assertFalse(legacy.branching(() -> true), "then kept");
    }
}
