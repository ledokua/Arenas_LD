package net.ledok.arenas_ld.dungeon.room;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * One source of a room's mobs (4.51.0): a linked mob spawner or boss spawner block today, a spawn entry of a dungeon
 * file later. {@link RoomState} runs the waves over these without knowing where they come from.
 */
public interface RoomSpawn {

    /** False for a broken link (a linked position with no spawner): it never spawns and is only logged. */
    boolean valid();

    /** The 1-based wave this spawns in. */
    int wave();

    /** Whether this is a boss spawn (tracked as a boss; all bosses of a wave dying ends the wave). */
    boolean boss();

    /**
     * Spawns this source's mobs for one wave with {@code healthMultiplier} applied, at most {@code limit} of them
     * (a boss spawn ignores the limit), and returns what spawned.
     */
    List<LivingEntity> spawn(ServerLevel world, double healthMultiplier, int limit);

    /** Where its mobs appear, for the spawn telegraph. */
    List<BlockPos> telegraph();

    /** For logs: the position or name of the source. */
    String describe();
}
