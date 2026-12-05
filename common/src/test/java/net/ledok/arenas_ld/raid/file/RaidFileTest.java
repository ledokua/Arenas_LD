package net.ledok.arenas_ld.raid.file;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.56.0 raid files: the format parses and round-trips, and the file check finds what it should. */
class RaidFileTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** The example in docs/DUNGEON-FILES.md ("Raid files"). */
    static final String EXAMPLE = """
        {
          "activity": "falleneden:raid_dragon",
          "box": [[-40, -4, -40], [40, 30, 40]],
          "entrance": [0, 1, -30],
          "respawns": [[-10, 1, -25], [10, 1, -25]],
          "boss": {
            "at": [0, 0, 0],
            "spawnOffsets": [[0, 1, 12]],
            "mobId": "minecraft:wither_skeleton",
            "attributes": [
              { "id": "minecraft:generic.max_health", "value": 1200 }
            ],
            "nbt": "",
            "splitStrength": 100,
            "scaleMinions": true
          },
          "doors": "a later addition: unknown keys are ignored"
        }
        """;

    private static RaidFile parse(String json) {
        return RaidFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    private static DungeonFileCheck.Report check(RaidFile file) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        RaidFileCheck.checkFile(file, mob -> mob.startsWith("minecraft:"), report);
        return report;
    }

    @Test
    void parsesAndRoundTrips() {
        RaidFile file = parse(EXAMPLE);
        assertEquals(new BlockPos(0, 1, -30), file.entrance());
        assertEquals(new BlockPos(0, 1, 12), file.bossPos());
        assertEquals(List.of(new BlockPos(0, 1, 12)), file.definition().spawnOffsets());
        assertEquals(1200, file.definition().attributes().getFirst().value());
        var json = RaidFile.CODEC.encodeStart(JsonOps.INSTANCE, file).getOrThrow();
        assertEquals(file.entrance(), RaidFile.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().entrance());
    }

    @Test
    void bossWithoutOffsetsStandsOnTopOfItsSpot() {
        RaidFile file = parse(EXAMPLE.replace("\"spawnOffsets\": [[0, 1, 12]],", "").replace("\"at\": [0, 0, 0]",
            "\"at\": [2, 0, 3]"));
        assertEquals(new BlockPos(2, 1, 3), file.bossPos());
    }

    @Test
    void entranceIsRequired() {
        assertTrue(RaidFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
            EXAMPLE.replace("\"entrance\": [0, 1, -30],", ""))).error().isPresent());
    }

    @Test
    void cleanExampleChecksClean() {
        DungeonFileCheck.Report report = check(parse(EXAMPLE));
        assertEquals(0, report.count(DungeonFileCheck.Severity.ERROR), report.issues().toString());
        assertEquals(0, report.count(DungeonFileCheck.Severity.WARNING), report.issues().toString());
    }

    @Test
    void checkFindsProblems() {
        DungeonFileCheck.Report report = check(parse(EXAMPLE
            .replace("\"entrance\": [0, 1, -30]", "\"entrance\": [0, 1, -90]")
            .replace("[10, 1, -25]", "[100, 1, -25]")
            .replace("minecraft:wither_skeleton", "nope:dragon")
            .replace("\"spawnOffsets\": [[0, 1, 12]]", "\"spawnOffsets\": [[0, 1, 12], [0, 1, 99]]")));
        for (String code : List.of("entrance_outside_box", "respawn_outside_arena", "boss_unknown_mob", "boss_extra_spawns")) {
            assertTrue(report.has(code), code + ": " + report.issues());
        }
        assertFalse(report.has("boss_outside_box"), "the boss spot is the first offset, inside the box");
        report = check(parse(EXAMPLE.replace("\"box\": [[-40, -4, -40], [40, 30, 40]],", "")
            .replace("\"activity\": \"falleneden:raid_dragon\",", "")));
        assertTrue(report.has("no_arena_box") && report.has("no_activity"), report.issues().toString());
    }
}
