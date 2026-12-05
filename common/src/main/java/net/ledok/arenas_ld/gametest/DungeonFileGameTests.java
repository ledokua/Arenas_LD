package net.ledok.arenas_ld.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;

/**
 * 4.52.0 dungeon file world checks: doorways match as whole phase-block groups (two rooms may list different blocks of
 * one doorway), a door that isn't a phase block and the room it cuts off are errors, a mob inside a block is a warning.
 */
public final class DungeonFileGameTests {
    private static final BlockPos ANCHOR = new BlockPos(1, 1, 1);

    private DungeonFileGameTests() {
    }

    /** Hall: own entrance at (0,0,2) and the shared doorway (2,0,2)-(2,1,2); throne lists the doorway's upper block. */
    private static String file(String throneDoor, String hallSpawn) {
        return """
            {
              "startRoom": "hall", "finalRoom": "throne",
              "rooms": {
                "hall": { "doors": [[0, 0, 2], [2, 0, 2]], "respawns": [[1, 0, 3]],
                          "spawns": [{ "at": %s, "mobId": "minecraft:zombie" }] },
                "throne": { "doors": [%s], "respawns": [[4, 0, 3]],
                            "spawns": [{ "at": [4, -1, 4], "mobId": "minecraft:zombie" }] }
              }
            }
            """.formatted(hallSpawn, throneDoor);
    }

    private static DungeonFileCheck.Report check(GameTestHelper helper, String json) {
        DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        DungeonFileCheck.checkInstance(file, helper.getLevel(), helper.absolutePos(ANCHOR), 1, report);
        return report;
    }

    public static void worldChecks(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        BlockPos base = ANCHOR;
        helper.setBlock(base.offset(0, 0, 2), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(base.offset(2, 0, 2), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(base.offset(2, 1, 2), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(base.offset(5, 0, 5), Blocks.STONE);
        helper.runAfterDelay(2, () -> {
            // Clean: the throne lists the doorway's upper block, the hall its lower one: still connected.
            DungeonFileCheck.Report clean = check(helper, file("[2, 1, 2]", "[1, -1, 4]"));
            helper.assertTrue(clean.count(DungeonFileCheck.Severity.ERROR) == 0
                && clean.count(DungeonFileCheck.Severity.WARNING) == 0, "clean: " + clean.issues());

            // The throne's door points at air: not a phase block, and the throne is cut off.
            DungeonFileCheck.Report cut = check(helper, file("[3, 0, 2]", "[1, -1, 4]"));
            helper.assertTrue(cut.has("door_not_phase_block") && cut.has("unreachable"), "cut off: " + cut.issues());

            // A hall mob inside the stone block at (5, 0, 5) (spawn at (5, -1, 5), mobs 1 above).
            DungeonFileCheck.Report inside = check(helper, file("[2, 1, 2]", "[5, -1, 5]"));
            helper.assertTrue(inside.has("spawn_in_block"), "inside a block: " + inside.issues());

            // The anchor is not a boss spawner when checked one block off.
            DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString(file("[2, 1, 2]", "[1, -1, 4]"))).getOrThrow();
            DungeonFileCheck.Report off = new DungeonFileCheck.Report();
            DungeonFileCheck.checkInstance(file, helper.getLevel(), helper.absolutePos(ANCHOR.above(3)), 1, off);
            helper.assertTrue(off.has("anchor_not_boss_spawner"), "wrong anchor: " + off.issues());
            helper.succeed();
        });
    }
}
