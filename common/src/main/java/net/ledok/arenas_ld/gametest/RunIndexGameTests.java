package net.ledok.arenas_ld.gametest;

import com.mojang.authlib.GameProfile;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.RunIndex;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.GameType;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@link RunIndex}, the one "which run is this player in?" lookup: a started arena run is found, a stale hint
 * never finds a run, a hint without a controller falls back to the registered controllers, a missed write is
 * repaired by the consistency pass, and the run's end leaves nothing behind.
 */
public final class RunIndexGameTests {
    private RunIndexGameTests() {
    }

    public static void arenaLookups(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_runindex_" + UUID.randomUUID().toString().substring(0, 8));
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
            helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
            InstanceKey key = new InstanceKey(level.dimension(), spawnerPos);

            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(new BlockPos(3, 1, 6)));
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            UUID ghost = UUID.randomUUID();
            try {
                helper.assertTrue(RunIndex.active(server, uuid) == null, "not in a run before it starts");
                helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");
                helper.assertTrue(controller.getActiveRuns().containsKey(key), "the run is on the instance");
                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                    && ref.controller() == controller && ref.run() == controller.getActiveRuns().get(key),
                    "a started arena run is found");
                helper.assertTrue(RunIndex.raid(server, uuid, true) == null, "not taken for a raid");

                // A hint at an instance with no run never finds one (and can't make anyone unkillable).
                RunIndex.index(RunIndex.Mode.ARENA, controller, new InstanceKey(level.dimension(),
                    helper.absolutePos(new BlockPos(7, 1, 7))), ghost);
                helper.assertTrue(RunIndex.active(server, ghost) == null, "a stale hint finds nothing");
                helper.assertTrue(RunIndex.arena(server, ghost, true) == null, "not even as a removed player");

                // No controller hint (as after a copied controller handed its runs back): the registered
                // controllers are searched.
                RunIndex.index(RunIndex.Mode.ARENA, null, key, uuid);
                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                    && ref.controller() == controller, "found without a controller hint");

                // A missed write: the consistency pass puts the player back and counts the repair.
                RunIndex.forgetRun(RunIndex.Mode.ARENA, key, List.of(uuid));
                helper.assertTrue(RunIndex.active(server, uuid) == null, "the forgotten entry is gone");
                helper.assertTrue(RunIndex.reconcile(server) >= 1, "the consistency pass repairs it");
                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef, "found again after the repair");

                ArenasApi.forceEnd(server, id, null);
                ArenasApi.forceEnd(server, id, null); // a closing run is closed at once
                helper.assertTrue(controller.getActiveRuns().isEmpty(), "the run is over");
                helper.assertTrue(RunIndex.active(server, uuid) == null, "the run's end leaves no lookup");
                helper.assertTrue(RunIndex.arena(server, uuid, true) == null, "not even as a removed player");
            } finally {
                ArenasApi.forceEnd(server, id, null);
                ArenasApi.forceEnd(server, id, null);
                RunIndex.forgetRun(RunIndex.Mode.ARENA, new InstanceKey(level.dimension(),
                    helper.absolutePos(new BlockPos(7, 1, 7))), List.of(ghost));
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /**
     * A pasted copy of a controller with a live run carries that run (same instance key) until its first tick
     * clears it. Until then the copy must never take the run's routing: not by loading (no index write), not by a
     * hint that names it, not in the consistency pass. After that tick the original still owns the run.
     */
    public static void pastedCopyNeverRoutes(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos copyRel = new BlockPos(1, 1, 7);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_runcopy_" + UUID.randomUUID().toString().substring(0, 8));
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
            helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
            InstanceKey key = new InstanceKey(level.dimension(), spawnerPos);

            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(new BlockPos(3, 1, 6)));
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            boolean[] handedOff = {false};
            try {
                helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");

                // The paste: a fresh controller block, then the original's saved data loaded into it, all
                // before the copy's first tick (as WorldEdit or Axiom do it).
                helper.setBlock(copyRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
                ArenaControllerBlockEntity copy = helper.getBlockEntity(copyRel);
                copy.loadWithComponents(controller.saveWithFullMetadata(level.registryAccess()), level.registryAccess());
                helper.assertTrue(copy.getActiveRuns().containsKey(key), "the copy carries the copied run");
                helper.assertTrue(ActivityRegistry.isUnclaimedCopy(copy), "the copy is known as one");
                helper.assertFalse(ActivityRegistry.isUnclaimedCopy(controller), "the original is not");

                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                    && ref.controller() == controller, "loading the copy did not take the routing");
                RunIndex.index(RunIndex.Mode.ARENA, copy, key, uuid);
                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                    && ref.controller() == controller, "a hint at the copy still finds the original");
                helper.assertTrue(RunIndex.reconcile(server) == 0, "the hint fix is no missed write");
                helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                    && ref.controller() == controller, "the original after the consistency pass");

                helper.runAfterDelay(3, () -> {
                    try {
                        helper.assertTrue(copy.getActiveRuns().isEmpty(), "the copy's first tick cleared its runs");
                        helper.assertFalse(id.equals(copy.activityId()), "the copy got its own id");
                        helper.assertTrue(RunIndex.active(server, uuid) instanceof RunIndex.ArenaRef ref
                            && ref.controller() == controller, "the original owns the run after the copy ticked");
                    } finally {
                        helper.setBlock(copyRel, net.minecraft.world.level.block.Blocks.AIR);
                        ArenasApi.forceEnd(server, id, null);
                        ArenasApi.forceEnd(server, id, null);
                        server.getPlayerList().remove(player);
                    }
                    helper.succeed();
                });
                handedOff[0] = true;
            } finally {
                if (!handedOff[0]) {
                    helper.setBlock(copyRel, net.minecraft.world.level.block.Blocks.AIR);
                    ArenasApi.forceEnd(server, id, null);
                    ArenasApi.forceEnd(server, id, null);
                    server.getPlayerList().remove(player);
                }
            }
        });
    }

    private static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos at) {
        ServerLevel level = helper.getLevel();
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(
            new GameProfile(UUID.randomUUID(), "ald_gt_" + UUID.randomUUID().toString().substring(0, 8)), false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 20 * 600, 4, false, false));
        return player;
    }
}
