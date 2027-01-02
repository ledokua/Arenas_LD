package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaOutcome;
import net.ledok.arenas_ld.arena.run.ArenaPhase;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.DownedPlayer;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.GameType;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 4.63.8, decided by the direction chat on 2027-01-02: leaving an arena never costs the place and never heals or revives,
 * and a hardcore player is paid when they fall.
 */
public final class ArenaReturnGameTests {
    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos SPAWNER = new BlockPos(5, 1, 5);

    private ArenaReturnGameTests() {
    }

    private record Arena(GameTestHelper helper, ArenaControllerBlockEntity controller, ArenaRun run, ServerPlayer player,
                         ServerPlayer friend) {
        ServerLevel level() {
            return helper.getLevel();
        }

        /** The player leaves with 5 health. */
        void leave() {
            player.setHealth(5.0F);
            ArenaRunLifecycle.handlePlayerDisconnect(level(), controller, run, player);
        }

        void back() {
            ArenaRunLifecycle.handlePlayerReconnect(level(), controller, run, player);
        }

        void tick() {
            ArenaRunLifecycle.tick(level(), controller, run);
        }

        void inWith(float health, String when) {
            helper.assertTrue(run.participants().get(player.getUUID()).status() == ParticipantStatus.ACTIVE
                && !run.downedPlayers().containsKey(player.getUUID())
                && player.gameMode.getGameModeForPlayer() != GameType.SPECTATOR && player.getHealth() == health,
                when + ": in at once with " + health + " health, not " + state());
        }

        void waits(String when) {
            helper.assertTrue(run.participants().get(player.getUUID()).status() == ParticipantStatus.DOWNED
                && run.downedPlayers().containsKey(player.getUUID())
                && player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR, when + ": waits for the next wave, not " + state());
        }

        String state() {
            return run.participants().get(player.getUUID()).status() + " " + player.getHealth() + " "
                + player.gameMode.getGameModeForPlayer() + ", run " + run.phase() + " " + run.outcome();
        }

        void down(ServerPlayer who) {
            call(run, "setDowned", DownedPlayer.class, new DownedPlayer(who.getUUID(), 100));
            status(who, ParticipantStatus.DOWNED);
        }

        void stand(ServerPlayer who) {
            call(run, "clearDowned", UUID.class, who.getUUID());
            status(who, ParticipantStatus.ACTIVE);
        }

        private void status(ServerPlayer who, ParticipantStatus status) {
            call(run, "updateParticipant", RunParticipant.class,
                run.participants().get(who.getUUID()).withStatus(status, level().getGameTime()));
        }

        /** Wave 2 is cleared, as completeWave does it. */
        void clearWave() {
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            ArenaReturnGameTests.invoke("markWaveCleared", run);
            invokeRevive(level(), run, spawner);
        }
    }

    /** Between two waves, and in the middle of one with a friend still fighting. */
    public static void betweenWaves(GameTestHelper helper) {
        withArena(helper, false, arena -> {
            arena.leave();
            arena.back();
            arena.waits("in the middle of a wave");
            arena.stand(arena.player());
            arena.player().setGameMode(GameType.ADVENTURE);

            arena.leave();
            arena.clearWave();
            arena.back();
            arena.inWith(5.0F, "left standing, back between two waves");
        });
    }

    /** Who was down when they left is still down, until a wave is cleared. */
    public static void leftWhileDown(GameTestHelper helper) {
        withArena(helper, false, arena -> {
            arena.down(arena.player());
            arena.leave();
            arena.back();
            arena.waits("down when they left");

            arena.leave();
            arena.clearWave();
            helper.assertTrue(arena.run().downedPlayers().containsKey(arena.player().getUUID()), "not counted while away");
            arena.back();
            arena.inWith(arena.player().getMaxHealth(), "a wave was cleared since they fell");
        });
    }

    /** The whole party was away: the second one back is in at once too. */
    public static void wholePartyAway(GameTestHelper helper) {
        withArena(helper, false, arena -> {
            arena.leave();
            ArenaRunLifecycle.handlePlayerDisconnect(arena.level(), arena.controller(), arena.run(), arena.friend());
            arena.tick();
            helper.assertTrue(arena.run().outcome() == ArenaOutcome.IN_PROGRESS, "the run holds still: " + arena.state());
            ArenaRunLifecycle.handlePlayerReconnect(arena.level(), arena.controller(), arena.run(), arena.friend());
            helper.assertTrue(arena.run().participants().get(arena.friend().getUUID()).status() == ParticipantStatus.ACTIVE,
                "the first one is in");
            arena.back();
            arena.inWith(5.0F, "the second one back after everyone was away");
        });
    }

    /** The last one standing drops while a friend is down: the run waits and its clock runs on. Both down: lost. */
    public static void lastOneStanding(GameTestHelper helper) {
        withArena(helper, false, arena -> {
            arena.down(arena.friend());
            call(arena.run(), "setWaveTicksRemaining", int.class, 200);
            arena.leave();
            arena.tick();
            helper.assertTrue(arena.run().outcome() == ArenaOutcome.IN_PROGRESS && arena.run().waveTicksRemaining() == 199,
                "waits for them, the clock runs: " + arena.run().waveTicksRemaining() + ", " + arena.state());
            arena.back();
            arena.inWith(5.0F, "nobody else stands");

            arena.down(arena.player());
            arena.leave();
            arena.tick();
            helper.assertTrue(arena.run().outcome() == ArenaOutcome.WIPED, "down before they left: nobody can stand again: "
                + arena.state());
        });
    }

