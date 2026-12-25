package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaPhase;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidOutcome;
import net.ledok.arenas_ld.raid.run.RaidPhase;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.InstanceStatus;
import net.ledok.arenas_ld.util.LivingEntityHooks;
import net.ledok.arenas_ld.util.RunSplits;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Audit Lows, raid and arena part: L9 (a raid whose spawner is broken ends), L10 (a dying split slime discarded with
 * its run leaves no parts), L11 (no downs after the fight) and L14 (an instance stuck RUNNING with no run is freed).
 * L12 and L15 are covered by unit tests ({@code RespawnDelaysTest}, {@code ArenaRunTest}).
 */
public final class LowAuditBGameTests {
    private LowAuditBGameTests() {
    }

    // ── L9: the raid spawner broken mid-run ─────────────────────────────────

    /** A downed raider whose spawner is broken isn't left a free spectator: the raid is lost and sends them home. */
    public static void raidSpawnerBrokenEndsRun(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            RaidRun run;
            try {
                run = startRaid(helper, controller, spawnerRel, player, "gt_l9_raid_");
                helper.assertTrue(LivingEntityHooks.handlePlayerLethal(player, null), "the lethal hit is taken by the raid");
                helper.assertTrue(spectator(player) && run.downedPlayers().containsKey(player.getUUID()),
                    "the raider is downed");
                helper.setBlock(spawnerRel, Blocks.AIR);
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            RaidRun started = run;
            // On the outcome, not the phase: the run is still STARTING (not RUNNING yet) until the controller's next tick.
            whenTrue(helper, 20, () -> started.outcome() != RaidOutcome.IN_PROGRESS,
                () -> "the raid without its spawner ends: " + started.phase() + ", " + started.outcome(), () -> {
                    try {
                        helper.assertTrue(started.outcome() == RaidOutcome.LOSS_FORCED
                            && started.phase() == RaidPhase.CLOSING,
                            "lost (not staff-ended), on the close timer: " + started.outcome() + ", " + started.phase());
                        // The close timer (30 s) is cut short; the end sends everyone home.
                        RaidRunLifecycle.forceEnd(server, controller, started);
                        helper.assertFalse(controller.getActiveRuns().containsValue(started), "the run is released");
                        helper.assertFalse(spectator(player), "sent home, not left a spectator");
                    } finally {
                        server.getPlayerList().remove(player);
                    }
                    helper.succeed();
                });
        });
    }

    // ── L11: no downs after the fight ───────────────────────────────────────

    /** On a raid's close timer a lethal hit, and a reconnect, put the player back on their feet, not downed. */
    public static void raidNoDownAfterFight(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            RaidRun run = null;
            try {
                run = startRaid(helper, controller, spawnerRel, player, "gt_l11_raid_");
                helper.assertTrue(RaidRunLifecycle.forceEnd(server, controller, run), "staff ends the fight");
                helper.assertTrue(run.phase() == RaidPhase.CLOSING, "on the close timer: " + run.phase());

                helper.assertTrue(LivingEntityHooks.handlePlayerLethal(player, null), "the lethal hit is still taken");
                helper.assertFalse(spectator(player), "not downed after the fight");
                helper.assertFalse(run.downedPlayers().containsKey(uuid), "no downed entry");
                helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE,
                    "still in the run: " + run.participants().get(uuid));
                helper.assertTrue(player.getHealth() > 0, "alive: " + player.getHealth());

                RaidRunLifecycle.handlePlayerDisconnect(level, controller, run, player);
                helper.assertTrue(run.downedPlayers().containsKey(uuid), "a disconnect is recorded as before");
                RaidRunLifecycle.handlePlayerReconnect(level, controller, run, player);
                helper.assertFalse(spectator(player), "back after the fight: on their feet");
                helper.assertFalse(run.downedPlayers().containsKey(uuid), "back after the fight: not downed");
                helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE,
                    "back after the fight: still in the run");
            } finally {
                if (run != null) {
                    RaidRunLifecycle.forceEnd(server, controller, run);
                }
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /** On an arena's exit timer a lethal hit puts the player back on their feet, not downed. */
    public static void arenaNoDownAfterFight(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            ArenaRun run = null;
            try {
                run = startArena(helper, controller, spawnerRel, player, "gt_l11_arena_");
                helper.assertTrue(ArenaRunLifecycle.forceEnd(level, controller, run), "staff ends the run");
                helper.assertTrue(run.phase() == ArenaPhase.CLOSING, "on the exit timer: " + run.phase());

                helper.assertTrue(LivingEntityHooks.handlePlayerLethal(player, null), "the lethal hit is still taken");
                helper.assertFalse(spectator(player), "not downed after the fight");
                helper.assertFalse(run.downedPlayers().containsKey(uuid), "no downed entry");
                helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE,
                    "still in the run (and on its board): " + run.participants().get(uuid));
                helper.assertTrue(player.getHealth() > 0, "alive: " + player.getHealth());
            } finally {
                if (run != null) {
                    ArenaRunLifecycle.forceEnd(level, controller, run);
                }
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /**
     * 4.62.4: the only arena player drops and logs in again. Until the join handling (a tick later) puts them back in, they
     * are online but still marked as away: the run waits, and isn't lost as a wipe. Then they stand in the wave again.
     */
    public static void arenaWaitsForTheJoinHandling(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            ArenaRun run;
            try {
                run = startArena(helper, controller, spawnerRel, player, "gt_rejoin_arena_");
            } catch (RuntimeException e) {
                level.getServer().getPlayerList().remove(player);
                throw e;
            }
            helper.runAfterDelay(3, () -> {
                // On the player list, but marked as away: what the run's tick sees between the login and the handling.
                ArenaRunLifecycle.handlePlayerDisconnect(level, controller, run, player);
                helper.runAfterDelay(5, () -> {
                    try {
                        helper.assertTrue(run.phase() == ArenaPhase.RUNNING, "the run waits: " + run.phase() + ", " + run.outcome());
                        ArenaRunLifecycle.handlePlayerReconnect(level, controller, run, player);
                        helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE
                            && !spectator(player), "back in the wave: " + run.participants().get(uuid));
                    } finally {
                        ArenaRunLifecycle.forceEnd(level, controller, run);
                        level.getServer().getPlayerList().remove(player);
                    }
                    helper.succeed();
                });
            });
        });
    }

    // ── L10: a dying split slime discarded with its run ─────────────────────

    /**
     * A run slime killed (dying, not split yet) when its arena run ends is discarded without splitting: no parts are
     * left behind. A plain discard of the same kind of slime does split (what the run used to do).
     */
    public static void arenaDyingSlimeLeavesNoParts(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        List<UUID> parents = new CopyOnWriteArrayList<>();
        List<LivingEntity> parts = new CopyOnWriteArrayList<>();
        RunSplits.PartListener listener = (lvl, parent, part) -> {
            parents.add(parent);
            parts.add(part);
        };
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            RunSplits.LISTENERS.add(listener);
            ArenaRun run = null;
            try {
                // Control: vanilla splits a dying slime on any removal, a discard included.
                Slime plain = dyingRunSlime(helper, new BlockPos(2, 1, 6));
                plain.discard();
                helper.assertTrue(parents.contains(plain.getUUID()), "a plain discard of a dying slime splits it");

                run = startArena(helper, controller, spawnerRel, player, "gt_l10_arena_");
                Slime slime = dyingRunSlime(helper, new BlockPos(6, 1, 6));
                java.lang.reflect.Method add = ArenaRun.class.getDeclaredMethod("addAliveMob", UUID.class);
                add.setAccessible(true);
                add.invoke(run, slime.getUUID()); // a wave mob of the run, dying as the run ends
                helper.assertTrue(ArenaRunLifecycle.forceEnd(level, controller, run), "staff ends the run");
                helper.assertTrue(slime.isRemoved(), "the dying slime is discarded with the run");
                helper.assertFalse(parents.contains(slime.getUUID()), "it left no parts behind");
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            } finally {
                RunSplits.LISTENERS.remove(listener);
                parts.forEach(LivingEntity::discard);
                if (run != null) {
                    ArenaRunLifecycle.forceEnd(level, controller, run);
                }
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    // ── L14: an instance stuck RUNNING with no run ──────────────────────────

    /** A raid and an arena instance marked RUNNING with no run stored for it are freed within a second or so. */
    @SuppressWarnings("unchecked")
    public static void stuckInstancesFreed(GameTestHelper helper) {
        BlockPos raidRel = new BlockPos(1, 1, 1);
        BlockPos raidSpawnerRel = new BlockPos(1, 1, 5);
        BlockPos arenaRel = new BlockPos(5, 1, 1);
        BlockPos arenaSpawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(raidSpawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(arenaSpawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            helper.assertTrue(ActivityRegistry.changeId(raid, testId("gt_l14_raid_")) == null, "raid test id set");
            helper.assertTrue(ActivityRegistry.changeId(arena, testId("gt_l14_arena_")) == null, "arena test id set");
            helper.assertTrue(raid.addInstance(helper.absolutePos(raidSpawnerRel), level.dimension()), "raid instance");
            helper.assertTrue(arena.addInstance(helper.absolutePos(arenaSpawnerRel), level.dimension()), "arena instance");
            try {
                // What an exception between reserving the instance and storing its run leaves behind.
                var raidField = RaidControllerBlockEntity.class.getDeclaredField("instances");
                raidField.setAccessible(true);
                var raidInstances = (List<RaidControllerBlockEntity.RaidInstanceState>) raidField.get(raid);
                raidInstances.set(0, raidInstances.get(0).withStatus(InstanceStatus.RUNNING, 0));
                var arenaField = ArenaControllerBlockEntity.class.getDeclaredField("instances");
                arenaField.setAccessible(true);
                var arenaInstances = (List<ArenaControllerBlockEntity.ArenaInstanceState>) arenaField.get(arena);
                arenaInstances.set(0, arenaInstances.get(0).withStatus(InstanceStatus.RUNNING, 0));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            whenTrue(helper, 50, () -> raid.getInstances().get(0).status() == InstanceStatus.FREE
                    && arena.getInstances().get(0).status() == InstanceStatus.FREE,
                () -> "the stuck instances are freed: raid " + raid.getInstances().get(0).status()
                    + ", arena " + arena.getInstances().get(0).status(), helper::succeed);
        });
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** A raid on the spawner (an iron golem boss without AI) for {@code player}; returns the run. */
    static RaidRun startRaid(GameTestHelper helper, RaidControllerBlockEntity controller, BlockPos spawnerRel,
                                     ServerPlayer player, String idPrefix) {
        ServerLevel level = helper.getLevel();
        RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
        helper.assertTrue(ActivityRegistry.changeId(controller, testId(idPrefix)) == null, "test id set");
        spawner.setMobId("minecraft:iron_golem");
        spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 2)), level.dimension());
        helper.assertTrue(controller.addInstance(helper.absolutePos(spawnerRel), level.dimension()), "instance linked");
        helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player)
            && controller.startRaid(player), "the raid starts");
        RaidRun run = controller.getActiveRuns().values().iterator().next();
        if (run.bossUuid() != null && level.getEntity(run.bossUuid()) instanceof Mob boss) {
            boss.setNoAi(true);
        }
        return run;
    }

    /** An arena run on an empty spawner for {@code player}; returns the run. */
    static ArenaRun startArena(GameTestHelper helper, ArenaControllerBlockEntity controller, BlockPos spawnerRel,
                                       ServerPlayer player, String idPrefix) {
        ServerLevel level = helper.getLevel();
        ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
        helper.assertTrue(ActivityRegistry.changeId(controller, testId(idPrefix)) == null, "test id set");
        spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
        helper.assertTrue(controller.addInstance(helper.absolutePos(spawnerRel), level.dimension()), "instance linked");
        helper.assertTrue(controller.createLobby(player), "the player makes a lobby");
        helper.assertTrue(controller.startRun(player), "the run starts");
        helper.assertTrue(controller.getActiveRuns().size() == 1, "one run");
        return controller.getActiveRuns().values().iterator().next();
    }

    /** A size-4 run slime whose parts stay in the run, killed: dying (death animation), not split yet. */
    private static Slime dyingRunSlime(GameTestHelper helper, BlockPos rel) {
        ServerLevel level = helper.getLevel();
        Slime slime = EntityType.SLIME.create(level);
        helper.assertTrue(slime != null, "a slime");
        slime.setSize(4, true);
        slime.setNoAi(true);
        slime.setPersistenceRequired();
        net.ledok.arenas_ld.util.EntityEquipmentHelper.markRunMob(slime);
        RunSplits.markRoot(slime, 100);
        BlockPos at = helper.absolutePos(rel);
        slime.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        helper.assertTrue(level.addFreshEntity(slime), "the slime is in the world");
        slime.hurt(level.damageSources().genericKill(), 10000);
        helper.assertTrue(slime.isDeadOrDying() && !slime.isRemoved(), "the slime is dying, not removed yet");
        return slime;
    }

    /**
     * The player's real game mode is spectator. Not {@code isSpectator()}: the mock players of
     * {@code makeMockServerPlayerInLevel} override it to always answer false (and {@code isCreative()} true).
     */
    static boolean spectator(ServerPlayer player) {
        return player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SPECTATOR;
    }

    private static String testId(String prefix) {
        return ResourceLocation.fromNamespaceAndPath("arenas_ld", prefix + UUID.randomUUID().toString().substring(0, 8))
            .toString();
    }

    /** Runs {@code then} on the first tick {@code ready} holds, failing after {@code ticks} ticks. */
    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, Supplier<String> what,
                                 Runnable then) {
        if (ready.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            helper.fail("timed out waiting: " + what.get());
        } else {
            helper.runAfterDelay(1, () -> whenTrue(helper, ticks - 1, ready, what, then));
        }
    }
}
