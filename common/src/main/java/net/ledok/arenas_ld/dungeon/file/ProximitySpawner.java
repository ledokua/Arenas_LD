package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.RunMobSpawning;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.animal.FlyingAnimal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 4.63.0: spawns a proximity encounter's pack, all or nothing. Every mob gets a spot first: its own position (as the
 * block spawner places it), else the first free alternative of its spawn. A spot is free when its chunk and entities
 * are loaded, the mob has a floor to stand on (unless it flies or has no gravity), its body fits, and no player
 * stands in it. When any mob has no free spot, nothing spawns (so a retry can't duplicate a mob) and the blocked spots
 * are returned for the party message. Then each mob spawns through {@link RunMobSpawning} as one block-spawner mob:
 * a run mob, persistent, scaled, a boss when the spawn says so, its summons adopted by {@code RunMinions}.
 */
public final class ProximitySpawner {

    /**
     * What a commit did.
     *
     * @param spawned  the pack's mobs (bosses included); empty when nothing spawned
     * @param bosses   the pack's bosses
     * @param blocked  the spots tried for mobs that found none (empty when the pack spawned)
     * @param planned  how many mobs the pack has
     * @param outcome  for the log: {@code spawned}, {@code partial}, {@code blocked}, {@code no_boss}, {@code empty}
     */
    public record Result(List<LivingEntity> spawned, List<UUID> bosses, List<BlockPos> blocked, int planned,
                         String outcome) {
        public boolean ok() {
            return !spawned.isEmpty();
        }

        public List<UUID> uuids() {
            return spawned.stream().map(Entity::getUUID).toList();
        }
    }

    /** One mob of the pack and the spot it got. */
    private record Planned(DungeonFile.Spawn spawn, int index, EntityType<?> type, BlockPos spot) {
    }

    private ProximitySpawner() {
    }

    /** Where the encounter's mobs appear (their own positions), for the warning markers. */
    public static List<BlockPos> markers(FileDungeon dungeon, FileRoom room) {
        Set<BlockPos> positions = new LinkedHashSet<>();
        for (DungeonFile.Spawn spawn : room.fileRoom().spawns()) {
            for (BlockPos at : spawn.mobPositions()) {
                positions.add(dungeon.anchor().offset(at));
            }
        }
        return List.copyOf(positions);
    }

    /**
     * Spawns the encounter's pack if every mob has a free spot.
     *
     * @param needsBoss     the final encounter: the pack counts only with its boss
     * @param noPayout      a {@code testNoPayout} file: the mobs drop no loot and no experience
     */
    public static Result commit(ServerLevel world, FileDungeon dungeon, FileRoom room, double healthMultiplier,
                                boolean needsBoss, boolean noPayout) {
        BlockPos anchor = dungeon.anchor();
        List<Planned> plan = new ArrayList<>();
        List<BlockPos> blocked = new ArrayList<>();
        Set<BlockPos> taken = new HashSet<>();
        int planned = 0;
        List<DungeonFile.Spawn> spawns = room.fileRoom().spawns();
        for (int s = 0; s < spawns.size(); s++) {
            DungeonFile.Spawn spawn = spawns.get(s);
            Optional<EntityType<?>> type = EntityType.byString(spawn.mobId());
            if (type.isEmpty()) {
                ArenasLdMod.LOGGER.warn("[proximity] encounter {} spawn #{}: unknown mob {}; skipped", room.key(), s + 1,
                    spawn.mobId());
                continue;
            }
            Probe probe = Probe.of(world, type.get(), spawn.nbt());
            List<BlockPos> own = spawn.mobPositions();
            List<BlockPos> alternatives = spawn.alternativePositions();
            for (int i = 0; i < spawn.mobCount(); i++) {
                planned++;
                BlockPos primary = anchor.offset(own.get(i % own.size()));
                BlockPos spot = null;
                // Its own position may be shared (spawnCount above the offsets stacks mobs, as the block spawner does).
                if (free(world, primary, probe)) {
                    spot = primary;
                } else {
                    for (BlockPos alternative : alternatives) {
                        BlockPos absolute = anchor.offset(alternative);
                        if (!taken.contains(absolute) && free(world, absolute, probe)) {
                            spot = absolute;
                            break;
                        }
                    }
                }
                if (spot == null) {
                    blocked.add(primary);
                    continue;
                }
                if (!spot.equals(primary)) {
                    taken.add(spot);
                }
                plan.add(new Planned(spawn, s, type.get(), spot));
            }
        }
        if (!blocked.isEmpty()) {
            return new Result(List.of(), List.of(), List.copyOf(blocked), planned, "blocked");
        }
        if (plan.isEmpty()) {
            return new Result(List.of(), List.of(), List.of(), planned, "empty");
        }

        List<LivingEntity> spawned = new ArrayList<>(plan.size());
        List<UUID> bosses = new ArrayList<>();
        for (Planned mob : plan) {
            DungeonFile.Spawn spawn = mob.spawn();
            // One block-spawner mob at its spot (offset 0 0 0: the spot itself, not the block above it).
            EntityDefinition single = new EntityDefinition(spawn.mobId(), spawn.attributes(), spawn.equipment(), 1,
                List.of(BlockPos.ZERO), 1, spawn.nbt(), spawn.splitStrength());
            String where = "proximity encounter " + room.key() + " spawn #" + (mob.index() + 1) + " (" + spawn.mobId()
                + ") at " + mob.spot().toShortString();
            for (LivingEntity entity : RunMobSpawning.spawn(world, single, mob.spot(), healthMultiplier, 1,
                    spawn.scaleMinions(), spawn.boss(), where)) {
                if (noPayout) {
                    EntityEquipmentHelper.setNaturalLootEnabled(entity, false);
                    entity.addTag(EntityEquipmentHelper.NO_EXPERIENCE_TAG);
                }
                spawned.add(entity);
                if (spawn.boss()) {
                    bosses.add(entity.getUUID());
                }
            }
        }
        if (needsBoss && bosses.isEmpty()) {
            // The final encounter without its boss could never be won: undone, and tried again like a blocked one.
            for (LivingEntity entity : spawned) {
                entity.discard();
            }
            return new Result(List.of(), List.of(), List.of(), planned, "no_boss");
        }
        if (spawned.isEmpty()) {
            return new Result(List.of(), List.of(), List.of(), planned, "empty");
        }
        return new Result(List.copyOf(spawned), List.copyOf(bosses), List.of(), planned,
            spawned.size() < planned ? "partial" : "spawned");
    }

    /** Whether a mob like {@code probe} may spawn standing at {@code spot} now. */
    static boolean free(ServerLevel world, BlockPos spot, Probe probe) {
        if (!world.isLoaded(spot) || !world.areEntitiesLoaded(ChunkPos.asLong(spot))) {
            return false;
        }
        if (probe.needsFloor()) {
            BlockPos below = spot.below();
            if (!world.isLoaded(below) || world.getBlockState(below).getCollisionShape(world, below).isEmpty()) {
                return false;
            }
        }
        AABB body = probe.box(spot);
        if (!world.noCollision(body)) {
            return false;
        }
        return world.getEntitiesOfClass(Player.class, body,
            player -> player.isAlive() && !(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer
                && serverPlayer.gameMode.getGameModeForPlayer() == GameType.SPECTATOR)).isEmpty();
    }

    /** The size and floor need of one spawn's mob, from one entity that is never added to the world. */
    record Probe(float width, float height, boolean needsFloor) {
        static Probe of(ServerLevel world, EntityType<?> type, String nbt) {
            Entity entity = null;
            try {
                entity = type.create(world);
            } catch (RuntimeException e) {
                ArenasLdMod.LOGGER.debug("[proximity] probe of {} failed: {}", type, e.toString());
            }
            if (entity == null) {
                return new Probe(type.getWidth(), type.getHeight(), true);
            }
            if (entity instanceof LivingEntity living) {
                net.ledok.arenas_ld.util.RunSplits.applyNbt(living, nbt);
            }
            var size = entity.getDimensions(Pose.STANDING);
            boolean flies = entity.isNoGravity() || entity instanceof FlyingMob || entity instanceof FlyingAnimal;
            return new Probe(size.width(), size.height(), !flies);
        }

        AABB box(BlockPos spot) {
            double half = width / 2.0;
            double x = spot.getX() + 0.5;
            double z = spot.getZ() + 0.5;
            // A hair inside, so a mob exactly one block wide fits a one-block gap.
            return new AABB(x - half + 1.0E-4, spot.getY() + 1.0E-4, z - half + 1.0E-4,
                x + half - 1.0E-4, spot.getY() + height - 1.0E-4, z + half - 1.0E-4);
        }
    }
}
