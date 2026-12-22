package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.52.0 dungeon files: the format parses, round-trips, and the file checks find what they should. */
class DungeonFileTest {

    @BeforeAll
    static void bootstrap() {
        // EquipmentData.CODEC references ItemStack codecs, which require the registries to be loaded.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final String EXAMPLE = """
        {
          "activity": "falleneden:example",
          "startRoom": "hall",
          "finalRoom": "throne",
          "rooms": {
            "hall": {
              "name": "Entrance hall",
              "box": [[-20, 0, -10], [-5, 8, 10]],
              "doors": [[-21, 1, 0], [-5, 1, 0]],
              "respawns": [[-18, 1, 0]],
              "objective": { "type": "kill_all", "autoStart": false },
              "spawns": [
                { "at": [-12, 0, 3], "mobId": "minecraft:zombie", "spawnCount": 3 },
                { "at": [-12, 0, -3], "mobId": "minecraft:skeleton", "wave": 2, "name": "Archers" }
              ]
            },
            "throne": {
              "name": "Throne",
              "box": [[-4, 0, -10], [20, 12, 10]],
              "doors": [[-5, 1, 0]],
              "respawns": [[-2, 1, 0]],
              "objective": { "type": "kill_boss", "autoStart": true },
              "reward": { "lootTableId": "minecraft:chests/simple_dungeon" },
              "spawns": [
                { "at": [10, 0, 0], "mobId": "minecraft:wither_skeleton", "boss": true }
              ]
            }
          }
        }
        """;

    /** The 4.52.0 example (a doors file), for the 4.63.0 tests. */
    static String exampleJson() {
        return EXAMPLE;
    }

    private static DungeonFile parse(String json) {
        return DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    private static DungeonFileCheck.Report check(DungeonFile file) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        DungeonFileCheck.checkFile(file,
            mob -> Set.of("minecraft:zombie", "minecraft:skeleton", "minecraft:wither_skeleton", "minecraft:villager").contains(mob),
            table -> table.equals("minecraft:chests/simple_dungeon"), report);
        return report;
    }

    @Test
    void exampleParsesAndRoundTrips() {
        DungeonFile file = parse(EXAMPLE);
        assertEquals("hall", file.startRoom());
        assertEquals(2, file.rooms().size());
        DungeonFile.Room hall = file.rooms().get("hall");
        assertEquals(new BlockPos(-5, 8, 10), hall.box().orElseThrow().max());
        assertEquals(3, hall.spawns().getFirst().spawnCount());
        assertEquals(2, hall.spawns().get(1).wave());
        assertTrue(file.rooms().get("throne").spawns().getFirst().boss());
        assertTrue(file.rooms().get("throne").objective().autoStart());
        assertEquals(RoomObjectiveConfig.Type.KILL_BOSS, file.rooms().get("throne").objective().type());
        // Defaults: mobs 1 above "at", scale minions on.
        DungeonFile.Spawn zombie = hall.spawns().getFirst();
        assertEquals(java.util.List.of(new BlockPos(-12, 1, 3)), zombie.mobPositions());
        assertTrue(zombie.scaleMinions());
        var encoded = DungeonFile.CODEC.encodeStart(JsonOps.INSTANCE, file).getOrThrow();
        assertEquals(file, DungeonFile.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
    }

    @Test
    void cleanExampleHasNoErrorsOrWarnings() {
        DungeonFileCheck.Report report = check(parse(EXAMPLE));
        assertEquals(0, report.count(DungeonFileCheck.Severity.ERROR), report.issues().toString());
        assertEquals(0, report.count(DungeonFileCheck.Severity.WARNING), report.issues().toString());
    }

    @Test
    void checksFindTheMistakes() {
        String broken = EXAMPLE
            .replace("\"finalRoom\": \"throne\"", "\"finalRoom\": \"thorne\"")
            .replace("minecraft:skeleton", "minecraft:skeletn")
            .replace("\"wave\": 2", "\"wave\": 0")
            .replace("minecraft:chests/simple_dungeon", "minecraft:chests/nope")
            .replace("[[-4, 0, -10], [20, 12, 10]]", "[[-6, 0, -10], [20, 12, 10]]")
            .replace("{ \"type\": \"kill_all\", \"autoStart\": false }", "{ \"type\": \"protect\" }")
            .replace("[10, 0, 0]", "[30, 0, 0]");
        DungeonFileCheck.Report report = check(parse(broken));
        for (String code : new String[]{"missing_final_room", "unknown_mob", "bad_wave", "unknown_loot_table",
                "boxes_overlap", "protect_no_position", "spawn_outside_box"}) {
            assertTrue(report.has(code), code + " in " + report.issues());
        }
    }

    @Test
    void connectionsAndEntrance() {
        // The throne's door is moved: the rooms no longer share a listed door position.
        DungeonFileCheck.Report report = check(parse(EXAMPLE.replace("\"doors\": [[-5, 1, 0]]", "\"doors\": [[-5, 2, 0]]")));
        assertTrue(report.has("not_connected"), report.issues().toString());
        // The hall loses its own door: no way in.
        report = check(parse(EXAMPLE.replace("[[-21, 1, 0], [-5, 1, 0]]", "[[-5, 1, 0]]")));
        assertTrue(report.has("start_no_entrance"), report.issues().toString());
        assertFalse(report.has("not_connected"));
    }

    @Test
    void configCopiesAreFoundByNamespaceFolder(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("falleneden/sub"));
        Files.writeString(root.resolve("falleneden/sub/example.json"), EXAMPLE);
        Files.writeString(root.resolve("falleneden/broken.json"), "{ not json");
        Files.writeString(root.resolve("loose.json"), EXAMPLE); // not in a namespace folder: skipped
        var copies = DungeonFiles.readConfigCopies(net.minecraft.core.RegistryAccess.EMPTY, root);
        assertEquals(Set.of("falleneden:sub/example", "falleneden:broken"),
            copies.keySet().stream().map(Object::toString).collect(java.util.stream.Collectors.toSet()));
        assertTrue(copies.values().stream().filter(e -> e.id().getPath().equals("sub/example")).findFirst().orElseThrow().ok());
        assertFalse(copies.values().stream().filter(e -> e.id().getPath().equals("broken")).findFirst().orElseThrow().ok());
    }
}