    /** After a server stop everyone is in at once with full health, also when the run was saved and loaded in between. */
    public static void afterRestart(GameTestHelper helper) {
        withArena(helper, false, arena -> {
            arena.leave();
            var saved = ArenaRun.CODEC.encodeStart(NbtOps.INSTANCE, arena.run()).getOrThrow();
            helper.assertTrue(saved.toString().contains("STANDING"), "how they left is saved: " + saved);
            helper.assertTrue(ArenaRun.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow().disconnectedAt()
                .containsKey(arena.player().getUUID()), "and read again");
            arena.back();
            arena.stand(arena.player());

            // What a crash leaves: not online, no disconnect on record.
            UUID crashed = UUID.randomUUID();
            call(arena.run(), "addParticipant", RunParticipant.class,
                new RunParticipant(crashed, "crashed", ParticipantStatus.DOWNED, 0L, 0));
            call(arena.run(), "setDowned", DownedPlayer.class, new DownedPlayer(crashed, 100)); // also who was down
            arena.tick();
            String after = ArenaRun.CODEC.encodeStart(NbtOps.INSTANCE, arena.run()).getOrThrow().toString();
            helper.assertTrue(after.contains("RESTART"), "the crash is nobody's doing: " + after);
            // The same for the player, whose save has no word on how they left (from before 4.63.8).
            call(arena.run(), "markDisconnected", new Class<?>[]{UUID.class, long.class}, arena.player().getUUID(),
                arena.level().getGameTime());
            arena.player().setHealth(5.0F);
            arena.back();
            arena.inWith(arena.player().getMaxHealth(), "after a restart, in the middle of a wave");
        });
    }

    /** A hardcore player is paid once, when they fall, for the waves cleared by then, and their wave is on the board. */
    public static void hardcorePaid(GameTestHelper helper) {
        withArena(helper, true, arena -> {
            AtomicInteger paid = PayoutFailureGameTests.failFor(arena.player());
            AtomicInteger friendPaid = PayoutFailureGameTests.failFor(arena.friend());
            try {
                for (int i = 0; i < 2; i++) {
                    ArenaRunLifecycle.handlePlayerHardcoreDeath(arena.level(), arena.controller(), arena.run(), arena.player());
                }
                helper.assertTrue(paid.get() == 1 && friendPaid.get() == 0, "paid once, at the fall: " + paid + ", " + friendPaid);
                helper.assertTrue(arena.controller().getLeaderboard().stream().anyMatch(e ->
                    e.playerName().equals(arena.player().getScoreboardName()) && e.timeSeconds() == 2),
                    "wave 2 is on the board: " + arena.controller().getLeaderboard());

                // No wave cleared: nothing.
                ArenaRun fresh = run(helper, true, arena.friend());
                call(fresh, "setCurrentWave", int.class, 1);
                ArenaRunLifecycle.handlePlayerHardcoreDeath(arena.level(), arena.controller(), fresh, arena.friend());
                helper.assertTrue(friendPaid.get() == 0 && arena.controller().getLeaderboard().size() == 1,
                    "no cleared wave, no pay: " + friendPaid + " " + arena.controller().getLeaderboard());
            } finally {
                PayoutFailureGameTests.FAILING.remove(arena.player().getUUID());
                PayoutFailureGameTests.FAILING.remove(arena.friend().getUUID());
            }
        });
    }

    /** An arena in the middle of wave 2 (wave 1 cleared), both players standing, one wave mob alive. */
    private static void withArena(GameTestHelper helper, boolean hardcore, Consumer<Arena> test) {
        helper.setBlock(CONTROLLER, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            ServerPlayer friend = helper.makeMockServerPlayerInLevel();
            var mob = helper.spawnWithNoFreeWill(EntityType.PIG, new BlockPos(6, 2, 6));
            ArenaRun run = run(helper, hardcore, player, friend);
            try {
                call(run, "setCurrentWave", int.class, 1);
                invoke("markWaveCleared", run);
                call(run, "setCurrentWave", int.class, 2);
                call(run, "addAliveMob", UUID.class, mob.getUUID());
                test.accept(new Arena(helper, controller, run, player, friend));
            } finally {
                ArenaRunLifecycle.forceEnd(level, controller, run);
                if (run.phase() == ArenaPhase.CLOSING) ArenaRunLifecycle.forceEnd(level, controller, run);
                mob.discard();
                level.getServer().getPlayerList().remove(player);
                level.getServer().getPlayerList().remove(friend);
            }
            helper.succeed();
        });
    }

    private static ArenaRun run(GameTestHelper helper, boolean hardcore, ServerPlayer... players) {
        ServerLevel level = helper.getLevel();
        ArenaRun run = new ArenaRun(UUID.randomUUID(), players[0].getScoreboardName(), hardcore, helper.absolutePos(SPAWNER),
            level.dimension(), 0, level.getGameTime());
        for (ServerPlayer player : players) {
            call(run, "addParticipant", RunParticipant.class, new RunParticipant(player.getUUID(), player.getScoreboardName(),
                ParticipantStatus.ACTIVE, 0L, 0));
        }
        call(run, "setPhase", ArenaPhase.class, ArenaPhase.RUNNING);
        return run;
    }

    private static void invokeRevive(ServerLevel level, ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        reflect(ArenaRunLifecycle.class, null, "reviveDowned", new Class<?>[]{ServerLevel.class, ArenaRun.class, spawner.getClass()},
            level, run, spawner);
    }

    private static void invoke(String name, ArenaRun run) {
        reflect(ArenaRun.class, run, name, new Class<?>[0]);
    }

    private static void call(ArenaRun run, String name, Class<?> type, Object arg) {
        reflect(ArenaRun.class, run, name, new Class<?>[]{type}, arg);
    }

    private static void call(ArenaRun run, String name, Class<?>[] types, Object... args) {
        reflect(ArenaRun.class, run, name, types, args);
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
