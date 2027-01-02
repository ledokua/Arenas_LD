package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.HomeChunks;
import net.ledok.arenas_ld.util.RunPreparation;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Nobody teleports into a chunk that is still loading: the way home ({@link HomeChunks}) and the start ({@link RunPreparation}). */
public final class HomeChunksGameTests {
    /** Far enough that no other test keeps the spot loaded. */
    private static final int FAR = 1500;

    private HomeChunksGameTests() {
    }

    /** A raid longer than one ticket lasts, so the run must renew it. */
    public static void raid(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = playerFarAway(helper, moddedClient, FAR);
            RaidRun run;
            try {
                run = LowAuditBGameTests.startRaid(helper, controller, spawnerRel, player, "gt_home_raid_");
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            staysLoaded(helper, player, FAR, 350, () -> controller.getActiveRuns().containsValue(run), () -> {
                RaidRunLifecycle.forceEnd(server, controller, run); // the fight
                RaidRunLifecycle.forceEnd(server, controller, run); // the exit timer
            });
        });
    }

    public static void arena(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = playerFarAway(helper, moddedClient, 2 * FAR);
            ArenaRun run;
            try {
                run = LowAuditBGameTests.startArena(helper, controller, spawnerRel, player, "gt_home_arena_");
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            staysLoaded(helper, player, 2 * FAR, 50, () -> controller.getActiveRuns().containsValue(run),
                () -> ArenaRunLifecycle.exitEarly(server, player));
        });
    }

    public static void dungeon(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos dbsRel = new BlockPos(1, 1, 5);
        BlockPos roomRel = new BlockPos(3, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(dbsRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(roomRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(dbsRel);
            RoomControllerBlockEntity room = helper.getBlockEntity(roomRel);
            helper.assertTrue(dbs.addRoom(room.getBlockPos()), "room linked");
            dbs.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 1)), level.dimension());
            helper.assertTrue(ActivityRegistry.changeId(controller, ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_home_dungeon_" + UUID.randomUUID().toString().substring(0, 8)).toString()) == null, "test id set");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer player = playerFarAway(helper, moddedClient, 3 * FAR);
            try {
                helper.assertTrue(controller.createLobby(player).isPresent(), "lobby created");
                controller.toggleReady(player);
                net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(player, controller);
                helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID()) != null, "the run starts");
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            staysLoaded(helper, player, 3 * FAR, 50, () -> ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID()) != null,
                () -> DungeonRunLifecycle.exitEarly(server, player));
        });
    }

    /** Nobody gives the tickets back: they run out, and the chunk unloads. */
    public static void ticketsRunOut(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        BlockPos home = far(helper, 4 * FAR);
        ChunkPos chunk = new ChunkPos(home);
        try {
            HomeChunks.keep(level.getServer(), Map.of(player.getUUID(), new PlayerReturnPoint(level.dimension(),
                home.getBottomCenter(), 0, 0, GameType.SURVIVAL, true)));
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        helper.runAfterDelay(200, () -> helper.assertTrue(HomeChunks.loaded(level, chunk), "loaded in the background, and kept"));
        helper.runAfterDelay(200, () -> helper.assertTrue(HomeChunks.isKept(player.getUUID()), "and the debug log knows"));
        helper.runAfterDelay(380, () -> {
            helper.assertFalse(HomeChunks.loaded(level, chunk), "given up after the ticket ran out");
            helper.assertFalse(HomeChunks.isKept(player.getUUID()), "and forgotten");
            helper.succeed();
        });
    }

    /** A start waits for its entrance, but not for ever, and not at all when it is there. */
    public static void startWaitsForTheEntrance(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        long begun = server.getTickCount();
        long[] started = new long[2];
        begin(server, started, 0, RunPreparation.arrivalAt(level.dimension(), helper.absolutePos(new BlockPos(3, 1, 3))));
        // Nothing asks for these chunks here, so they never load.
        begin(server, started, 1, RunPreparation.arrivalAt(level.dimension(), far(helper, 5 * FAR)));
        helper.runAfterDelay(60, () -> {
            helper.assertTrue(started[0] - begun >= 20 && started[0] - begun <= 22, "loaded: starts after its countdown, " + (started[0] - begun));
            helper.assertTrue(started[1] == 0, "not loaded: still waits");
        });
        helper.runAfterDelay(130, () -> {
            helper.assertTrue(started[1] - begun >= 120 && started[1] - begun <= 122, "starts anyway after the limit, " + (started[1] - begun));
            helper.succeed();
        });
    }

    private static void begin(MinecraftServer server, long[] started, int slot, Set<RunPreparation.HeldChunk> arrival) {
        RunPreparation.secondsOverride = 1;
        try {
            RunPreparation.begin(server, UUID.randomUUID(), Set.of(), new RunPreparation.Hooks() {
                @Override
                public Collection<UUID> members() {
                    return List.of();
                }

                @Override
                public @Nullable Component problem(MinecraftServer s) {
                    return null;
                }

                @Override
                public Set<RunPreparation.HeldChunk> arrival() {
                    return arrival;
                }

                @Override
                public void launch(MinecraftServer s) {
                    started[slot] = s.getTickCount();
                }

                @Override
                public void cancelled(MinecraftServer s, Component reason) {
                }
            });
        } finally {
            RunPreparation.secondsOverride = 0;
        }
    }

    private static BlockPos far(GameTestHelper helper, int distance) {
        return helper.absolutePos(new BlockPos(1, 1, 1)).offset(distance, 0, 0);
    }

    private static ServerPlayer playerFarAway(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, int distance) {
        BlockPos home = far(helper, distance);
        helper.getLevel().getChunk(home);
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        moddedClient.accept(player);
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(helper.getLevel(), home.getX() + 0.5, home.getY(), home.getZ() + 0.5, 0, 0);
        return player;
    }

    /** {@code ticks} into the run nobody is near the player's home any more; the way back must still land on a loaded chunk. */
    private static void staysLoaded(GameTestHelper helper, ServerPlayer player, int distance, int ticks, BooleanSupplier inRun,
                                    Runnable leave) {
        ServerLevel level = helper.getLevel();
        BlockPos home = far(helper, distance);
        helper.runAfterDelay(ticks, () -> {
            try {
                helper.assertTrue(inRun.getAsBoolean() && !player.blockPosition().closerThan(home, FAR / 2.0), "still in the run");
                helper.assertTrue(HomeChunks.loaded(level, new ChunkPos(home)), "the way home is loaded");
                helper.assertFalse(HomeChunks.loaded(level, new ChunkPos(new ChunkPos(home).x + 5, new ChunkPos(home).z)),
                    "and only the spot itself");
                leave.run();
                helper.assertTrue(player.blockPosition().closerThan(home, 2), "back home: " + player.blockPosition());
            } finally {
                leave.run();
                level.getServer().getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }
}
