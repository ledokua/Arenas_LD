package net.ledok.arenas_ld.dungeon.room;

import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * What a {@link RoomState} needs from its room (4.51.0): the setup it runs and a way to save. A room controller block
 * is one host; a room of a dungeon file will be another.
 */
public interface RoomHost {

    /** The room's identity for logs and run ownership: the controller block's position, or the file room's anchor. */
    BlockPos origin();

    RoomObjectiveConfig objective();

    /** The room's mob sources, in link order. Broken links are included as {@link RoomSpawn#valid()} false. */
    List<RoomSpawn> spawns(ServerLevel world);

    /** Absolute PROTECT target spawn position, or null when none is set. */
    @Nullable
    BlockPos protectPos();

    /** The REACH_ZONE goal zone, or null when it isn't fully set. */
    @Nullable
    AABB zoneBox();

    /** Whether {@code run} is a run of this room's dungeon (a pasted copy must not touch another instance's mobs). */
    boolean ownedBy(ServerLevel world, DungeonRun run);

    /** The state changed and should be saved. */
    void changed();
}
