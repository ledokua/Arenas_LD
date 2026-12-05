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
        for (Map.Entry<String, DungeonFile.Room> entry : rooms.entrySet()) {
            checkRoom(entry.getKey(), entry.getValue(), mobKnown, lootTableKnown, report);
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

    private static void checkRoom(String key, DungeonFile.Room room, Predicate<String> mobKnown,
                                  Predicate<String> lootTableKnown, Report report) {
        var box = room.box();
        if (box.isEmpty()) {
            report.warn("no_box", "Room %s has no box", key);
        } else if (room.boxGuessed()) {
            report.warn("box_guessed", "Room %s: the box was guessed by the export; check it and remove boxGuessed", key);
        }
        if (room.doors().isEmpty()) {
            report.error("no_doors", "Room %s has no doors, so it can never be entered or left", key);
        }
        if (room.respawns().isEmpty()) {
            report.warn("no_respawns", "Room %s has no respawn point (players stay where they enter, downed players "
                + "respawn elsewhere)", key);
        }
        for (BlockPos respawn : room.respawns()) {
            if (box.isPresent() && !box.get().contains(respawn)) {
                report.warn("respawn_outside_box", "Room %s: respawn %s is outside the room's box", key, pos(respawn));
            }
        }
        if (room.spawns().isEmpty()) {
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
