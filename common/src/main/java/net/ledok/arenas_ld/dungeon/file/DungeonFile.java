package net.ledok.arenas_ld.dungeon.file;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A dungeon defined by a file (4.52.0, docs/PLAN-dungeon-files.md): {@code data/<namespace>/arenas_ld/dungeons/<name>.json}
 * in a datapack, or a copy in {@code config/arenas_ld/dungeons/<namespace>/<name>.json} that wins over it. Every
 * position is relative to the dungeon's boss spawner (its anchor), so one file serves every instance of the building.
 * The field names follow the block codecs ({@link RoomObjectiveConfig}, {@link RoomRewardConfig},
 * {@link EntityDefinition}), so a block dungeon converts to a file and back without renaming anything. The JSON schema
 * is {@code docs/dungeon-file.schema.json}.
 *
 * @param activity  the dungeon controller's activity id, whose instances (boss spawners) this file describes
 * @param startRoom the key of the room the party enters first (its boundary door is the way in)
 * @param finalRoom the key of the room whose clear wins the run
 * @param rooms     rooms by key (a short id such as {@code "hall"}; the display name is {@link Room#name})
 * @param startButton 4.59.0: the run starts with a START button (any party member presses it; a 3 s countdown, then
 *                  the start room's way in opens and its first wave comes) instead of the walk-in lock-in
 */
public record DungeonFile(Optional<ResourceLocation> activity, String startRoom, String finalRoom, Map<String, Room> rooms,
                          boolean startButton) {

    public static final Codec<DungeonFile> CODEC = RecordCodecBuilder.create(i -> i.group(
        ResourceLocation.CODEC.optionalFieldOf("activity").forGetter(DungeonFile::activity),
        Codec.STRING.fieldOf("startRoom").forGetter(DungeonFile::startRoom),
        Codec.STRING.fieldOf("finalRoom").forGetter(DungeonFile::finalRoom),
        Codec.unboundedMap(Codec.STRING, Room.CODEC).fieldOf("rooms").forGetter(DungeonFile::rooms),
        Codec.BOOL.optionalFieldOf("startButton", false).forGetter(DungeonFile::startButton)
    ).apply(i, DungeonFile::new));

    /** Without the START button (the file's default). */
    public DungeonFile(Optional<ResourceLocation> activity, String startRoom, String finalRoom, Map<String, Room> rooms) {
        this(activity, startRoom, finalRoom, rooms, false);
    }

    public DungeonFile withStartButton(boolean on) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, on);
    }

    /** A room's box: two corner blocks (inclusive), in either order. */
    public record Box(BlockPos a, BlockPos b) {
        public static final Codec<Box> CODEC = BlockPos.CODEC.listOf().comapFlatMap(
            list -> list.size() == 2 ? DataResult.success(new Box(list.get(0), list.get(1)))
                : DataResult.error(() -> "A box is two corners [[x, y, z], [x, y, z]], got " + list.size()),
            box -> List.of(box.a(), box.b()));

        public BlockPos min() {
            return new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        }

        public BlockPos max() {
            return new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        }

        public boolean contains(BlockPos pos) {
            BlockPos min = min();
            BlockPos max = max();
            return pos.getX() >= min.getX() && pos.getX() <= max.getX() && pos.getY() >= min.getY()
                && pos.getY() <= max.getY() && pos.getZ() >= min.getZ() && pos.getZ() <= max.getZ();
        }

        public boolean intersects(Box other) {
            BlockPos min = min();
            BlockPos max = max();
            BlockPos oMin = other.min();
            BlockPos oMax = other.max();
            return min.getX() <= oMax.getX() && max.getX() >= oMin.getX() && min.getY() <= oMax.getY()
                && max.getY() >= oMin.getY() && min.getZ() <= oMax.getZ() && max.getZ() >= oMin.getZ();
        }
    }

    /**
     * One room: what a Room Controller block holds today, with positions relative to the dungeon anchor.
     *
     * @param name       the display name (blank = none)
     * @param box        the room's space; optional, but the checks and the Dungeon Tool use it
     * @param boxGuessed set by the export of a block dungeon, whose rooms have no box: a builder should check it
     * @param doors      any one block of each phase-block doorway; two rooms listing the same doorway are connected
     * @param respawns   where players enter and respawn in this room (the nearest one is used)
     * @param objective  as the Room Controller's objective; its protect position and zone corners are relative to
     *                   the dungeon anchor here
     */
    public record Room(String name, Optional<Box> box, boolean boxGuessed, List<BlockPos> doors, List<BlockPos> respawns,
                       RoomObjectiveConfig objective, RoomRewardConfig reward, List<Spawn> spawns) {
        public static final Codec<Room> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("name", "").forGetter(Room::name),
            Box.CODEC.optionalFieldOf("box").forGetter(Room::box),
            Codec.BOOL.optionalFieldOf("boxGuessed", false).forGetter(Room::boxGuessed),
            BlockPos.CODEC.listOf().optionalFieldOf("doors", List.of()).forGetter(Room::doors),
            BlockPos.CODEC.listOf().optionalFieldOf("respawns", List.of()).forGetter(Room::respawns),
            RoomObjectiveConfig.CODEC.optionalFieldOf("objective", RoomObjectiveConfig.DEFAULT).forGetter(Room::objective),
            RoomRewardConfig.CODEC.optionalFieldOf("reward", RoomRewardConfig.EMPTY).forGetter(Room::reward),
            Spawn.CODEC.listOf().optionalFieldOf("spawns", List.of()).forGetter(Room::spawns)
        ).apply(i, Room::new));
    }

    /**
     * One mob source: what a Mob Spawner block (or, with {@code boss}, the boss spawner) holds today.
     *
     * @param at           the spawner's position (relative to the dungeon anchor); mobs appear 1 block above it
     *                     unless {@code spawnOffsets} are set
     * @param spawnOffsets mob positions relative to {@code at}, used in turn
     * @param spawnCount   mobs per wave (0 = 1)
     * @param boss         a boss: tracked as one, and all bosses of a wave dying ends the wave
     */
    public record Spawn(BlockPos at, String mobId, int spawnCount, List<BlockPos> spawnOffsets, int wave,
                        List<AttributeData> attributes, EquipmentData equipment, String nbt, int splitStrength,
                        String name, boolean scaleMinions, boolean boss) {
        public static final Codec<Spawn> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("at").forGetter(Spawn::at),
            Codec.STRING.fieldOf("mobId").forGetter(Spawn::mobId),
            Codec.INT.optionalFieldOf("spawnCount", 0).forGetter(Spawn::spawnCount),
            BlockPos.CODEC.listOf().optionalFieldOf("spawnOffsets", List.of()).forGetter(Spawn::spawnOffsets),
            Codec.INT.optionalFieldOf("wave", 1).forGetter(Spawn::wave),
            AttributeData.CODEC.listOf().optionalFieldOf("attributes", List.of()).forGetter(Spawn::attributes),
            EquipmentData.CODEC.optionalFieldOf("equipment", new EquipmentData()).forGetter(Spawn::equipment),
            Codec.STRING.optionalFieldOf("nbt", "").forGetter(Spawn::nbt),
            Codec.INT.optionalFieldOf("splitStrength", 100).forGetter(Spawn::splitStrength),
            Codec.STRING.optionalFieldOf("name", "").forGetter(Spawn::name),
            Codec.BOOL.optionalFieldOf("scaleMinions", true).forGetter(Spawn::scaleMinions),
            Codec.BOOL.optionalFieldOf("boss", false).forGetter(Spawn::boss)
        ).apply(i, Spawn::new));

        /** The block spawner's definition for this spawn. */
        public EntityDefinition definition() {
            return new EntityDefinition(mobId, attributes, equipment, spawnCount, spawnOffsets, wave, nbt, splitStrength);
        }

        /** Where its mobs appear, relative to the dungeon anchor (as the block spawner does it). */
        public List<BlockPos> mobPositions() {
            if (spawnOffsets.isEmpty()) {
                return List.of(at.above());
            }
            return spawnOffsets.stream().map(at::offset).toList();
        }
    }
}
