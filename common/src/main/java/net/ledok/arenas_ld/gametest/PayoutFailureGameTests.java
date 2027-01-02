package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaOutcome;
import net.ledok.arenas_ld.arena.run.ArenaPhase;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonOutcome;
import net.ledok.arenas_ld.dungeon.run.DungeonPhase;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidOutcome;
import net.ledok.arenas_ld.raid.run.RaidPhase;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.RewardDelivery;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Audit 2027-01-02, H1: a payout that fails right after it paid someone pays nobody twice, still pays the others, and the
 * run reaches its end.
 */
public final class PayoutFailureGameTests {
    private static final String LOOT = "minecraft:chests/simple_dungeon";
    /** Players whose payout fails, with how often it was tried. The tests of a batch run side by side. */
    private static final Map<UUID, AtomicInteger> FAILING = new ConcurrentHashMap<>();
    private static final Class<?>[] DUNGEON = {ServerLevel.class, DungeonControllerBlockEntity.class, DungeonRun.class};
    private static final Class<?>[] RAID = {ServerLevel.class, RaidControllerBlockEntity.class, RaidRun.class};

    private PayoutFailureGameTests() {
    }

    /** Every payout for {@code player} fails from now on, right after the loot went into their inventory. */
    private static AtomicInteger failFor(ServerPlayer player) {
        RewardDelivery.failForTest = p -> {
            AtomicInteger tries = FAILING.get(p.getUUID());
            return tries != null && tries.incrementAndGet() > 0;
        };
        return FAILING.computeIfAbsent(player.getUUID(), id -> new AtomicInteger());
    }

