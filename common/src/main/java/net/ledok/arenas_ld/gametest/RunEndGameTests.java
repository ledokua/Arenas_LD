package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaOutcome;
import net.ledok.arenas_ld.arena.run.ArenaPhase;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DownedPlayer;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidOutcome;
import net.ledok.arenas_ld.raid.run.RaidPhase;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.ledok.arenas_ld.util.ReturnPoints;
import net.ledok.arenas_ld.util.RunPreparation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Audit 2027-01-02: the way home (M4, M5, L12), who may start (M6), and the ends of arenas and raids (M7, L13-L17). */
public final class RunEndGameTests {
    /** Players whose way home fails. The tests of a batch run side by side. */
    private static final Set<UUID> STUCK = ConcurrentHashMap.newKeySet();
    private static final Class<?>[] RAID = {ServerLevel.class, RaidControllerBlockEntity.class, RaidRun.class};

    private RunEndGameTests() {
    }

    /** M4: who was sent home is home on disk too, and a kept way home is on disk (and off it again) at once. */
    public static void homeIsSaved(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        withPlayer(helper, player -> {
            PlayerReturnPoint home = home(helper);
            ReturnPoints.apply(server, player, home);
            ListTag pos = read(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getStringUUID() + ".dat"))
                .getList("Pos", Tag.TAG_DOUBLE);
            helper.assertTrue(new Vec3(pos.getDouble(0), pos.getDouble(1), pos.getDouble(2)).closerThan(home.pos(), 0.1),
                "saved at home: " + pos);

            Path pending = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("arenas_ld_pending_restores.dat");
            ReturnPoints.sendHome(server, AWAY, home); // nobody online has this id
            helper.assertTrue(read(pending).toString().contains(intArray(AWAY)), "the way home of an absent player is on disk");
            PendingRestoreStore.get(server).take(AWAY);

            PendingRestoreStore.keep(server, player.getUUID(), home);
            helper.assertTrue(ReturnPoints.applyPending(server, player), "used at login");
            helper.assertFalse(read(pending).toString().contains(intArray(player.getUUID())), "and off the disk again");
        });
    }

    private static final UUID AWAY = UUID.fromString("5f0e6a52-3f5e-4a0e-9d55-0d6a2b7c9e11");

    /** M5: a way home that fails keeps nobody else in the raid, and is used at the next login. */
    public static void oneStuckPlayer(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            withPlayer(helper, stuck -> {
                ServerPlayer other = helper.makeMockServerPlayerInLevel();
                try {
                    RaidRun run = raid(helper, false);
                    for (ServerPlayer player : List.of(stuck, other)) {
                        moddedClient.accept(player);
                        join(run, player.getUUID(), player.getScoreboardName());
                        call(run, "setReturnPoint", new Class<?>[]{UUID.class, PlayerReturnPoint.class}, player.getUUID(), home(helper));
                    }
                    call(run, "setPhase", new Class<?>[]{RaidPhase.class}, RaidPhase.CLOSING);
                    STUCK.add(stuck.getUUID());
                    ReturnPoints.failForTest = p -> STUCK.contains(p.getUUID());
                    invoke(RaidRunLifecycle.class, "finalizeRun", RAID, level, controller, run);
                    helper.assertTrue(run.phase() == RaidPhase.DONE, "the raid is over: " + run.phase());
                    helper.assertTrue(other.position().closerThan(home(helper).pos(), 1), "the other player is home");
                    STUCK.remove(stuck.getUUID());
                    helper.assertTrue(ReturnPoints.applyPending(server, stuck)
                        && stuck.position().closerThan(home(helper).pos(), 1), "the stuck one gets home at the next login");
                    helper.assertFalse(ReturnPoints.applyPending(server, stuck), "once");
                } finally {
                    STUCK.remove(stuck.getUUID());
                    server.getPlayerList().remove(other);
                }
            });
        });
    }

    /** L12: the dimension they came from is gone. */
    public static void homeDimensionGone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        withPlayer(helper, player -> {
            ReturnPoints.apply(level.getServer(), player, new PlayerReturnPoint(ResourceKey.create(Registries.DIMENSION,
                ResourceLocation.fromNamespaceAndPath("arenas_ld", "gone")), new Vec3(1, 2, 3), 0, 0, GameType.SURVIVAL, true));
            Vec3 spawn = level.getServer().overworld().getSharedSpawnPos().getBottomCenter();
            helper.assertTrue(player.serverLevel() == level.getServer().overworld() && player.position().closerThan(spawn, 0.1),
                "at the world spawn: " + player.position());
        });
    }

    /** M6: no start while a member is on the death screen, and a countdown stops for it. */
    public static void deadMember(GameTestHelper helper) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos raidRel = new BlockPos(3, 1, 1);
        BlockPos arenaRel = new BlockPos(5, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(new BlockPos(1, 1, 5), BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(new BlockPos(1, 1, 6), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(new BlockPos(3, 1, 5), BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.setBlock(new BlockPos(5, 1, 5), BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(new BlockPos(1, 1, 5));
            RoomControllerBlockEntity room = helper.getBlockEntity(new BlockPos(1, 1, 6));
            dbs.addRoom(room.getBlockPos());
            for (var activity : List.of(dungeon, raid, arena)) {
                helper.assertTrue(ActivityRegistry.changeId(activity, "arenas_ld:gt_dead_"
                    + UUID.randomUUID().toString().substring(0, 8)) == null, "test id set");
            }
            dungeon.addInstance(dbs.getBlockPos(), level.dimension());
            raid.addInstance(helper.absolutePos(new BlockPos(3, 1, 5)), level.dimension());
            arena.addInstance(helper.absolutePos(new BlockPos(5, 1, 5)), level.dimension());
            withPlayer(helper, player -> {
                dungeon.createLobby(player).orElseThrow();
                dungeon.toggleReady(player);
                Lobby lobby = dungeon.getLobbies().stream().filter(l -> l.isMember(player.getUUID())).findFirst().orElseThrow();
                Set<UUID> party = Set.of(player.getUUID());
                helper.assertTrue(RunPreparation.partyProblem(server, lobby, party, true) == null, "alive: nothing in the way");
                player.setHealth(0);
                helper.assertTrue(RunPreparation.partyProblem(server, lobby, party, true) != null, "dead: the countdown stops");
                helper.assertTrue(dungeon.startRun(player).isEmpty() && dungeon.getActiveRuns().isEmpty(), "no dungeon start");
                player.setHealth(20);
                dungeon.leaveLobby(player);

                helper.assertTrue(raid.createLobby(player) && raid.toggleReady(player), "raid lobby");
                player.setHealth(0);
                helper.assertFalse(raid.startRaid(player) || !raid.getActiveRuns().isEmpty(), "no raid start");
                player.setHealth(20);
                raid.leaveLobby(player);

                helper.assertTrue(arena.createLobby(player), "arena lobby");
                player.setHealth(0);
                helper.assertFalse(arena.startRun(player) || !arena.getActiveRuns().isEmpty(), "no arena start");
                player.setHealth(20);
                arena.leaveLobby(player);
            });
        });
    }

    /** M7, L15: the wave counts for who leaves during the exit timer, and an arena everyone left closes at once. */
    public static void arenaRecords(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            withPlayer(helper, player -> {
                moddedClient.accept(player);
                ArenaRun run = LowAuditBGameTests.startArena(helper, controller, spawnerRel, player, "gt_records_");
                call(run, "setCurrentWave", new Class<?>[]{int.class}, 7);
                invoke(ArenaRunLifecycle.class, "handleLoss", new Class<?>[]{ServerLevel.class, ArenaControllerBlockEntity.class,
                    ArenaRun.class, ArenaOutcome.class, String.class}, level, controller, run, ArenaOutcome.WIPED, "test");
                helper.assertTrue(run.phase() == ArenaPhase.CLOSING, "on the exit timer: " + run.phase());
                ArenaRunLifecycle.exitEarly(level.getServer(), player); // [Exit Now]
                helper.assertTrue(controller.getLeaderboard().stream().anyMatch(e -> e.playerName().equals(player.getScoreboardName())
                    && e.timeSeconds() == 7), "wave 7 is on the board: " + controller.getLeaderboard());

                ArenaRun left = new ArenaRun(UUID.randomUUID(), player.getScoreboardName(), false, helper.absolutePos(spawnerRel),
                    level.dimension(), 0, level.getGameTime());
                join(left, player.getUUID(), player.getScoreboardName());
                call(left, "updateParticipant", new Class<?>[]{RunParticipant.class}, left.participants().get(player.getUUID())
                    .withStatus(RunParticipant.ParticipantStatus.REMOVED, level.getGameTime()));
                call(left, "setPhase", new Class<?>[]{ArenaPhase.class}, ArenaPhase.RUNNING);
                ArenaRunLifecycle.tick(level, controller, left);
                helper.assertTrue(left.phase() == ArenaPhase.DONE, "nobody left: closed at once, not " + left.phase());
            });
        });
    }

    /** L16: between the waves only who is there stands up. */
    public static void arenaRevive(GameTestHelper helper) {
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            withPlayer(helper, player -> {
                ArenaRun run = new ArenaRun(UUID.randomUUID(), player.getScoreboardName(), false, helper.absolutePos(spawnerRel),
                    level.dimension(), 0, level.getGameTime());
                UUID away = UUID.randomUUID();
                join(run, player.getUUID(), player.getScoreboardName());
                join(run, away, "away");
                for (UUID uuid : List.of(player.getUUID(), away)) {
                    call(run, "setDowned", new Class<?>[]{DownedPlayer.class}, DownedPlayer.out(uuid));
                }
                net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
                invoke(ArenaRunLifecycle.class, "reviveDowned", new Class<?>[]{ServerLevel.class, ArenaRun.class, spawner.getClass()},
                    level, run, spawner);
                helper.assertTrue(run.downedPlayers().keySet().equals(Set.of(away)), "only the absent one is still down: "
                    + run.downedPlayers().keySet());
            });
        });
    }

    /** L14, L17: a raid waiting for START with everyone out is lost; who is only just back isn't respawned before that. */
    public static void raidDowned(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RaidControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            withPlayer(helper, player -> {
                moddedClient.accept(player);
                RaidRun run = LowAuditBGameTests.startRaid(helper, controller, spawnerRel, player, "gt_downed_");
                try {
                    Class<?>[] uuid = {UUID.class};
                    call(run, "setDowned", new Class<?>[]{DownedPlayer.class}, new DownedPlayer(player.getUUID(), 1));
                    call(run, "markDisconnected", new Class<?>[]{UUID.class, long.class}, player.getUUID(), level.getGameTime());
                    // A respawn mark is due now, whether the party respawns together or one by one.
                    due(run, level);
                    invoke(RaidRunLifecycle.class, "tickDownedPlayers", RAID, level, controller, run);
                    helper.assertTrue(run.downedPlayers().containsKey(player.getUUID()), "not before they are back in the raid");
                    call(run, "clearDisconnected", uuid, player.getUUID());
                    due(run, level);
                    invoke(RaidRunLifecycle.class, "tickDownedPlayers", RAID, level, controller, run);
                    helper.assertFalse(run.downedPlayers().containsKey(player.getUUID()), "then they stand up");
                } finally {
                    RaidRunLifecycle.forceEnd(level.getServer(), controller, run);
                    RaidRunLifecycle.forceEnd(level.getServer(), controller, run);
                }

                RaidRun waiting = new RaidRun(UUID.randomUUID(), player.getScoreboardName(), DifficultyTier.NORMAL,
                    RaidTierConfig.NORMAL_DEFAULT, true, helper.absolutePos(spawnerRel), level.dimension(), level.getGameTime());
                UUID out = UUID.randomUUID(); // a spectator in the raid; the mock player never counts as one
                join(waiting, out, "out");
                call(waiting, "setPhase", new Class<?>[]{RaidPhase.class}, RaidPhase.RUNNING);
                waiting.setStartButton(RaidRun.START_WAITING);
                call(waiting, "setDowned", new Class<?>[]{DownedPlayer.class}, DownedPlayer.out(out));
                RaidRunLifecycle.tick(level, controller, waiting);
                helper.assertTrue(waiting.outcome() != RaidOutcome.IN_PROGRESS, "nobody can press START any more: lost");
            });
        });
    }

    private static void due(RaidRun run, ServerLevel level) {
        int wave = Math.max(1, net.ledok.arenas_ld.util.RespawnDelays.raidWave(200));
        call(run, "setRespawnWaveCheckedAt", new Class<?>[]{long.class}, level.getGameTime() - run.startTick() - 10L * wave);
    }

    private static PlayerReturnPoint home(GameTestHelper helper) {
        return new PlayerReturnPoint(helper.getLevel().dimension(), helper.absolutePos(new BlockPos(2, 1, 6)).getBottomCenter(),
            0, 0, GameType.SURVIVAL, true);
    }

    private static RaidRun raid(GameTestHelper helper, boolean hardcore) {
        ServerLevel level = helper.getLevel();
        return new RaidRun(UUID.randomUUID(), "owner", DifficultyTier.NORMAL, RaidTierConfig.NORMAL_DEFAULT, hardcore,
            helper.absolutePos(new BlockPos(1, 1, 1)), level.dimension(), level.getGameTime());
    }

    private static void join(Object run, UUID uuid, String name) {
        call(run, "addParticipant", new Class<?>[]{RunParticipant.class}, new RunParticipant(uuid, name,
            RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
    }

    private static void withPlayer(GameTestHelper helper, Consumer<ServerPlayer> test) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        try {
            test.accept(player);
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    private static CompoundTag read(Path file) {
        try {
            return Files.exists(file) ? NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()) : new CompoundTag();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String intArray(UUID uuid) {
        return net.minecraft.nbt.NbtUtils.createUUID(uuid).toString();
    }

    private static void invoke(Class<?> owner, String name, Class<?>[] types, Object... args) {
        reflect(owner, null, name, types, args);
    }

    private static void call(Object target, String name, Class<?>[] types, Object... args) {
        reflect(target.getClass(), target, name, types, args);
    }

    private static void reflect(Class<?> owner, Object target, String name, Class<?>[] types, Object... args) {
        try {
            var method = owner.getDeclaredMethod(name, types);
            method.setAccessible(true); // package-private: the run lifecycle calls these itself
            method.invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name + ": " + e.getCause(), e);
        }
    }
}
