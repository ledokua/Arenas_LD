package net.ledok.arenas_ld.gametest;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.ledok.arenas_ld.api.DungeonBlueprint;
import net.ledok.arenas_ld.api.DungeonBlueprintImport;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

public final class DungeonBlueprintGameTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE)
    public void blueprintRoundTrip(GameTestHelper helper) {
        placeDungeon(helper, 1);
        placeDungeon(helper, 5);
        var level = helper.getLevel();
        var boss = (DungeonBossSpawnerBlockEntity) helper.getBlockEntity(pos(1, 2));
        var room = (RoomControllerBlockEntity) helper.getBlockEntity(pos(1, 3));
        var finalRoom = (RoomControllerBlockEntity) helper.getBlockEntity(pos(1, 6));
        var mob = (MobSpawnerBlockEntity) helper.getBlockEntity(pos(1, 4));
        boss.addRoom(helper.absolutePos(pos(1, 3)));
        boss.addRoom(helper.absolutePos(pos(1, 6)));
        boss.setRoomMarker(room.getBlockPos(), false);
        boss.setRoomMarker(finalRoom.getBlockPos(), true);
        boss.setEntrancePosition(helper.absolutePos(pos(2, 2)), level.dimension());
        room.setRoomName("Source chamber");
        room.addSpawner(helper.absolutePos(pos(1, 4)));
        room.toggleDoor(helper.absolutePos(pos(1, 5)));
        room.setRespawnPointOffsets(List.of(new BlockPos(1, 0, 0)));
        finalRoom.addSpawner(boss.getBlockPos());
        finalRoom.setRespawnPointOffsets(List.of(new BlockPos(1, 0, 0)));
        // Build the bridge after linking the endpoints, as in older saves with two anchors for one doorway.
        room.toggleDoor(helper.absolutePos(pos(1, 7)));
        finalRoom.toggleDoor(helper.absolutePos(pos(1, 7).above(2)));
        helper.setBlock(pos(1, 7).above(), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(pos(5, 7).above(), BlockRegistry.PHASE_BLOCK);
        mob.setSpawnerName("Source wave");

        helper.runAfterDelay(3, () -> {
            var server = level.getServer();
            var source = (DungeonControllerBlockEntity) helper.getBlockEntity(pos(1, 1));
            var target = (DungeonControllerBlockEntity) helper.getBlockEntity(pos(5, 1));
            var targetRoom = (RoomControllerBlockEntity) helper.getBlockEntity(pos(5, 3));
            var targetMob = (MobSpawnerBlockEntity) helper.getBlockEntity(pos(5, 4));
            BlockPos destination = helper.absolutePos(pos(5, 2));
            source.addInstance(boss.getBlockPos(), level.dimension());
            source.setHpScalePerPlayer(0.5);
            target.setDungeonName("Destination");
            var exported = DungeonBlueprint.export(server, source.activityId().toString(), 1);
            String activity = target.activityId().toString();
            String dimension = level.dimension().location().toString();
            var preview = DungeonBlueprintImport.preview(server, activity, dimension,
                destination.getX(), destination.getY(), destination.getZ(), exported);
            helper.assertTrue(target.getInstances().isEmpty() && targetRoom.getSpawnerPositions().isEmpty(),
                "preview is read-only");
            String firstToken = preview.get("previewToken").getAsString();
            targetRoom.setRoomName("Edited after preview");
            expectRefused(helper, () -> DungeonBlueprintImport.apply(server, firstToken));
            helper.assertTrue(targetRoom.getRoomName().equals("Edited after preview"), "stale preview leaves edits intact");

            var geometryPreview = DungeonBlueprintImport.preview(server, activity, dimension,
                destination.getX(), destination.getY(), destination.getZ(), exported);
            helper.setBlock(pos(5, 7).above(), Blocks.AIR);
            expectRefused(helper, () -> DungeonBlueprintImport.apply(server, geometryPreview.get("previewToken").getAsString()));
            helper.assertTrue(target.getInstances().isEmpty(), "stale doorway leaves the controller unlinked");
            helper.setBlock(pos(5, 7).above(), BlockRegistry.PHASE_BLOCK);

            var fresh = DungeonBlueprintImport.preview(server, activity, dimension,
                destination.getX(), destination.getY(), destination.getZ(), exported);
            var result = DungeonBlueprintImport.apply(server, fresh.get("previewToken").getAsString());
            helper.assertTrue(target.getInstances().equals(List.of(destination)) && target.getDungeonName().equals("Destination"),
                "apply registers exactly one instance and preserves the target controller name");
            helper.assertTrue(target.getHpScalePerPlayer() == 0.5 && targetRoom.getRoomName().equals("Source chamber")
                && targetMob.getSpawnerName().equals("Source wave"), "apply transfers controller, room, and spawner setup");
            helper.assertTrue(targetRoom.getSpawnerPositions().equals(List.of(helper.absolutePos(pos(5, 4)))),
                "spawner link is relative to the copied room");

            DungeonBlueprintImport.undo(server, result.get("undoToken").getAsString());
            helper.assertTrue(target.getInstances().isEmpty() && targetRoom.getRoomName().equals("Edited after preview")
                && targetMob.getSpawnerName().isEmpty(), "undo restores the target's previous configuration");
            helper.assertTrue(source.getInstances().equals(List.of(boss.getBlockPos())), "source links are unchanged");
            helper.succeed();
        });
    }

    private static void placeDungeon(GameTestHelper helper, int x) {
        helper.setBlock(pos(x, 1), BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(pos(x, 2), BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(pos(x, 3), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(pos(x, 4), BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(pos(x, 5), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(pos(x, 6), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(pos(x, 7), BlockRegistry.PHASE_BLOCK);
        helper.setBlock(pos(x, 7).above(2), BlockRegistry.PHASE_BLOCK);
    }

    private static BlockPos pos(int x, int z) {
        return new BlockPos(x, 1, z);
    }

    private static void expectRefused(GameTestHelper helper, Runnable action) {
        try {
            action.run();
            helper.fail("stale blueprint preview should be refused");
        } catch (IllegalStateException expected) {
            helper.assertTrue(expected.getMessage().contains("changed since preview"), expected.getMessage());
        }
    }
}
