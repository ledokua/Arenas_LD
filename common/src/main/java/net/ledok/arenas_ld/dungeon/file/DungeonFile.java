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
import net.minecraft.util.StringRepresentable;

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
 * @param progression 4.63.0: {@link Progression#DOORS} (the default: the door graph, lock-in and the rest) or
 *                  {@link Progression#PROXIMITY} (no doors: each encounter spawns when a party member walks into one
 *                  of its trigger boxes; docs/DUNGEON-FILES.md "Proximity progression")
 * @param encounters 4.63.0, proximity only: the encounter rooms in the order they are fought; the last is
 *                  {@code finalRoom}. Other rooms are transit areas (they never spawn, clear or pay).
 * @param proximity 4.63.0, proximity only: the activation policy ({@link ProximityPolicy#DEFAULT} when absent)
 * @param testNoPayout 4.63.0: a test run pays nothing (no completion or room rewards, currency, XP, loot, commands,
 *                  leaderboard, run hooks or claims; the encounters' mobs drop nothing) and logs its win
 */
public record DungeonFile(Optional<ResourceLocation> activity, String startRoom, String finalRoom, Map<String, Room> rooms,
                          boolean startButton, Progression progression, List<String> encounters,
                          ProximityPolicy proximity, boolean testNoPayout) {

    public static final Codec<DungeonFile> CODEC = RecordCodecBuilder.create(i -> i.group(
        ResourceLocation.CODEC.optionalFieldOf("activity").forGetter(DungeonFile::activity),
        Codec.STRING.fieldOf("startRoom").forGetter(DungeonFile::startRoom),
        Codec.STRING.fieldOf("finalRoom").forGetter(DungeonFile::finalRoom),
        Codec.unboundedMap(Codec.STRING, Room.CODEC).fieldOf("rooms").forGetter(DungeonFile::rooms),
        Codec.BOOL.optionalFieldOf("startButton", false).forGetter(DungeonFile::startButton),
        // 4.63.0: every new field is left out of the JSON at its default, so a doors file writes as before.
        Progression.CODEC.optionalFieldOf("progression", Progression.DOORS).forGetter(DungeonFile::progression),
        Codec.STRING.listOf().optionalFieldOf("encounters", List.of()).forGetter(DungeonFile::encounters),
        ProximityPolicy.CODEC.optionalFieldOf("proximity", ProximityPolicy.DEFAULT).forGetter(DungeonFile::proximity),
        Codec.BOOL.optionalFieldOf("testNoPayout", false).forGetter(DungeonFile::testNoPayout)
    ).apply(i, DungeonFile::new));

    public DungeonFile {
        encounters = List.copyOf(encounters);
    }

    /** Without the START button (the file's default). */
    public DungeonFile(Optional<ResourceLocation> activity, String startRoom, String finalRoom, Map<String, Room> rooms) {
        this(activity, startRoom, finalRoom, rooms, false);
    }

    /** A doors file (every 4.63.0 field at its default). */
    public DungeonFile(Optional<ResourceLocation> activity, String startRoom, String finalRoom, Map<String, Room> rooms,
                       boolean startButton) {
        this(activity, startRoom, finalRoom, rooms, startButton, Progression.DOORS, List.of(), ProximityPolicy.DEFAULT,
            false);
    }

    /** 4.63.0: whether the file uses proximity progression. */
    public boolean isProximity() {
        return progression == Progression.PROXIMITY;
    }

    public DungeonFile withStartButton(boolean on) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, on, progression, encounters, proximity, testNoPayout);
    }

    /** The same file with other rooms (every other field kept). */
    public DungeonFile withRooms(Map<String, Room> newRooms) {
        return new DungeonFile(activity, startRoom, finalRoom, newRooms, startButton, progression, encounters, proximity,
            testNoPayout);
    }

    /** The same file with another start and final room (every other field kept). */
    public DungeonFile withStartAndFinal(String newStart, String newFinal) {
        return new DungeonFile(activity, newStart, newFinal, rooms, startButton, progression, encounters, proximity,
            testNoPayout);
    }

    /** 4.63.0: the same file with another progression mode. */
    public DungeonFile withProgression(Progression mode) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, startButton, mode, encounters, proximity,
            testNoPayout);
    }

    /** 4.63.0: the same file with another encounter list. */
    public DungeonFile withEncounters(List<String> keys) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, startButton, progression, keys, proximity,
            testNoPayout);
    }

    /** 4.63.0: the same file with another activation policy. */
    public DungeonFile withProximity(ProximityPolicy policy) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, startButton, progression, encounters, policy,
            testNoPayout);
    }

    /** 4.63.0: the same file with test runs paying nothing, or paying again. */
    public DungeonFile withTestNoPayout(boolean on) {
        return new DungeonFile(activity, startRoom, finalRoom, rooms, startButton, progression, encounters, proximity, on);
    }

    /** 4.63.0: how a run walks the rooms. */
    public enum Progression implements StringRepresentable {
        /** The door graph: armed doors, lock-in, room-entry teleport, cleared rooms open their doors. */
        DOORS("doors"),
        /** No doors: the next encounter spawns when a party member stands in one of its trigger boxes. */
        PROXIMITY("proximity");

        public static final Codec<Progression> CODEC = StringRepresentable.fromEnum(Progression::values);

        private final String name;

        Progression(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }
    }

    /**
     * 4.63.0: when a proximity encounter starts. Every field is optional in the JSON (the defaults below).
     *
     * @param warningTicks  how long the warning (spawn markers, "Get ready") runs before the encounter spawns
     * @param checkInterval how often (ticks) the party's feet are tested against the current encounter's triggers
     * @param minPlayers    eligible party members inside a trigger needed to start and to keep a warning
     * @param retryTicks    after a blocked spawn (every spot of a mob blocked), the wait before a fresh warning
     * @param maxRetries    blocked spawns in a row an encounter may have; one more ends the run without a win
     */
    public record ProximityPolicy(int warningTicks, int checkInterval, int minPlayers, int retryTicks, int maxRetries) {
        public static final ProximityPolicy DEFAULT = new ProximityPolicy(60, 5, 1, 40, 5);

        public static final Codec<ProximityPolicy> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.intRange(0, 1200).optionalFieldOf("warningTicks", DEFAULT.warningTicks()).forGetter(ProximityPolicy::warningTicks),
            Codec.intRange(1, 100).optionalFieldOf("checkInterval", DEFAULT.checkInterval()).forGetter(ProximityPolicy::checkInterval),
            Codec.intRange(1, 64).optionalFieldOf("minPlayers", DEFAULT.minPlayers()).forGetter(ProximityPolicy::minPlayers),
            Codec.intRange(1, 1200).optionalFieldOf("retryTicks", DEFAULT.retryTicks()).forGetter(ProximityPolicy::retryTicks),
            Codec.intRange(1, 100).optionalFieldOf("maxRetries", DEFAULT.maxRetries()).forGetter(ProximityPolicy::maxRetries)
        ).apply(i, ProximityPolicy::new));

        /** The world-free state machine's settings. */
        public net.ledok.arenas_ld.dungeon.proximity.ProximityMachine.Settings settings() {
            return new net.ledok.arenas_ld.dungeon.proximity.ProximityMachine.Settings(warningTicks, checkInterval,
                minPlayers, retryTicks, maxRetries);
        }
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
     * @param triggers   4.63.0, proximity encounters: boxes (two corner blocks, inclusive) tested against a player's
     *                   feet block; a party member standing in one starts the encounter's warning
     */
    public record Room(String name, Optional<Box> box, boolean boxGuessed, List<BlockPos> doors, List<BlockPos> respawns,
                       RoomObjectiveConfig objective, RoomRewardConfig reward, List<Spawn> spawns, List<Box> triggers) {
        public static final Codec<Room> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("name", "").forGetter(Room::name),
            Box.CODEC.optionalFieldOf("box").forGetter(Room::box),
            Codec.BOOL.optionalFieldOf("boxGuessed", false).forGetter(Room::boxGuessed),
            BlockPos.CODEC.listOf().optionalFieldOf("doors", List.of()).forGetter(Room::doors),
            BlockPos.CODEC.listOf().optionalFieldOf("respawns", List.of()).forGetter(Room::respawns),
            RoomObjectiveConfig.CODEC.optionalFieldOf("objective", RoomObjectiveConfig.DEFAULT).forGetter(Room::objective),
            RoomRewardConfig.CODEC.optionalFieldOf("reward", RoomRewardConfig.EMPTY).forGetter(Room::reward),
            Spawn.CODEC.listOf().optionalFieldOf("spawns", List.of()).forGetter(Room::spawns),
            Box.CODEC.listOf().optionalFieldOf("triggers", List.of()).forGetter(Room::triggers)
        ).apply(i, Room::new));

        public Room {
            triggers = List.copyOf(triggers);
        }

        /** A room without triggers (every room before 4.63.0). */
        public Room(String name, Optional<Box> box, boolean boxGuessed, List<BlockPos> doors, List<BlockPos> respawns,
                    RoomObjectiveConfig objective, RoomRewardConfig reward, List<Spawn> spawns) {
            this(name, box, boxGuessed, doors, respawns, objective, reward, spawns, List.of());
        }

        public Room withName(String newName) {
            return new Room(newName, box, boxGuessed, doors, respawns, objective, reward, spawns, triggers);
        }

        /** Another box; {@code guessed} false once a builder set it. */
        public Room withBox(Optional<Box> newBox, boolean guessed) {
            return new Room(name, newBox, guessed, doors, respawns, objective, reward, spawns, triggers);
        }

        public Room withDoors(List<BlockPos> newDoors) {
            return new Room(name, box, boxGuessed, newDoors, respawns, objective, reward, spawns, triggers);
        }

        public Room withRespawns(List<BlockPos> newRespawns) {
            return new Room(name, box, boxGuessed, doors, newRespawns, objective, reward, spawns, triggers);
        }

        public Room withObjective(RoomObjectiveConfig newObjective) {
            return new Room(name, box, boxGuessed, doors, respawns, newObjective, reward, spawns, triggers);
        }

        public Room withSpawns(List<Spawn> newSpawns) {
            return new Room(name, box, boxGuessed, doors, respawns, objective, reward, newSpawns, triggers);
        }

        public Room withTriggers(List<Box> newTriggers) {
            return new Room(name, box, boxGuessed, doors, respawns, objective, reward, spawns, newTriggers);
        }

        /** 4.63.0: whether {@code relativeFeet} (a feet block relative to the anchor) is inside one of the triggers. */
        public boolean triggered(BlockPos relativeFeet) {
            for (Box trigger : triggers) {
                if (trigger.contains(relativeFeet)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * One mob source: what a Mob Spawner block (or, with {@code boss}, the boss spawner) holds today.
     *
     * @param at           the spawner's position (relative to the dungeon anchor); mobs appear 1 block above it
     *                     unless {@code spawnOffsets} are set
     * @param spawnOffsets mob positions relative to {@code at}, used in turn
     * @param spawnCount   mobs per wave (0 = 1)
     * @param boss         a boss: tracked as one, and all bosses of a wave dying ends the wave
     * @param alternatives 4.63.0, proximity encounters: backup mob positions relative to {@code at}, used when a
     *                     mob's own position is blocked (unloaded, no floor, no room for its body, a player on it)
     */
    public record Spawn(BlockPos at, String mobId, int spawnCount, List<BlockPos> spawnOffsets, int wave,
                        List<AttributeData> attributes, EquipmentData equipment, String nbt, int splitStrength,
                        String name, boolean scaleMinions, boolean boss, List<BlockPos> alternatives) {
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
            Codec.BOOL.optionalFieldOf("boss", false).forGetter(Spawn::boss),
            BlockPos.CODEC.listOf().optionalFieldOf("alternatives", List.of()).forGetter(Spawn::alternatives)
        ).apply(i, Spawn::new));

        public Spawn {
            alternatives = List.copyOf(alternatives);
        }

        /** A spawn without alternatives (every spawn before 4.63.0). */
        public Spawn(BlockPos at, String mobId, int spawnCount, List<BlockPos> spawnOffsets, int wave,
                     List<AttributeData> attributes, EquipmentData equipment, String nbt, int splitStrength,
                     String name, boolean scaleMinions, boolean boss) {
            this(at, mobId, spawnCount, spawnOffsets, wave, attributes, equipment, nbt, splitStrength, name, scaleMinions,
                boss, List.of());
        }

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

        /** 4.63.0: the backup mob positions, relative to the dungeon anchor. */
        public List<BlockPos> alternativePositions() {
            return alternatives.stream().map(at::offset).toList();
        }

        /** How many mobs one wave of this spawn spawns (as the block spawner counts: 0 = 1). */
        public int mobCount() {
            return Math.max(1, spawnCount);
        }
    }
}
