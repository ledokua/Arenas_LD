package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/**
 * One spawner's setup (4.48.0): where it is, whether it is a Dungeon Boss Spawner linked as a room spawner
 * ({@code boss}), its builder-given name (mob spawners only), its whole {@link EntityDefinition} (mob id, attributes,
 * equipment, summon data, count, spawn positions, wave) and minion scaling. Everything is a deep copy, so a snapshot
 * never shares mutable state with a block entity.
 */
public record SpawnerSnapshot(BlockPos pos, boolean boss, String name, EntityDefinition def, boolean scaleMinions) {

    /** The setup of the spawner {@code be}, or null when it is not a mob spawner or dungeon boss spawner. */
    public static @Nullable SpawnerSnapshot capture(@Nullable BlockEntity be) {
        if (be instanceof MobSpawnerBlockEntity spawner) {
            return new SpawnerSnapshot(spawner.getBlockPos().immutable(), false, spawner.getSpawnerName(),
                copy(spawner.getEntityDefinition()), spawner.scalesMinions());
        }
        if (be instanceof DungeonBossSpawnerBlockEntity dbs) {
            return new SpawnerSnapshot(dbs.getBlockPos().immutable(), true, "", copy(dbs.getEntityDefinition()),
                dbs.scalesMinions());
        }
        return null;
    }

    /** A deep copy of {@code def} (attribute list and equipment, item stacks included). */
    static EntityDefinition copy(EntityDefinition def) {
        return new EntityDefinition(def.mobId(), new ArrayList<>(def.attributes()), def.equipment().copy(),
            def.spawnCount(), java.util.List.copyOf(def.spawnOffsets()), def.wave(), def.nbt(), def.splitStrength());
    }

    /** This snapshot at another position (a paste target), everything else deep-copied. */
    SpawnerSnapshot at(BlockPos target, boolean targetBoss) {
        return new SpawnerSnapshot(target.immutable(), targetBoss, name, copy(def), scaleMinions);
    }

    /** The name shown to builders: the given name, else the mob id. */
    public String label() {
        return name.isBlank() ? def.mobId() : name;
    }

    /** Whether the block entity {@code be} is the kind of spawner this snapshot was taken from. */
    boolean fits(@Nullable BlockEntity be) {
        return boss ? be instanceof DungeonBossSpawnerBlockEntity : be instanceof MobSpawnerBlockEntity;
    }
}
