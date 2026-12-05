package net.ledok.arenas_ld.raid.file;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Optional;

/**
 * A raid defined by a file (4.56.0, docs/PLAN-raid-files.md): {@code data/<namespace>/arenas_ld/raids/<name>.json} in a
 * datapack, or a copy in {@code config/arenas_ld/raids/<namespace>/<name>.json} that wins over it. Every position is
 * relative to the instance's Raid Boss Spawner (its anchor), so one file serves every instance of the arena. The JSON
 * schema is {@code docs/raid-file.schema.json}. Unknown keys are ignored, so later additions (doors, adds, a start
 * button) don't break old files.
 *
 * @param activity the raid controller's activity id, whose instances this file describes
 * @param box      the arena; when set, the stray-boss sweep and the chunk preload use it instead of their fixed sizes
 * @param entrance where the party lands (in the spawner's dimension); it may be inside the arena, a raid needs no doors
 * @param respawns respawn points; a downed player comes back at the nearest one, else at the entrance
 * @param boss     the boss, with the dungeon file's spawn fields: it appears at {@code at} + 1 up, or at
 *                 {@code at} + {@code spawnOffsets[0]}; {@code spawnCount}, {@code wave}, {@code name} and
 *                 {@code boss} are not used
 */
public record RaidFile(Optional<ResourceLocation> activity, Optional<DungeonFile.Box> box, BlockPos entrance,
                       List<BlockPos> respawns, DungeonFile.Spawn boss) {

    public static final Codec<RaidFile> CODEC = RecordCodecBuilder.create(i -> i.group(
        ResourceLocation.CODEC.optionalFieldOf("activity").forGetter(RaidFile::activity),
        DungeonFile.Box.CODEC.optionalFieldOf("box").forGetter(RaidFile::box),
        BlockPos.CODEC.fieldOf("entrance").forGetter(RaidFile::entrance),
        BlockPos.CODEC.listOf().optionalFieldOf("respawns", List.of()).forGetter(RaidFile::respawns),
        DungeonFile.Spawn.CODEC.fieldOf("boss").forGetter(RaidFile::boss)
    ).apply(i, RaidFile::new));

    /** Where the boss appears, relative to the anchor (block position; the run centers it). */
    public BlockPos bossPos() {
        return boss.mobPositions().getFirst();
    }

    /**
     * The boss as the block spawner's definition: its spawn offset is {@link #bossPos()}, relative to the anchor, so
     * {@code EntityEquipmentHelper.resolveBossSpawnPos(anchor, offsets)} puts it where the file says.
     */
    public EntityDefinition definition() {
        return new EntityDefinition(boss.mobId(), boss.attributes(), boss.equipment(), 1, List.of(bossPos()), 1,
            boss.nbt(), boss.splitStrength());
    }

    public RaidFile withActivity(Optional<ResourceLocation> value) {
        return new RaidFile(value, box, entrance, respawns, boss);
    }

    public RaidFile withBox(Optional<DungeonFile.Box> value) {
        return new RaidFile(activity, value, entrance, respawns, boss);
    }

    public RaidFile withEntrance(BlockPos value) {
        return new RaidFile(activity, box, value, respawns, boss);
    }

    public RaidFile withRespawns(List<BlockPos> value) {
        return new RaidFile(activity, box, entrance, List.copyOf(value), boss);
    }

    public RaidFile withBoss(DungeonFile.Spawn value) {
        return new RaidFile(activity, box, entrance, respawns, value);
    }
}
