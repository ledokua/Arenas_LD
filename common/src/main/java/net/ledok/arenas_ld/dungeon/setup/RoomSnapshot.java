package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;

/**
 * One room's setup (4.48.0), in the three layers the paste works with:
 * <ul>
 *   <li><b>Settings</b> (paste anywhere): name, objective type and numbers (protect mob, entry share, mob cap), the
 *       room reward, and each spawner's mob setup, wave, count and name.</li>
 *   <li><b>Positions</b> (offsets; pasted only onto a room with the same layout, see {@link #layout}): respawn points,
 *       the protect position, the goal zone corners, and each spawner's spawn positions.</li>
 *   <li><b>Topology</b> (never pasted): linked spawners, doors, the boss spawner's room list and markers. Not part of
 *       the snapshot at all, except the spawner positions needed to match spawners.</li>
 * </ul>
 * {@code spawners} are the linked spawners whose chunk was loaded, in link order; {@code unloaded} the linked
 * spawner positions that were not (nothing is loaded to take a snapshot). Runtime state is never captured.
 */
public record RoomSnapshot(BlockPos pos, String name, RoomObjectiveConfig objective, RoomRewardConfig reward,
                           List<BlockPos> respawnOffsets, List<SpawnerSnapshot> spawners, List<BlockPos> unloaded) {

    /** The room's setup now; spawners in unloaded chunks are listed in {@code unloaded}, never loaded. */
    public static RoomSnapshot capture(ServerLevel level, RoomControllerBlockEntity room) {
        List<SpawnerSnapshot> spawners = new ArrayList<>();
        List<BlockPos> unloaded = new ArrayList<>();
        for (BlockPos spawnerPos : room.getSpawnerPositions()) {
            if (!BuilderAccess.ready(level, spawnerPos)) {
                unloaded.add(spawnerPos.immutable());
                continue;
            }
            SpawnerSnapshot snapshot = SpawnerSnapshot.capture(level.getBlockEntity(spawnerPos));
            if (snapshot != null) {
                spawners.add(snapshot);
            }
        }
        return new RoomSnapshot(room.getBlockPos().immutable(), room.getRoomName(), room.getObjective(),
            room.getRoomReward(), List.copyOf(room.getRespawnPointOffsets()), List.copyOf(spawners), List.copyOf(unloaded));
    }

    /**
     * The room's layout fingerprint: its spawners' offsets from the controller with their kind, sorted. Two rooms with
     * the same layout (a pasted copy) can share positions; null when a spawner was not loaded (layout unknown).
     */
    public List<String> layout() {
        if (!unloaded.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>(spawners.size());
        for (SpawnerSnapshot spawner : spawners) {
            BlockPos offset = spawner.pos().subtract(pos);
            out.add((spawner.boss() ? "B" : "M") + offset.getX() + "," + offset.getY() + "," + offset.getZ());
        }
        out.sort(String::compareTo);
        return out;
    }

    /** Whether {@code other} has this room's layout (same spawner offsets and kinds, all loaded). */
    public boolean sameLayout(RoomSnapshot other) {
        List<String> mine = layout();
        return mine != null && mine.equals(other.layout());
    }

    /** The name shown to builders: the room name, else the controller's coordinates. */
    public String label() {
        return name.isBlank() ? pos.toShortString() : name;
    }

    /** The spawner snapshot at {@code at}, or null. */
    SpawnerSnapshot spawnerAt(BlockPos at) {
        for (SpawnerSnapshot spawner : spawners) {
            if (spawner.pos().equals(at)) {
                return spawner;
            }
        }
        return null;
    }
}
