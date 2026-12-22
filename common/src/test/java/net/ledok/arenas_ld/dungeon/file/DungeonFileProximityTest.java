package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.63.0 proximity progression: the format, its defaults, round trips and the file checks. */
class DungeonFileProximityTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A synthetic proximity file: entrance, a transit corridor, two encounters, the boss last. */
    static final String PROXIMITY = """
        {
          "activity": "arenas_ld:test_proximity",
          "progression": "proximity",
          "startRoom": "gate",
          "finalRoom": "keep",
          "encounters": ["court", "hall", "keep"],
          "proximity": { "warningTicks": 40 },
          "testNoPayout": true,
          "rooms": {
            "gate": { "name": "Gate", "respawns": [[0, 1, 0]] },
            "corridor": { "name": "Corridor", "box": [[2, 0, -2], [8, 4, 2]] },
            "court": {
              "name": "Court",
              "box": [[10, 0, -6], [20, 6, 6]],
              "triggers": [ [[11, 1, -5], [19, 3, 5]], [[9, 1, -1], [9, 3, 1]] ],
              "respawns": [[11, 1, 0]],
              "spawns": [
                { "at": [15, 0, 0], "mobId": "minecraft:zombie", "spawnCount": 2,
                  "spawnOffsets": [[0, 1, 0], [1, 1, 0]], "alternatives": [[0, 1, 3], [1, 1, 3]] }
              ]
            },
            "hall": {
              "name": "Hall",
              "triggers": [ [[22, 1, -3], [30, 3, 3]] ],
              "respawns": [[22, 1, 0]],
              "reward": { "currency": 5 },
              "spawns": [ { "at": [26, 0, 0], "mobId": "minecraft:skeleton" } ]
            },
            "keep": {
              "name": "Keep",
              "triggers": [ [[32, 1, -3], [40, 5, 3]] ],
              "respawns": [[32, 1, 0]],
              "objective": { "type": "kill_boss" },
              "spawns": [
                { "at": [36, 0, 0], "mobId": "minecraft:wither_skeleton", "boss": true },
                { "at": [38, 0, 2], "mobId": "minecraft:zombie" }
              ]
            }
          }
        }
        """;

    static DungeonFile parse(String json) {
        return DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    private static JsonObject encode(DungeonFile file) {
        return DungeonFile.CODEC.encodeStart(JsonOps.INSTANCE, file).getOrThrow().getAsJsonObject();
    }

    static DungeonFileCheck.Report check(DungeonFile file) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        DungeonFileCheck.checkFile(file,
            mob -> Set.of("minecraft:zombie", "minecraft:skeleton", "minecraft:wither_skeleton").contains(mob),
            table -> true, report);
        return report;
    }

    private static Set<String> codes(DungeonFileCheck.Report report, DungeonFileCheck.Severity severity) {
        return report.issues().stream().filter(issue -> issue.severity() == severity)
            .map(DungeonFileCheck.Issue::code).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void proximityFileParsesAndRoundTrips() {
        DungeonFile file = parse(PROXIMITY);
        assertTrue(file.isProximity());
        assertEquals(List.of("court", "hall", "keep"), file.encounters());
        assertTrue(file.testNoPayout());
        // A partial policy: the rest are the defaults.
        assertEquals(new DungeonFile.ProximityPolicy(40, 5, 1, 40, 5), file.proximity());
        DungeonFile.Room court = file.rooms().get("court");
        assertEquals(2, court.triggers().size());
        // Corners in either order: the box is the same.
        assertTrue(court.triggered(new BlockPos(9, 2, 0)));
        assertTrue(court.triggered(new BlockPos(19, 3, -5)));
        assertFalse(court.triggered(new BlockPos(19, 4, -5)), "above the trigger");
        assertFalse(court.triggered(new BlockPos(8, 2, 0)));
        DungeonFile.Spawn zombies = court.spawns().getFirst();
        assertEquals(List.of(new BlockPos(15, 1, 3), new BlockPos(16, 1, 3)), zombies.alternativePositions());
        assertEquals(2, zombies.mobCount());

        JsonObject encoded = encode(file);
        assertEquals("proximity", encoded.get("progression").getAsString());
        // Only the policy fields that differ from the defaults are written.
        assertEquals(Set.of("warningTicks"), encoded.getAsJsonObject("proximity").keySet());
        assertEquals(file, DungeonFile.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
    }

    @Test
    void doorsFilesEncodeExactlyAsBefore() {
        // The 4.52.0 example, a doors file: none of the 4.63.0 fields appear when it is written again.
        DungeonFile doors = parse(DungeonFileTest.exampleJson());
        assertEquals(DungeonFile.Progression.DOORS, doors.progression());
        assertEquals(List.of(), doors.encounters());
        assertEquals(DungeonFile.ProximityPolicy.DEFAULT, doors.proximity());
        assertFalse(doors.testNoPayout());
        JsonObject encoded = encode(doors);
        for (String key : List.of("progression", "encounters", "proximity", "testNoPayout")) {
            assertFalse(encoded.has(key), key + " written for a doors file");
        }
        for (var room : encoded.getAsJsonObject("rooms").entrySet()) {
            assertFalse(room.getValue().getAsJsonObject().has("triggers"));
            for (JsonElement spawn : room.getValue().getAsJsonObject().getAsJsonArray("spawns")) {
                assertFalse(spawn.getAsJsonObject().has("alternatives"));
            }
        }
        // The same JSON as a file built with the pre-4.63.0 constructors.
        DungeonFile.Room hall = doors.rooms().get("hall");
        DungeonFile.Room oldHall = new DungeonFile.Room(hall.name(), hall.box(), hall.boxGuessed(), hall.doors(),
            hall.respawns(), hall.objective(), hall.reward(), hall.spawns());
        assertEquals(hall, oldHall);
        DungeonFile old = new DungeonFile(doors.activity(), doors.startRoom(), doors.finalRoom(), doors.rooms(),
            doors.startButton());
        assertEquals(encoded, encode(old));
        assertEquals(doors, DungeonFile.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
    }

    @Test
    void cleanProximityFileHasNoErrors() {
        DungeonFileCheck.Report report = check(parse(PROXIMITY));
        assertEquals(Set.of(), codes(report, DungeonFileCheck.Severity.ERROR), report.issues().toString());
        // The corridor is a transit area without spawns or triggers: nothing to warn about; nor no_box / no_doors.
        assertEquals(Set.of(), codes(report, DungeonFileCheck.Severity.WARNING), report.issues().toString());
    }

    @Test
    void encounterListMistakes() {
        assertTrue(check(parse(PROXIMITY.replace("\"encounters\": [\"court\", \"hall\", \"keep\"],", "")))
            .has("proximity_no_encounters"));
        DungeonFileCheck.Report report = check(parse(PROXIMITY.replace("[\"court\", \"hall\", \"keep\"]",
            "[\"gate\", \"court\", \"court\", \"crypt\", \"keep\", \"hall\"]")));
        for (String code : List.of("encounter_is_start", "encounter_duplicate", "encounter_unknown_room",
                "final_not_last", "encounter_no_triggers")) {
            assertTrue(report.has(code), code + " in " + report.issues());
        }
    }

    @Test
    void encounterContentMistakes() {
        // Hall without triggers; court spawns on wave 2; the keep's objective is survive.
        String broken = PROXIMITY
            .replace("\"triggers\": [ [[22, 1, -3], [30, 3, 3]] ],", "")
            .replace("\"alternatives\": [[0, 1, 3], [1, 1, 3]] }", "\"alternatives\": [[0, 1, 3], [1, 1, 3]], \"wave\": 2 }")
            .replace("{ \"type\": \"kill_boss\" }", "{ \"type\": \"survive\", \"autoStart\": true }");
        DungeonFileCheck.Report report = check(parse(broken));
        for (String code : List.of("encounter_no_triggers", "proximity_waves", "proximity_objective")) {
            assertTrue(report.has(code), code + " in " + report.issues());
        }
        assertTrue(codes(report, DungeonFileCheck.Severity.WARNING).contains("autostart_ignored"));

        // An encounter with no spawns, and a trigger 200 blocks across.
        report = check(parse(PROXIMITY
            .replace("\"spawns\": [ { \"at\": [26, 0, 0], \"mobId\": \"minecraft:skeleton\" } ]", "\"spawns\": []")
            .replace("[[22, 1, -3], [30, 3, 3]]", "[[22, 1, -3], [222, 3, 3]]")));
        assertTrue(report.has("encounter_no_spawns"), report.issues().toString());
        assertTrue(report.has("trigger_too_big"), report.issues().toString());
    }

    @Test
    void overlappingTriggersOfTwoEncounters() {
        // The hall's trigger reaches into the court's.
        DungeonFileCheck.Report report = check(parse(PROXIMITY.replace("[[22, 1, -3], [30, 3, 3]]", "[[18, 1, -3], [30, 3, 3]]")));
        assertTrue(report.has("triggers_overlap"), report.issues().toString());
    }

    @Test
    void theFinalBossRules() {
        // No boss at all.
        DungeonFileCheck.Report report = check(parse(PROXIMITY.replace("\"mobId\": \"minecraft:wither_skeleton\", \"boss\": true",
            "\"mobId\": \"minecraft:wither_skeleton\"")));
        assertTrue(report.has("final_boss_count"), report.issues().toString());
        // Two bosses from one spawn.
        report = check(parse(PROXIMITY.replace("\"mobId\": \"minecraft:wither_skeleton\", \"boss\": true",
            "\"mobId\": \"minecraft:wither_skeleton\", \"boss\": true, \"spawnCount\": 2")));
        assertTrue(report.has("final_boss_count"), report.issues().toString());
        // A boss in another encounter.
        report = check(parse(PROXIMITY.replace("{ \"at\": [26, 0, 0], \"mobId\": \"minecraft:skeleton\" }",
            "{ \"at\": [26, 0, 0], \"mobId\": \"minecraft:skeleton\", \"boss\": true }")));
        assertTrue(report.has("boss_outside_final"), report.issues().toString());
    }

    @Test
    void doorsAndTransitRooms() {
        // A proximity file with doors is refused; a transit room's spawns and reward are flagged.
        String withDoors = PROXIMITY
            .replace("\"corridor\": { \"name\": \"Corridor\", \"box\": [[2, 0, -2], [8, 4, 2]] }",
                "\"corridor\": { \"name\": \"Corridor\", \"doors\": [[2, 1, 0]], \"reward\": { \"currency\": 3 }, "
                    + "\"spawns\": [ { \"at\": [5, 0, 0], \"mobId\": \"minecraft:zombie\" } ] }");
        DungeonFileCheck.Report report = check(parse(withDoors));
        assertTrue(report.has("doors_in_proximity"), report.issues().toString());
        assertTrue(codes(report, DungeonFileCheck.Severity.WARNING).containsAll(Set.of("transit_spawns", "transit_reward")),
            report.issues().toString());
        // No door checks for a proximity file.
        assertFalse(report.has("no_doors"));
        assertFalse(report.has("start_no_entrance"));
        assertFalse(report.has("not_connected"));
    }

    @Test
    void doorsFilesWarnAboutProximityFields() {
        String doorsWithTriggers = PROXIMITY.replace("\"progression\": \"proximity\",", "");
        DungeonFileCheck.Report report = check(parse(doorsWithTriggers));
        Set<String> warnings = codes(report, DungeonFileCheck.Severity.WARNING);
        assertTrue(warnings.containsAll(Set.of("encounters_ignored", "triggers_ignored", "alternatives_ignored")),
            report.issues().toString());
        assertTrue(report.has("no_doors"), "a doors file still needs its doors");
    }

    @Test
    void editsKeepTheNewFields() {
        DungeonFile file = parse(PROXIMITY);
        // A rename, a spawn edit and the start button keep triggers, alternatives and the proximity fields.
        DungeonFile edited = DungeonFileEdit.rename(file, "court", "Courtyard");
        edited = DungeonFileEdit.editSpawn(edited, "court", 1, spawn -> DungeonFileEdit.withMob(spawn, "minecraft:husk"));
        edited = DungeonFileEdit.setStartButton(edited, true);
        assertEquals(file.rooms().get("court").triggers(), edited.rooms().get("court").triggers());
        assertEquals(file.rooms().get("court").spawns().getFirst().alternatives(),
            edited.rooms().get("court").spawns().getFirst().alternatives());
        assertEquals("minecraft:husk", edited.rooms().get("court").spawns().getFirst().mobId());
        assertTrue(edited.isProximity());
        assertEquals(file.encounters(), edited.encounters());
        assertEquals(file.proximity(), edited.proximity());
        assertTrue(edited.testNoPayout());

        // Removing a room takes it out of the encounters too.
        assertEquals(List.of("court", "keep"), DungeonFileEdit.removeRoom(file, "hall").encounters());
        // Proximity is refused while a room lists doors; encounters must be rooms, each once.
        DungeonFile withDoor = DungeonFileEdit.toggleDoor(file.withProgression(DungeonFile.Progression.DOORS), "court",
            new BlockPos(9, 1, 0)).getKey();
        assertThrows(DungeonFileEdit.EditException.class,
            () -> DungeonFileEdit.setProgression(withDoor, DungeonFile.Progression.PROXIMITY));
        assertThrows(DungeonFileEdit.EditException.class,
            () -> DungeonFileEdit.setEncounters(file, List.of("court", "court")));
        assertThrows(DungeonFileEdit.EditException.class,
            () -> DungeonFileEdit.setEncounters(file, List.of("court", "nowhere")));
        assertEquals(List.of("hall", "keep"), DungeonFileEdit.setEncounters(file, List.of("hall", "keep")).encounters());
        assertFalse(DungeonFileEdit.setTestNoPayout(file, false).testNoPayout());
    }
}
