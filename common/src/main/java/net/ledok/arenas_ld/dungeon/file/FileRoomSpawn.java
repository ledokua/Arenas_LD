package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.dungeon.blockentity.RunMobSpawning;
import net.ledok.arenas_ld.dungeon.room.RoomSpawn;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;

/**
 * A dungeon file's spawn as a room's mob source (4.53.0): spawns like a Mob Spawner block standing at the anchor plus
 * {@code at}. A boss spawn marks its mobs as bosses and ignores the room's mob cap.
 */
record FileRoomSpawn(DungeonFile.Spawn spawn, BlockPos at, String room, int index) implements RoomSpawn {

    @Override
    public boolean valid() {
        return true;
    }

    @Override
    public int wave() {
        return spawn.wave();
    }

    @Override
    public boolean boss() {
        return spawn.boss();
    }

    @Override
    public List<LivingEntity> spawn(ServerLevel world, double healthMultiplier, int limit) {
        return RunMobSpawning.spawn(world, spawn.definition(), at, healthMultiplier,
            spawn.boss() ? Integer.MAX_VALUE : limit, spawn.scaleMinions(), spawn.boss(), describe());
    }

    @Override
    public List<BlockPos> telegraph() {
        return RunMobSpawning.positions(spawn.definition(), at);
    }

    @Override
    public String describe() {
        return "room " + room + " spawn #" + (index + 1) + " (" + spawn.mobId() + ") at " + at.toShortString();
    }
}
