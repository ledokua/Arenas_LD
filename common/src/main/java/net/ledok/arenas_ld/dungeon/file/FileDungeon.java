package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.dungeon.room.RoomState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A dungeon file placed at one boss spawner (4.53.0): its rooms with their run state. The boss spawner builds it from
 * the loaded file and keeps it while a run is in it, so a {@code /reload} mid-run doesn't swap the rooms under the
 * party; the next run picks up the new file.
 *
 * <p>A run knows rooms by position. A file room's position is a stand-in inside the room: the middle of its box, else
 * its first respawn point, first spawn or first door, else the anchor (moved up a block while two rooms would share
 * one). It only names the room; editing the file can move it. 4.61.0 (audit M4): the boss spawner keeps this instance
 * for the whole run, and a run also saves its rooms by key and moves to their new positions when it gets another
 * instance (after a restart).
 */
public final class FileDungeon {
    private final ResourceLocation id;
    private final DungeonFile file;
    private final BlockPos anchor;
    private final Map<String, FileRoom> byKey = new LinkedHashMap<>();
    private final Map<BlockPos, FileRoom> byPos = new LinkedHashMap<>();

    private FileDungeon(ResourceLocation id, DungeonFile file, BlockPos anchor) {
        this.id = id;
        this.file = file;
        this.anchor = anchor.immutable();
    }

    /**
     * Places {@code file} at {@code anchor}, restoring the {@code saved} room states (by room key; unknown keys are
     * dropped). {@code changed} is called when a room's state should be saved.
     */
    public static FileDungeon build(ResourceLocation id, DungeonFile file, BlockPos anchor,
                                    Map<String, RoomState.Saved> saved, Runnable changed) {
        FileDungeon dungeon = new FileDungeon(id, file, anchor);
        for (Map.Entry<String, DungeonFile.Room> entry : file.rooms().entrySet()) {
            BlockPos pos = standIn(anchor, entry.getValue());
            while (dungeon.byPos.containsKey(pos)) {
                pos = pos.above();
            }
            FileRoom room = new FileRoom(entry.getKey(), entry.getValue(), dungeon.anchor, pos, changed);
            RoomState.Saved state = saved.get(entry.getKey());
            if (state != null) {
                room.state().load(state);
            }
            dungeon.byKey.put(entry.getKey(), room);
            dungeon.byPos.put(pos, room);
        }
        return dungeon;
    }

    private static BlockPos standIn(BlockPos anchor, DungeonFile.Room room) {
        if (room.box().isPresent()) {
            BlockPos min = room.box().get().min();
            BlockPos max = room.box().get().max();
            return anchor.offset((min.getX() + max.getX()) >> 1, (min.getY() + max.getY()) >> 1,
                (min.getZ() + max.getZ()) >> 1);
        }
        if (!room.respawns().isEmpty()) {
            return anchor.offset(room.respawns().getFirst());
        }
        if (!room.spawns().isEmpty()) {
            return anchor.offset(room.spawns().getFirst().at());
        }
        if (!room.doors().isEmpty()) {
            return anchor.offset(room.doors().getFirst());
        }
        return anchor;
    }

    public ResourceLocation id() {
        return id;
    }

    public DungeonFile file() {
        return file;
    }

    public BlockPos anchor() {
        return anchor;
    }

    /** Room positions in file order. */
    public List<BlockPos> roomPositions() {
        return List.copyOf(byPos.keySet());
    }

    @Nullable
    public FileRoom room(BlockPos pos) {
        return byPos.get(pos);
    }

    @Nullable
    public FileRoom room(String key) {
        return byKey.get(key);
    }

    @Nullable
    public BlockPos startRoom() {
        FileRoom room = byKey.get(file.startRoom());
        return room == null ? null : room.getBlockPos();
    }

    @Nullable
    public BlockPos finalRoom() {
        FileRoom room = byKey.get(file.finalRoom());
        return room == null ? null : room.getBlockPos();
    }

    /** No room is running or cleared and none has mobs: safe to replace with a newer file. */
    public boolean idle() {
        for (FileRoom room : byKey.values()) {
            if (!room.state().save().idle()) {
                return false;
            }
        }
        return true;
    }

    /** The states worth saving, by room key. */
    public Map<String, RoomState.Saved> save() {
        Map<String, RoomState.Saved> out = new HashMap<>();
        for (FileRoom room : byKey.values()) {
            RoomState.Saved saved = room.state().save();
            if (!saved.idle()) {
                out.put(room.key(), saved);
            }
        }
        return out;
    }

    /**
     * The chunks a run here holds: every room's box (or its doors, respawns and mob positions when it has none), so
     * run mobs and doors stay loaded.
     */
    public Set<ChunkPos> chunks() {
        Set<ChunkPos> chunks = new HashSet<>();
        chunks.add(new ChunkPos(anchor));
        for (FileRoom room : byKey.values()) {
            chunks.add(new ChunkPos(room.getBlockPos()));
            room.fileRoom().box().ifPresent(box -> addBox(chunks, box));
            // 4.63.0: a proximity encounter's trigger boxes and backup spawn spots are held too, so a trigger is never
            // tested in, nor a mob spawned into, a chunk without its entities.
            for (DungeonFile.Box trigger : room.fileRoom().triggers()) addBox(chunks, trigger);
            for (BlockPos pos : room.getDoorPositions()) chunks.add(new ChunkPos(pos));
            for (BlockPos pos : room.getRespawnPositions()) chunks.add(new ChunkPos(pos));
            for (BlockPos pos : room.mobPositions()) chunks.add(new ChunkPos(pos));
            for (DungeonFile.Spawn spawn : room.fileRoom().spawns()) {
                for (BlockPos pos : spawn.alternativePositions()) chunks.add(new ChunkPos(anchor.offset(pos)));
            }
        }
        return chunks;
    }

    private void addBox(Set<ChunkPos> chunks, DungeonFile.Box box) {
        BlockPos min = anchor.offset(box.min());
        BlockPos max = anchor.offset(box.max());
        for (int cx = min.getX() >> 4; cx <= max.getX() >> 4; cx++) {
            for (int cz = min.getZ() >> 4; cz <= max.getZ() >> 4; cz++) {
                chunks.add(new ChunkPos(cx, cz));
            }
        }
    }
}
