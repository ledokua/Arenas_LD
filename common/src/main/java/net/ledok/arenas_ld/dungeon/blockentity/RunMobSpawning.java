package net.ledok.arenas_ld.dungeon.blockentity;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Spawns a run's mobs from an {@link EntityDefinition} (4.53.0): the Mob Spawner block's code, shared with the spawns
 * of a dungeon file so both behave the same.
 */
public final class RunMobSpawning {
    private RunMobSpawning() {
    }

    /**
     * Spawns {@code spawnCount} mobs (at least 1, at most {@code limit}) for one wave, scaled by
     * {@code healthMultiplier}: 1 block above {@code origin}, or at its {@code spawnOffsets} in turn (relative to
     * {@code origin}, y as given).
     *
     * @param scaleMinions whether the mobs pass their scaling on to their minions
     * @param boss         marks every mob as a boss for the run's stats
     * @param where        for the warnings: the spawner's position or name
     */
    public static List<LivingEntity> spawn(ServerLevel world, EntityDefinition definition, BlockPos origin,
                                           double healthMultiplier, int limit, boolean scaleMinions, boolean boss,
                                           Object where) {
        Optional<EntityType<?>> entityTypeOpt = EntityType.byString(definition.mobId());
        if (entityTypeOpt.isEmpty()) {
            ArenasLdMod.LOGGER.warn("MobSpawner: invalid mob ID {} at {}", definition.mobId(), where);
            return List.of();
        }

        List<BlockPos> offsets = definition.spawnOffsets();
        int count = Math.min(Math.max(1, definition.spawnCount()), Math.max(0, limit));
        List<LivingEntity> result = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            Entity mob = entityTypeOpt.get().create(world);
            if (!(mob instanceof LivingEntity living)) {
                ArenasLdMod.LOGGER.warn("MobSpawner: not a LivingEntity: {}", definition.mobId());
                continue;
            }

            net.ledok.arenas_ld.util.RunSplits.applyNbt(living, definition.nbt());
            EntityEquipmentHelper.applyScaledAttributes(
                living, definition.attributes(), world.registryAccess(), healthMultiplier, 1.0, 1.0);

            EntityEquipmentHelper.applyAllEquipment(living, definition.equipment());

            living.heal(living.getMaxHealth());
            // Owned by the run: never let vanilla despawn these (e.g. when the solo player goes
            // SPECTATOR on down, mobs would otherwise hard-despawn and the room would falsely
            // clear) nor convert them (zombie → drowned would swap the tracked UUID).
            EntityEquipmentHelper.markRunMob(living);
            if (boss) {
                net.ledok.arenas_ld.stats.RunStats.markBoss(living);
            }
            net.ledok.arenas_ld.util.RunSplits.markRoot(living, definition.splitStrength());
            // For its minions: what reached its own health (damage to players is scaled per run).
            double scale = EntityEquipmentHelper.setsMaxHealth(definition.attributes()) ? healthMultiplier : 1.0;
            net.ledok.arenas_ld.util.RunMinions.recordScale(living, scaleMinions ? scale : 1.0, 1.0);

            double spawnX, spawnY, spawnZ;
            if (offsets.isEmpty()) {
                spawnX = origin.getX() + 0.5;
                spawnY = origin.getY() + 1;
                spawnZ = origin.getZ() + 0.5;
            } else {
                BlockPos offset = offsets.get(i % offsets.size());
                spawnX = origin.getX() + offset.getX() + 0.5;
                spawnY = origin.getY() + offset.getY();
                spawnZ = origin.getZ() + offset.getZ() + 0.5;
            }
            living.moveTo(spawnX, spawnY, spawnZ, world.random.nextFloat() * 360.0F, 0.0F);

            if (world.addFreshEntity(living)) {
                MobSpawnerBlockEntity.addToArenasTeam(world, living);
                result.add(living);
            }
        }
        return result;
    }

    /** Where {@link #spawn} puts its mobs, for the spawn telegraph. */
    public static List<BlockPos> positions(EntityDefinition definition, BlockPos origin) {
        List<BlockPos> offsets = definition.spawnOffsets();
        if (offsets.isEmpty()) {
            return List.of(origin.above());
        }
        List<BlockPos> positions = new ArrayList<>(offsets.size());
        for (BlockPos offset : offsets) {
            positions.add(origin.offset(offset));
        }
        return positions;
    }
}
