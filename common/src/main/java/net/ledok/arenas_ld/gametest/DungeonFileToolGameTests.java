package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileTool;
import net.ledok.arenas_ld.dungeon.file.DungeonFiles;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.registry.ItemRegistry;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 4.55.0 Dungeon Tool file mode: a boss spawner made with an empty file gets a room from the tool screen ("+"), then
 * clicks set its box corner, a doorway (any block of it, saved as the lowest), a respawn point (on top of the clicked
 * block) and a spawn (clicked again: gone); a non-phase block is no doorway. Every edit lands in the working copy.
 */
public final class DungeonFileToolGameTests {
    private static final BlockPos ANCHOR = new BlockPos(1, 1, 1);
    private static final BlockPos DOOR_LOW = new BlockPos(4, 1, 1);
    private static final BlockPos DOOR_HIGH = new BlockPos(4, 2, 1);
    private static final BlockPos FLOOR = new BlockPos(2, 0, 3);

    private DungeonFileToolGameTests() {
    }

    public static void fileTool(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(DOOR_LOW, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(DOOR_HIGH, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(FLOOR, Blocks.STONE);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_tool_"
                + UUID.randomUUID().toString().substring(0, 8));
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> before = DungeonFiles.all();
            ServerPlayer player = builder(helper);
            try {
                DungeonFileTool.save(level.getServer(), id, new DungeonFile(Optional.empty(), "", "", Map.of()));
                dbs.setDungeonFileId(id);
                ItemStack stack = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT
                    .withMode(DungeonToolItem.Mode.DUNGEON_FILE.ordinal()));

                DungeonFileTool.select(player, level, stack, data(stack), dbs);
                helper.assertTrue(data(stack).sourcePos().equals(Optional.of(dbs.getBlockPos())), "selected");
                DungeonFileTool.setTarget(player, stack, "+", DungeonFileTool.Action.BOX_A.ordinal());
                helper.assertTrue(data(stack).fileRoom().equals(Optional.of("room1")), "a new room picked: " + data(stack));

                click(player, level, stack, helper.absolutePos(new BlockPos(0, 1, 0)));
                act(player, stack, DungeonFileTool.Action.DOOR);
                click(player, level, stack, helper.absolutePos(DOOR_HIGH));
                click(player, level, stack, helper.absolutePos(FLOOR)); // stone: no doorway
                act(player, stack, DungeonFileTool.Action.RESPAWN);
                click(player, level, stack, helper.absolutePos(FLOOR));
                act(player, stack, DungeonFileTool.Action.SPAWN);
                click(player, level, stack, helper.absolutePos(FLOOR));
                click(player, level, stack, helper.absolutePos(DOOR_LOW.offset(0, -1, 0)));
                click(player, level, stack, helper.absolutePos(FLOOR)); // the first spawn again: removed

                DungeonFile.Room room = DungeonFiles.get(id).file().rooms().get("room1");
                BlockPos a = dbs.getBlockPos();
                helper.assertTrue(room.box().isPresent()
                    && room.box().get().a().equals(helper.absolutePos(new BlockPos(0, 1, 0)).subtract(a)), "box: " + room.box());
                helper.assertTrue(room.doors().equals(List.of(helper.absolutePos(DOOR_LOW).subtract(a))),
                    "one doorway, saved as its lowest block: " + room.doors());
                helper.assertTrue(room.respawns().equals(List.of(helper.absolutePos(FLOOR.above()).subtract(a))),
                    "respawn on top of the clicked block: " + room.respawns());
                helper.assertTrue(room.spawns().size() == 1
                    && room.spawns().getFirst().at().equals(helper.absolutePos(DOOR_LOW.offset(0, -1, 0)).subtract(a)),
                    "the second spawn stays, the first was clicked away: " + room.spawns());
                helper.assertTrue(DungeonFiles.get(id).source() == ActivityFiles.Source.CONFIG, "a working copy");
            } catch (java.io.IOException e) {
                throw new RuntimeException(e);
            } finally {
                dbs.setDungeonFileId(null);
                DungeonFiles.setForTest(before);
                level.getServer().getPlayerList().remove(player);
                try {
                    java.nio.file.Files.deleteIfExists(DungeonFiles.configDir().resolve(id.getNamespace())
                        .resolve(id.getPath() + ".json"));
                } catch (java.io.IOException ignored) {
                    // the test's own file in the test server's config
                }
            }
            helper.succeed();
        });
    }

    /** A test player with operator rights (the tool screen's edits are for builders). */
    static ServerPlayer builder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(
            new com.mojang.authlib.GameProfile(UUID.randomUUID(), "ald_gt_" + UUID.randomUUID().toString().substring(0, 8)),
            false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation()) {
            @Override
            public boolean hasPermissions(int permissionLevel) {
                return true;
            }
        };
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        return player;
    }

    private static DungeonToolDataComponent data(ItemStack stack) {
        return stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
    }

    private static void act(ServerPlayer player, ItemStack stack, DungeonFileTool.Action action) {
        DungeonFileTool.setTarget(player, stack, "", action.ordinal());
    }

    private static void click(ServerPlayer player, ServerLevel level, ItemStack stack, BlockPos pos) {
        DungeonFileTool.click(player, level, pos, stack, data(stack));
    }
}
