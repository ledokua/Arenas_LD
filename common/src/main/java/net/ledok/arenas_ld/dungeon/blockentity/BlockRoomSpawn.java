package net.ledok.arenas_ld.dungeon.blockentity;

import net.ledok.arenas_ld.dungeon.room.RoomSpawn;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.List;

/** A room's mob source from a linked block (4.51.0): a mob spawner, a boss spawner, or a broken link. */
final class BlockRoomSpawn {
    private BlockRoomSpawn() {
    }

    /** The source at {@code pos}, resolved now (block entities are looked up each time a room asks). */
    static RoomSpawn at(ServerLevel world, BlockPos pos) {
        BlockEntity be = world.getBlockEntity(pos);
        if (be instanceof MobSpawnerBlockEntity mob) {
            return new Mob(mob, pos);
        }
        if (be instanceof DungeonBossSpawnerBlockEntity boss) {
            return new Boss(boss, pos);
        }
        return new Broken(pos, be == null ? "null" : be.getClass().getSimpleName());
    }

    private record Mob(MobSpawnerBlockEntity spawner, BlockPos pos) implements RoomSpawn {
        @Override public boolean valid() { return true; }
        @Override public int wave() { return spawner.getEntityDefinition().wave(); }
        @Override public boolean boss() { return false; }

        @Override
        public List<LivingEntity> spawn(ServerLevel world, double healthMultiplier, int limit) {
            return spawner.spawnScaled(world, healthMultiplier, limit);
        }

        @Override
        public List<BlockPos> telegraph() {
            return RunMobSpawning.positions(spawner.getEntityDefinition(), pos);
        }

        @Override public String describe() { return pos.toString(); }
    }

    private record Boss(DungeonBossSpawnerBlockEntity spawner, BlockPos pos) implements RoomSpawn {
        @Override public boolean valid() { return true; }
        @Override public int wave() { return spawner.getEntityDefinition().wave(); }
        @Override public boolean boss() { return true; }

        @Override
        public List<LivingEntity> spawn(ServerLevel world, double healthMultiplier, int limit) {
            LivingEntity entity = spawner.spawnSingleScaled(world, healthMultiplier);
            return entity == null ? List.of() : List.of(entity);
        }

        @Override
        public List<BlockPos> telegraph() {
            return List.of(BlockPos.containing(EntityEquipmentHelper.resolveBossSpawnPos(
                pos, spawner.getEntityDefinition().spawnOffsets())));
        }

        @Override public String describe() { return pos.toString(); }
    }

    private record Broken(BlockPos pos, String found) implements RoomSpawn {
        @Override public boolean valid() { return false; }
        @Override public int wave() { return 1; }
        @Override public boolean boss() { return false; }
        @Override public List<LivingEntity> spawn(ServerLevel world, double healthMultiplier, int limit) { return List.of(); }
        @Override public List<BlockPos> telegraph() { return List.of(); }
        @Override public String describe() { return pos + " (got " + found + ")"; }
    }
}