    public static void dungeonWin(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            TierConfig base = TierConfig.NORMAL_DEFAULT;
            TierConfig tier = new TierConfig(base.healthMultiplier(), base.damageMultiplier(), LOOT, base.dungeonTimeSeconds(),
                true, 0L, 0, List.of(), false, -1);
            withTwo(helper, moddedClient, (broken, fine) -> {
                DungeonRun run = new DungeonRun(DifficultyTier.NORMAL, tier, false, helper.absolutePos(new BlockPos(1, 1, 1)),
                    level.dimension(), level.getGameTime(), fine.getScoreboardName());
                join(run, broken, fine);
                AtomicInteger tries = failFor(broken);
                invoke(DungeonRunLifecycle.class, "handleWin", DUNGEON, level, controller, run);
                helper.assertTrue(run.outcome() == DungeonOutcome.WIN && run.phase() == DungeonPhase.CLOSING, "won and closing");
                helper.assertTrue(items(fine) > 0 && items(broken) > 0, "both got their loot");
                invoke(DungeonRunLifecycle.class, "handleWin", DUNGEON, level, controller, run);
                helper.assertTrue(tries.get() == 1, "nobody is paid twice: " + tries.get());
            });
        });
    }

    /** The room's reward fails on every try: paid once, and the run goes on to its win. */
    public static void roomReward(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos dbsRel = new BlockPos(1, 1, 5);
        BlockPos roomRel = new BlockPos(3, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(dbsRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(roomRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(dbsRel);
            RoomControllerBlockEntity room = helper.getBlockEntity(roomRel);
            room.setRoomReward(new RoomRewardConfig(LOOT, List.of(), 0L, 0, List.of()));
            helper.assertTrue(dbs.addRoom(room.getBlockPos()), "room linked");
            dbs.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 1)), level.dimension());
            helper.assertTrue(ActivityRegistry.changeId(controller, ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_payfail_" + UUID.randomUUID().toString().substring(0, 8)).toString()) == null, "test id set");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            DungeonRun run;
            AtomicInteger tries = failFor(player);
            try {
                helper.assertTrue(controller.createLobby(player).isPresent(), "lobby created");
                controller.toggleReady(player);
                net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(player, controller);
                run = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID());
                helper.assertTrue(run != null, "the run starts");
            } catch (RuntimeException e) {
                level.getServer().getPlayerList().remove(player);
                throw e;
            }
            helper.runAfterDelay(40, () -> {
                try {
                    // The empty room clears by itself: one try for its reward, one for the (empty) completion.
                    helper.assertTrue(run.outcome() == DungeonOutcome.WIN, "the run is won: " + run.outcome());
                    helper.assertTrue(tries.get() >= 1 && tries.get() <= 2, "the room paid once: " + tries.get());
                } finally {
                    DungeonRunLifecycle.exitEarly(level.getServer(), player);
                    FAILING.remove(player.getUUID());
                    level.getServer().getPlayerList().remove(player);
                }
                helper.succeed();
            });
        });
    }

    /** A raid win with a failing payout closes; a raid saved as won but never closed closes on its next tick, unpaid. */
    public static void raidWin(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RaidControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            RaidTierConfig base = RaidTierConfig.NORMAL_DEFAULT;
            RaidTierConfig tier = new RaidTierConfig(base.healthMultiplier(), base.damageMultiplier(), LOOT,
                base.raidTimeSeconds(), true, 0L, 0, base.regenerationPerPlayer(), base.hpScalePerPlayer(), List.of(), false, -1);
            withTwo(helper, moddedClient, (broken, fine) -> {
                RaidRun run = raid(helper, tier, fine);
                join(run, broken, fine);
                AtomicInteger tries = failFor(broken);
                invoke(RaidRunLifecycle.class, "handleWin", RAID, level, controller, run);
                helper.assertTrue(run.outcome() == RaidOutcome.WIN && run.phase() != RaidPhase.RUNNING
                    && run.phase() != RaidPhase.STARTING, "won and closing: " + run.phase());
                helper.assertTrue(items(fine) > 0 && items(broken) > 0 && tries.get() == 1, "both paid once");

                int before = items(fine);
                RaidRun stuck = raid(helper, tier, fine);
                join(stuck, broken, fine);
                call(stuck, "setPhase", RaidPhase.class, RaidPhase.RUNNING);
                call(stuck, "setOutcome", RaidOutcome.class, RaidOutcome.WIN);
                RaidRunLifecycle.tick(level, controller, stuck);
                helper.assertTrue(stuck.phase() != RaidPhase.RUNNING, "a decided raid closes: " + stuck.phase());
                helper.assertTrue(items(fine) == before && tries.get() == 1, "without paying again");
            });
        });
    }

    public static void arenaEnd(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(new BlockPos(1, 1, 1));
            withTwo(helper, moddedClient, (broken, fine) -> {
                ArenaRun run = new ArenaRun(UUID.randomUUID(), fine.getScoreboardName(), false,
                    helper.absolutePos(new BlockPos(5, 1, 5)), level.dimension(), 0, level.getGameTime());
                join(run, broken, fine);
                call(run, "setCurrentWave", int.class, 3);
                call(run, "setPhase", ArenaPhase.class, ArenaPhase.RUNNING);
                AtomicInteger first = failFor(broken);
                AtomicInteger second = failFor(fine);
                Class<?>[] types = {ServerLevel.class, ArenaControllerBlockEntity.class, ArenaRun.class, ArenaOutcome.class, String.class};
                for (int i = 0; i < 2; i++) {
                    invoke(ArenaRunLifecycle.class, "handleLoss", types, level, controller, run, ArenaOutcome.WIPED, "test");
                }
                helper.assertTrue(run.phase() == ArenaPhase.CLOSING, "closing: " + run.phase());
                helper.assertTrue(first.get() == 1 && second.get() == 1, "each paid once: " + first + ", " + second);
            });
        });
    }

    private interface Two {
        void run(ServerPlayer broken, ServerPlayer fine);
    }

    private static void withTwo(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, Two test) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer broken = helper.makeMockServerPlayerInLevel();
        ServerPlayer fine = helper.makeMockServerPlayerInLevel();
        try {
            for (ServerPlayer player : List.of(broken, fine)) {
                moddedClient.accept(player);
                player.getInventory().clearContent();
            }
            test.run(broken, fine);
        } finally {
            FAILING.remove(broken.getUUID());
            FAILING.remove(fine.getUUID());
            server.getPlayerList().remove(broken);
            server.getPlayerList().remove(fine);
        }
        helper.succeed();
    }

    private static RaidRun raid(GameTestHelper helper, RaidTierConfig tier, ServerPlayer owner) {
        ServerLevel level = helper.getLevel();
        return new RaidRun(UUID.randomUUID(), owner.getScoreboardName(), DifficultyTier.NORMAL, tier, false,
            helper.absolutePos(new BlockPos(1, 1, 1)), level.dimension(), level.getGameTime());
    }

    private static void join(Object run, ServerPlayer... players) {
        for (ServerPlayer player : players) {
            call(run, "addParticipant", RunParticipant.class, new RunParticipant(player.getUUID(), player.getScoreboardName(),
                RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
        }
    }

    private static int items(ServerPlayer player) {
        return player.getInventory().items.stream().mapToInt(net.minecraft.world.item.ItemStack::getCount).sum();
    }

    private static void invoke(Class<?> owner, String name, Class<?>[] types, Object... args) {
        try {
            var method = owner.getDeclaredMethod(name, types);
            method.setAccessible(true); // package-private: the run lifecycle calls these itself
            method.invoke(null, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name + ": " + e.getCause(), e);
        }
    }

    private static void call(Object target, String name, Class<?> type, Object arg) {
        try {
            var method = target.getClass().getDeclaredMethod(name, type);
            method.setAccessible(true);
            method.invoke(target, arg);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }
}
