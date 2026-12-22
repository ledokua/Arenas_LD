package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Checks a dungeon file (4.52.0, {@code /arenasld dungeon check}): the file on its own ({@link #checkFile}), then each
 * instance of its activity in the world ({@link #checkInstance}). Never loads a chunk: an unloaded instance is noted
 * and skipped. Every finding has a stable {@code code} and its arguments, so an agent can read the JSON line.
 */
public final class DungeonFileCheck {

    public enum Severity { ERROR, WARNING, NOTE }

    /**
     * One finding.
     *
     * @param code    stable id, also the lang key suffix {@code message.arenas_ld.dungeon_file.<code>}
     * @param english the English text (fallback for the chat line, and the JSON line's {@code text})
     */
    public record Issue(Severity severity, String code, List<String> args, String english) {
        public JsonObject toJson() {
            JsonObject out = new JsonObject();
            out.addProperty("severity", severity.name().toLowerCase(java.util.Locale.ROOT));
            out.addProperty("code", code);
            JsonArray array = new JsonArray();
            args.forEach(array::add);
            out.add("args", array);
            out.addProperty("text", english);
            return out;
        }
    }

    /** Collects issues. */
    public static final class Report {
        private final List<Issue> issues = new ArrayList<>();

        public void add(Severity severity, String code, String template, Object... args) {
            List<String> strings = new ArrayList<>(args.length);
            for (Object arg : args) {
                strings.add(String.valueOf(arg));
            }
            issues.add(new Issue(severity, code, List.copyOf(strings), String.format(java.util.Locale.ROOT, template, args)));
        }

        public void error(String code, String template, Object... args) {
            add(Severity.ERROR, code, template, args);
        }

        public void warn(String code, String template, Object... args) {
            add(Severity.WARNING, code, template, args);
        }

        public void note(String code, String template, Object... args) {
            add(Severity.NOTE, code, template, args);
        }

        public List<Issue> issues() {
            return List.copyOf(issues);
        }

        public long count(Severity severity) {
            return issues.stream().filter(issue -> issue.severity() == severity).count();
        }

        public boolean has(String code) {
            return issues.stream().anyMatch(issue -> issue.code().equals(code));
        }
    }

    private DungeonFileCheck() {
    }

    /** A spawn's label for messages: its index in the room, its name or mob. */
    static String spawnLabel(int index, DungeonFile.Spawn spawn) {
        return "#" + (index + 1) + " (" + (spawn.name().isBlank() ? spawn.mobId() : spawn.name()) + ")";
    }

    public static String pos(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /**
     * Checks the file on its own.
     *
     * @param mobKnown       whether an entity id exists
     * @param lootTableKnown whether a loot table id exists
     */
    public static void checkFile(DungeonFile file, Predicate<String> mobKnown, Predicate<String> lootTableKnown, Report report) {
        Map<String, DungeonFile.Room> rooms = file.rooms();
        if (rooms.isEmpty()) {
            report.error("no_rooms", "The file has no rooms");
            return;
        }
        if (!rooms.containsKey(file.startRoom())) {
            report.error("missing_start_room", "startRoom \"%s\" is not one of the rooms", file.startRoom());
        }
        if (!rooms.containsKey(file.finalRoom())) {
            report.error("missing_final_room", "finalRoom \"%s\" is not one of the rooms", file.finalRoom());
        }
        if (file.activity().isEmpty()) {
            report.warn("no_activity", "The file names no activity, so no instances are checked in the world");
        }
        boolean proximity = file.isProximity();
        Set<String> encounters = new HashSet<>(file.encounters());
        for (Map.Entry<String, DungeonFile.Room> entry : rooms.entrySet()) {
            String key = entry.getKey();
            checkRoom(key, entry.getValue(), mobKnown, lootTableKnown, report, !proximity ? RoomRole.DOORS
                : encounters.contains(key) ? RoomRole.ENCOUNTER : key.equals(file.startRoom()) ? RoomRole.START
                : RoomRole.TRANSIT);
        }
        if (proximity) {
            checkProximity(file, report);
        } else if (!file.encounters().isEmpty()) {
            report.warn("encounters_ignored", "The file lists encounters but its progression is doors, so they do nothing");
        }
        List<String> keys = new ArrayList<>(rooms.keySet());
        for (int a = 0; a < keys.size(); a++) {
            for (int b = a + 1; b < keys.size(); b++) {
                var boxA = rooms.get(keys.get(a)).box();
                var boxB = rooms.get(keys.get(b)).box();
                if (boxA.isPresent() && boxB.isPresent() && boxA.get().intersects(boxB.get())) {
                    report.warn("boxes_overlap", "Rooms %s and %s have overlapping boxes", keys.get(a), keys.get(b));
                }
            }
        }
        if (proximity) {
            return; // 4.63.0: no doors, so no door graph to check
        }
        // Connections by identical door positions. Different blocks of one doorway only match in the world check.
        Map<String, Set<String>> byDoor = new HashMap<>();
        for (Map.Entry<String, DungeonFile.Room> entry : rooms.entrySet()) {
            for (BlockPos door : entry.getValue().doors()) {
                byDoor.computeIfAbsent(pos(door), k -> new HashSet<>()).add(entry.getKey());
            }
        }
        if (rooms.containsKey(file.startRoom())) {
            DungeonFile.Room start = rooms.get(file.startRoom());
            boolean own = start.doors().stream().anyMatch(door -> byDoor.get(pos(door)).size() == 1);
            if (!own) {
                report.warn("start_no_entrance", "The start room %s lists no door of its own (the way in); every door it "
                    + "lists is shared with another room", file.startRoom());
            }
            Set<String> reached = reach(file.startRoom(), rooms.keySet(), byDoor.values());
            for (String key : rooms.keySet()) {
                if (!reached.contains(key)) {
                    report.warn("not_connected", "Room %s shares no listed door position with a room reachable from the "
                        + "start (the world check matches whole doorways)", key);
                }
            }
        }
    }

    /** 4.63.0: what a room is to the run, for the checks. */
    private enum RoomRole {
        /** A doors file's room. */
        DOORS,
        /** A proximity file's encounter. */
        ENCOUNTER,
        /** A proximity file's start room (the entrance, not an encounter). */
        START,
        /** A proximity file's other rooms: transit areas that never spawn, clear or pay. */
        TRANSIT
    }

    /** 4.63.0: the largest trigger box side, in blocks. */
    public static final int MAX_TRIGGER_SIZE = 128;

    private static void checkRoom(String key, DungeonFile.Room room, Predicate<String> mobKnown,
                                  Predicate<String> lootTableKnown, Report report, RoomRole role) {
        var box = room.box();
        if (box.isEmpty()) {
            if (role == RoomRole.DOORS) {
                report.warn("no_box", "Room %s has no box", key);
            }
        } else if (room.boxGuessed()) {
            report.warn("box_guessed", "Room %s: the box was guessed by the export; check it and remove boxGuessed", key);
        }
        if (role == RoomRole.DOORS) {
            if (room.doors().isEmpty()) {
                report.error("no_doors", "Room %s has no doors, so it can never be entered or left", key);
            }
            if (!room.triggers().isEmpty()) {
                report.warn("triggers_ignored", "Room %s has triggers but the file's progression is doors, so they do "
                    + "nothing", key);
            }
            for (DungeonFile.Spawn spawn : room.spawns()) {
                if (!spawn.alternatives().isEmpty()) {
                    report.warn("alternatives_ignored", "Room %s: spawn alternatives are only used by proximity "
                        + "progression", key);
                    break;
                }
            }
        } else {
            checkProximityRoom(key, room, report, role);
        }
        if (room.respawns().isEmpty() && role != RoomRole.TRANSIT) {
            report.warn("no_respawns", "Room %s has no respawn point (players stay where they enter, downed players "
                + "respawn elsewhere)", key);
        }
        for (BlockPos respawn : room.respawns()) {
            if (box.isPresent() && !box.get().contains(respawn)) {
                report.warn("respawn_outside_box", "Room %s: respawn %s is outside the room's box", key, pos(respawn));
            }
        }
        if (room.spawns().isEmpty() && role == RoomRole.DOORS) {
            report.warn("no_spawns", "Room %s has no spawns, so it clears at once", key);
        }
        for (int index = 0; index < room.spawns().size(); index++) {
            DungeonFile.Spawn spawn = room.spawns().get(index);
            String label = spawnLabel(index, spawn);
            if (!mobKnown.test(spawn.mobId())) {
                report.error("unknown_mob", "Room %s: spawn %s has an unknown mob %s", key, label, spawn.mobId());
            }
            if (spawn.wave() < 1 || spawn.wave() > EntityDefinition.MAX_WAVE) {
                report.error("bad_wave", "Room %s: spawn %s has wave %s (allowed 1-%s)", key, label, spawn.wave(),
                    EntityDefinition.MAX_WAVE);
            }
            if (spawn.spawnCount() < 0 || spawn.spawnCount() > EntityDefinition.MAX_SPAWN_COUNT) {
                report.error("bad_count", "Room %s: spawn %s has spawnCount %s (allowed 0-%s)", key, label,
                    spawn.spawnCount(), EntityDefinition.MAX_SPAWN_COUNT);
            }
            if (box.isPresent()) {
                for (BlockPos at : spawn.mobPositions()) {
                    if (!box.get().contains(at)) {
                        report.warn("spawn_outside_box", "Room %s: spawn %s puts a mob at %s, outside the room's box",
                            key, label, pos(at));
                        break;
                    }
                }
            }
        }
        String lootTable = room.reward().lootTableId();
        if (lootTable != null && !lootTable.isBlank() && !lootTableKnown.test(lootTable)) {
            report.error("unknown_loot_table", "Room %s: the reward loot table %s does not exist", key, lootTable);
        }
        RoomObjectiveConfig objective = room.objective();
        if (objective.type() == RoomObjectiveConfig.Type.PROTECT) {
            if (objective.protectOffset().isEmpty()) {
                report.error("protect_no_position", "Room %s: the PROTECT objective has no protectOffset", key);
            }
            if (!mobKnown.test(objective.protectMobId())) {
                report.error("unknown_protect_mob", "Room %s: the PROTECT mob %s is unknown", key, objective.protectMobId());
            }
        }
        if (objective.type() == RoomObjectiveConfig.Type.REACH_ZONE && !objective.hasZone()) {
            report.warn("zone_missing", "Room %s: the REACH_ZONE objective has no zone, so it plays as kill-all", key);
        }
    }

    /** 4.63.0: one room of a proximity file. */
    private static void checkProximityRoom(String key, DungeonFile.Room room, Report report, RoomRole role) {
        if (!room.doors().isEmpty()) {
            report.error("doors_in_proximity", "Room %s lists doors; a proximity file has none (remove them)", key);
        }
        if (role != RoomRole.ENCOUNTER) {
            if (!room.spawns().isEmpty()) {
                report.warn("transit_spawns", "Room %s is not an encounter, so its %s spawns never spawn", key,
                    room.spawns().size());
            }
            if (!room.reward().isEmpty()) {
                report.warn("transit_reward", "Room %s is not an encounter, so its reward is never paid", key);
            }
            if (!room.triggers().isEmpty()) {
                report.warn("triggers_unused", "Room %s is not an encounter, so its triggers do nothing", key);
            }
            return;
        }
        if (room.triggers().isEmpty()) {
            report.error("encounter_no_triggers", "Encounter %s has no triggers, so it can never start", key);
        }
        for (int index = 0; index < room.triggers().size(); index++) {
            DungeonFile.Box trigger = room.triggers().get(index);
            BlockPos min = trigger.min();
            BlockPos max = trigger.max();
            int largest = Math.max(max.getX() - min.getX(), Math.max(max.getY() - min.getY(), max.getZ() - min.getZ())) + 1;
            if (largest > MAX_TRIGGER_SIZE) {
                report.error("trigger_too_big", "Encounter %s: trigger %s is %s blocks across (at most %s)", key,
                    index + 1, largest, MAX_TRIGGER_SIZE);
            }
        }
        if (room.spawns().isEmpty()) {
            report.error("encounter_no_spawns", "Encounter %s has no spawns (an encounter never clears on its own)", key);
        }
        for (int index = 0; index < room.spawns().size(); index++) {
            DungeonFile.Spawn spawn = room.spawns().get(index);
            if (spawn.wave() != 1) {
                report.error("proximity_waves", "Encounter %s: spawn %s has wave %s; an encounter is one wave (1)", key,
                    spawnLabel(index, spawn), spawn.wave());
            }
        }
        RoomObjectiveConfig.Type type = room.objective().type();
        if (type != RoomObjectiveConfig.Type.KILL_ALL && type != RoomObjectiveConfig.Type.KILL_BOSS) {
            report.error("proximity_objective", "Encounter %s: objective %s is not supported (kill_all or kill_boss)",
                key, type.getSerializedName());
        }
        if (room.objective().autoStart()) {
            report.warn("autostart_ignored", "Encounter %s: autoStart does nothing in a proximity file", key);
        }
    }

    /** 4.63.0: the encounter list and the final boss of a proximity file. */
    private static void checkProximity(DungeonFile file, Report report) {
        Map<String, DungeonFile.Room> rooms = file.rooms();
        List<String> encounters = file.encounters();
        if (encounters.isEmpty()) {
            report.error("proximity_no_encounters", "A proximity file needs \"encounters\": the rooms in the order they "
                + "are fought, the final room last");
            return;
        }
        Set<String> seen = new HashSet<>();
        for (String key : encounters) {
            if (!rooms.containsKey(key)) {
                report.error("encounter_unknown_room", "Encounter %s is not one of the rooms", key);
            }
            if (!seen.add(key)) {
                report.error("encounter_duplicate", "Encounter %s is listed more than once", key);
            }
            if (key.equals(file.startRoom())) {
                report.error("encounter_is_start", "The start room %s can't be an encounter (it is the entrance)", key);
            }
        }
        if (!encounters.getLast().equals(file.finalRoom())) {
            report.error("final_not_last", "The last encounter is %s, not the final room %s", encounters.getLast(),
                file.finalRoom());
        }
        // Triggers of different encounters may not overlap: one step would start two encounters' warnings in turn.
        List<String> keys = encounters.stream().distinct().filter(rooms::containsKey).toList();
        for (int a = 0; a < keys.size(); a++) {
            for (int b = a + 1; b < keys.size(); b++) {
                if (triggersOverlap(rooms.get(keys.get(a)), rooms.get(keys.get(b)))) {
                    report.error("triggers_overlap", "Encounters %s and %s have overlapping triggers", keys.get(a),
                        keys.get(b));
                }
            }
        }
        // Exactly one boss, in the final encounter: the run is won by its recorded death only.
        int bosses = 0;
        for (Map.Entry<String, DungeonFile.Room> entry : rooms.entrySet()) {
            for (int index = 0; index < entry.getValue().spawns().size(); index++) {
                DungeonFile.Spawn spawn = entry.getValue().spawns().get(index);
                if (!spawn.boss()) {
                    continue;
                }
                if (entry.getKey().equals(file.finalRoom())) {
                    bosses += spawn.mobCount();
                } else {
                    report.error("boss_outside_final", "Room %s: spawn %s is a boss; only the final encounter %s may "
                        + "have one", entry.getKey(), spawnLabel(index, spawn), file.finalRoom());
                }
            }
        }
        if (rooms.containsKey(file.finalRoom()) && bosses != 1) {
            report.error("final_boss_count", "The final encounter %s spawns %s bosses; it needs exactly one spawn with "
                + "\"boss\": true and spawnCount 1", file.finalRoom(), bosses);
        }
    }

    private static boolean triggersOverlap(DungeonFile.Room a, DungeonFile.Room b) {
        for (DungeonFile.Box boxA : a.triggers()) {
            for (DungeonFile.Box boxB : b.triggers()) {
                if (boxA.intersects(boxB)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Rooms reachable from {@code start} where each set in {@code links} connects its rooms. */
    private static Set<String> reach(String start, Set<String> rooms, java.util.Collection<Set<String>> links) {
        Set<String> reached = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(start);
        reached.add(start);
        while (!queue.isEmpty()) {
            String room = queue.poll();
            for (Set<String> link : links) {
                if (link.contains(room)) {
                    for (String other : link) {
                        if (rooms.contains(other) && reached.add(other)) {
                            queue.add(other);
                        }
                    }
                }
            }
        }
        return reached;
    }

    /**
     * Checks one instance (1-based {@code number}) whose boss spawner is at {@code anchor}: every position the file
     * uses must be loaded (else a note and nothing else), the anchor is a boss spawner, doors are phase blocks, the
     * doorways connect every room to the start room, and no mob or respawn is inside a block.
     */
    public static void checkInstance(DungeonFile file, ServerLevel level, BlockPos anchor, int number, Report report) {
        List<BlockPos> positions = new ArrayList<>();
        positions.add(anchor);
        for (DungeonFile.Room room : file.rooms().values()) {
            room.doors().forEach(door -> positions.add(anchor.offset(door)));
            room.respawns().forEach(respawn -> positions.add(anchor.offset(respawn)));
            for (DungeonFile.Spawn spawn : room.spawns()) {
                spawn.mobPositions().forEach(at -> positions.add(anchor.offset(at)));
                spawn.alternativePositions().forEach(at -> positions.add(anchor.offset(at)));
            }
            for (DungeonFile.Box trigger : room.triggers()) {
                positions.add(anchor.offset(trigger.min()));
                positions.add(anchor.offset(trigger.max()));
            }
        }
        for (BlockPos needed : positions) {
            if (!net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, needed)) {
                report.note("instance_unloaded", "Instance %s at %s is not loaded, so it was not checked (stand near it "
                    + "and check again)", number, pos(anchor));
                return;
            }
        }
        if (!(level.getBlockEntity(anchor) instanceof DungeonBossSpawnerBlockEntity)) {
            report.error("anchor_not_boss_spawner", "Instance %s: %s is not a dungeon boss spawner", number, pos(anchor));
        }
        if (file.isProximity()) {
            checkProximityInstance(file, level, anchor, number, report);
            return;
        }
        // Doorways, by their canonical anchor as the run graph sees them.
        Map<String, Set<String>> byDoorway = new LinkedHashMap<>();
        for (Map.Entry<String, DungeonFile.Room> entry : file.rooms().entrySet()) {
            for (BlockPos door : entry.getValue().doors()) {
                BlockPos absolute = anchor.offset(door);
                if (!(level.getBlockState(absolute).getBlock() instanceof PhaseBlock)) {
                    report.error("door_not_phase_block", "Instance %s: room %s door %s is not a phase block",
                        number, entry.getKey(), pos(door));
                    continue;
                }
                BlockPos doorway = RoomGraph.canonicalAnchor(RoomGraph.expandDoorGroup(level, absolute));
                byDoorway.computeIfAbsent(pos(doorway), k -> new HashSet<>()).add(entry.getKey());
            }
        }
        if (file.rooms().containsKey(file.startRoom())) {
            boolean own = byDoorway.values().stream().anyMatch(rooms -> rooms.size() == 1 && rooms.contains(file.startRoom()));
            if (!own) {
                report.error("start_no_entrance_world", "Instance %s: the start room %s has no doorway of its own (the way in)",
                    number, file.startRoom());
            }
            Set<String> reached = reach(file.startRoom(), file.rooms().keySet(), byDoorway.values());
            for (String key : file.rooms().keySet()) {
                if (!reached.contains(key)) {
                    report.error("unreachable", "Instance %s: room %s can't be reached from the start room through its "
                        + "doorways", number, key);
                }
            }
        }
        checkBlocks(file, level, anchor, number, report);
    }

    /** 4.63.0: a proximity file's instance: no doors to check, the spawn spots and their alternatives are. */
    private static void checkProximityInstance(DungeonFile file, ServerLevel level, BlockPos anchor, int number,
                                               Report report) {
        checkBlocks(file, level, anchor, number, report);
        for (String key : file.encounters()) {
            DungeonFile.Room room = file.rooms().get(key);
            if (room == null) {
                continue;
            }
            for (int index = 0; index < room.spawns().size(); index++) {
                DungeonFile.Spawn spawn = room.spawns().get(index);
                for (BlockPos at : spawn.alternativePositions()) {
                    if (solid(level, anchor.offset(at))) {
                        report.warn("alternative_in_block", "Instance %s: encounter %s spawn %s has an alternative "
                            + "inside a block at %s", number, key, spawnLabel(index, spawn), pos(at));
                        break;
                    }
                }
            }
        }
    }

    /** Mobs and respawns inside blocks. */
    private static void checkBlocks(DungeonFile file, ServerLevel level, BlockPos anchor, int number, Report report) {
        for (Map.Entry<String, DungeonFile.Room> entry : file.rooms().entrySet()) {
            DungeonFile.Room room = entry.getValue();
            for (int index = 0; index < room.spawns().size(); index++) {
                DungeonFile.Spawn spawn = room.spawns().get(index);
                for (BlockPos at : spawn.mobPositions()) {
                    if (solid(level, anchor.offset(at))) {
                        report.warn("spawn_in_block", "Instance %s: room %s spawn %s puts a mob inside a block at %s",
                            number, entry.getKey(), spawnLabel(index, spawn), pos(at));
                        break;
                    }
                }
            }
            for (BlockPos respawn : room.respawns()) {
                if (solid(level, anchor.offset(respawn))) {
                    report.warn("respawn_in_block", "Instance %s: room %s respawn %s is inside a block",
                        number, entry.getKey(), pos(respawn));
                }
            }
        }
    }

    /** Whether a mob standing at {@code pos} would be inside a block (feet or head). */
    public static boolean solid(ServerLevel level, BlockPos pos) {
        return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
            || !level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty();
    }
}
