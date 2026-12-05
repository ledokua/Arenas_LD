package net.ledok.arenas_ld.dungeon.run;

import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.FileDungeon;
import net.ledok.arenas_ld.dungeon.room.RunRoom;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Where a dungeon run gets its rooms (4.53.0, docs/PLAN-dungeon-files.md): the Room Controller blocks linked to the
 * boss spawner, or the dungeon file linked to it. The run lifecycle and the room graph ask this and never look for a
 * room block themselves, so both kinds of dungeon run the same way.
 */
public interface RoomSource {

    /** Room positions in order (the linear walk's order for block dungeons). */
    List<BlockPos> rooms();

    /** The room at {@code pos}, or null when there is none (a broken link, a removed controller). */
    @Nullable
    RunRoom room(BlockPos pos);

    @Nullable
    BlockPos startRoom();

    @Nullable
    BlockPos finalRoom();

    /**
     * Branching mode (the door graph) when the dungeon has a Start or Final room; the old linear walk otherwise.
     * File dungeons always branch.
     */
    default boolean branching() {
        return startRoom() != null || finalRoom() != null;
    }

    /** 4.59.0: the run starts with the START button instead of the walk-in lock-in (dungeon files with startButton). */
    default boolean startButton() {
        return false;
    }

    /** Why no run can start here (a linked file that isn't loaded), or null. */
    @Nullable
    default Component unavailable() {
        return null;
    }

    /** The rooms of {@code dbs}: its linked file when it has one, else its linked Room Controllers. */
    static RoomSource of(ServerLevel world, DungeonBossSpawnerBlockEntity dbs) {
        if (dbs.getDungeonFileId() == null) {
            return new Blocks(world, dbs);
        }
        FileDungeon file = dbs.fileDungeon();
        return file == null ? new MissingFile(dbs.getDungeonFileId().toString()) : new File(file);
    }

    /** The linked Room Controller blocks (looked up each time: a controller may be broken mid-run). */
    record Blocks(ServerLevel world, DungeonBossSpawnerBlockEntity dbs) implements RoomSource {
        @Override
        public List<BlockPos> rooms() {
            return dbs.getRooms();
        }

        @Override
        @Nullable
        public RunRoom room(BlockPos pos) {
            return world.getBlockEntity(pos) instanceof RunRoom room ? room : null;
        }

        @Override
        @Nullable
        public BlockPos startRoom() {
            return dbs.getAbsoluteStartRoomPos();
        }

        @Override
        @Nullable
        public BlockPos finalRoom() {
            return dbs.getAbsoluteFinalRoomPos();
        }
    }

    /** A dungeon file placed at the boss spawner. */
    record File(FileDungeon dungeon) implements RoomSource {
        @Override
        public List<BlockPos> rooms() {
            return dungeon.roomPositions();
        }

        @Override
        @Nullable
        public RunRoom room(BlockPos pos) {
            return dungeon.room(pos);
        }

        @Override
        @Nullable
        public BlockPos startRoom() {
            return dungeon.startRoom();
        }

        @Override
        @Nullable
        public BlockPos finalRoom() {
            return dungeon.finalRoom();
        }

        @Override
        public boolean startButton() {
            return dungeon.file().startButton();
        }

        @Override
        public boolean branching() {
            return true;
        }
    }

    /** A linked file that isn't loaded (missing, or it doesn't parse): no rooms, and no run starts. */
    record MissingFile(String id) implements RoomSource {
        @Override
        public List<BlockPos> rooms() {
            return List.of();
        }

        @Override
        @Nullable
        public RunRoom room(BlockPos pos) {
            return null;
        }

        @Override
        @Nullable
        public BlockPos startRoom() {
            return null;
        }

        @Override
        @Nullable
        public BlockPos finalRoom() {
            return null;
        }

        @Override
        public boolean branching() {
            return true;
        }

        @Override
        public Component unavailable() {
            return Component.translatableWithFallback("message.arenas_ld.dungeon.file_missing",
                "This dungeon's file %s isn't loaded (see /arenasld dungeon list).", id);
        }
    }
}
