package net.ledok.arenas_ld.dungeon.room;

import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.51.0: the room state moved out of the room controller block keeps everything it saves. */
class RoomStateTest {

    private static final class FakeHost implements RoomHost {
        int changes;

        @Override public BlockPos origin() { return BlockPos.ZERO; }
        @Override public RoomObjectiveConfig objective() { return RoomObjectiveConfig.DEFAULT; }
        @Override public List<RoomSpawn> spawns(ServerLevel world) { return List.of(); }
        @Override public BlockPos protectPos() { return null; }
        @Override public AABB zoneBox() { return null; }
        @Override public boolean ownedBy(ServerLevel world, DungeonRun run) { return true; }
        @Override public void changed() { changes++; }
    }

    @Test
    void saveLoadRoundTrip() {
        UUID mob = UUID.randomUUID();
        UUID boss = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        RoomState.Saved saved = new RoomState.Saved(Set.of(mob, boss), Set.of(boss), true, false, List.of(1, 3, 5),
            1, 40, true, 1200, Optional.of(target), 7, 345);
        RoomState state = new RoomState(new FakeHost());
        state.load(saved);
        assertEquals(saved, state.save());
        assertTrue(state.activated());
        assertFalse(state.cleared());
        assertEquals(2, state.waveDisplay());
        assertEquals(3, state.totalWaves());
        assertEquals(target, state.protectTargetUuid());
        assertEquals(1200, state.surviveTicksRemaining());
    }

    @Test
    void trackingAndResetSaveThroughTheHost() {
        FakeHost host = new FakeHost();
        RoomState state = new RoomState(host);
        UUID mob = UUID.randomUUID();
        state.trackBossMob(mob);
        assertEquals(Set.of(mob), state.aliveMobs());
        assertEquals(Set.of(mob), state.bossMobs());
        state.untrackSpawnedMob(mob);
        assertTrue(state.aliveMobs().isEmpty() && state.bossMobs().isEmpty());
        state.markActivated();
        state.markCleared();
        assertTrue(host.changes >= 4, "every change asks the host to save");
        state.resetFields();
        assertFalse(state.activated() || state.cleared());
        assertEquals(1, state.totalWaves());
    }
}
