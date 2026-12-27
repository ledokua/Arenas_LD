package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 4.61.0 audit fixes M6, M9, M10 and M12: absent players after a crash, the arena wave-mob leash, arena leavers out of
 * the running lobby, and Leave Queue keeping the party. A crash is played by taking a player off the player list: on
 * Fabric that fires no disconnect event, so the run must notice the absence itself (NeoForge fires its logout event
 * from {@code PlayerList.remove}, so there the event path runs, with the same end result).
 */
public final class MediumAuditGameTests {
    private MediumAuditGameTests() {
    }

    // ── M12: Leave Queue keeps the party ────────────────────────────────────

    /** A raid and an arena lobby queued for lack of instances leave the queue; owner and member stay together. */
    public static void leaveQueueKeepsParty(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos raidRel = new BlockPos(1, 1, 1);
        BlockPos arenaRel = new BlockPos(3, 1, 1);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            helper.assertTrue(ActivityRegistry.changeId(raid, testId("gt_mq_raid_")) == null, "raid test id set");
            helper.assertTrue(ActivityRegistry.changeId(arena, testId("gt_mq_arena_")) == null, "arena test id set");
            ServerPlayer owner = helper.makeMockServerPlayerInLevel();
            ServerPlayer member = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(owner);
            moddedClient.accept(member);
            try {
                // Raid: no instance, so Start queues the lobby.
                helper.assertTrue(raid.createLobby(owner), "raid: the owner makes a lobby");
                UUID raidLobby = raid.getLobbyByMember(owner.getUUID()).lobbyId();
                helper.assertTrue(raid.joinLobby(member, raidLobby), "raid: the member joins");
                helper.assertTrue(raid.toggleReady(owner) && raid.toggleReady(member), "raid: both ready");
                raid.startRaid(owner);
                helper.assertTrue(raid.getQueuedLobbyIds().contains(raidLobby), "raid: the lobby is queued");
                helper.assertFalse(raid.leaveQueue(member), "raid: only the owner takes the lobby out of the queue");
                helper.assertTrue(raid.leaveQueue(owner), "raid: the owner leaves the queue");
                helper.assertFalse(raid.getQueuedLobbyIds().contains(raidLobby), "raid: no longer queued");
                Lobby raidAfter = raid.getLobbyById(raidLobby);
                helper.assertTrue(raidAfter != null && raidAfter.isOwner(owner.getUUID())
                    && raidAfter.isMember(member.getUUID()), "raid: the party is intact under the same owner");
                helper.assertFalse(raid.leaveQueue(owner), "raid: a lobby not queued can't leave the queue");
                raid.leaveLobby(member);
                raid.leaveLobby(owner);

                // Arena: the same.
                helper.assertTrue(arena.createLobby(owner), "arena: the owner makes a lobby");
                UUID arenaLobby = arena.getLobbyByMember(owner.getUUID()).lobbyId();
                helper.assertTrue(arena.joinLobby(member, arenaLobby), "arena: the member joins");
                arena.startRun(owner);
                helper.assertTrue(arena.getQueuedLobbyIds().contains(arenaLobby), "arena: the lobby is queued");
                helper.assertFalse(arena.leaveQueue(member), "arena: only the owner takes the lobby out of the queue");
                helper.assertTrue(arena.leaveQueue(owner), "arena: the owner leaves the queue");
                helper.assertFalse(arena.getQueuedLobbyIds().contains(arenaLobby), "arena: no longer queued");
                Lobby arenaAfter = arena.getLobbyById(arenaLobby);
                helper.assertTrue(arenaAfter != null && arenaAfter.isOwner(owner.getUUID())
                    && arenaAfter.isMember(member.getUUID()), "arena: the party is intact under the same owner");
            } finally {
                raid.leaveLobby(member.getUUID());
                raid.leaveLobby(owner.getUUID());
                arena.leaveLobby(member.getUUID());
                arena.leaveLobby(owner.getUUID());
                server.getPlayerList().remove(member);
                server.getPlayerList().remove(owner);
            }
            helper.succeed();
        });
    }

    // ── M6: a raid player absent after a crash ──────────────────────────────

    /** A raid player who is gone with no disconnect on record is timed out by the grace, and the empty raid ends. */
    public static void raidAbsentAfterCrash(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            helper.assertTrue(ActivityRegistry.changeId(controller, testId("gt_mcrash_raid_")) == null, "test id set");
            controller.setDisconnectGraceTicks(10);
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setMobId("minecraft:iron_golem");
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 2)), level.dimension());
            helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            RaidRun run;
            try {
                helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player)
                    && controller.startRaid(player), "the raid starts");
                run = controller.getActiveRuns().values().iterator().next();
                if (run.bossUuid() != null && level.getEntity(run.bossUuid()) instanceof Mob boss) {
                    boss.setNoAi(true);
                }
            } finally {
                server.getPlayerList().remove(player); // the "crash": gone without a disconnect event (Fabric)
            }
            RaidRun started = run;
            whenTrue(helper, 100, () -> started.participants().get(uuid).status() == ParticipantStatus.REMOVED,
                () -> "the absent player is out past grace: " + started.participants().get(uuid), () ->
                    whenTrue(helper, 100, () -> !controller.getActiveRuns().containsValue(started),
                        () -> "the raid nobody is left in ends: " + started.phase(), () -> {
                            PendingRestoreStore.get(server).take(uuid);
                            helper.succeed();
                        }));
        });
    }

    // ── M6 + M10: arena absentees and leavers ───────────────────────────────

    /**
     * Two players in an arena; one is gone without a disconnect event while the other plays on. The absentee is
     * downed with a disconnect on record at once (so a wipe can be seen), out of the run past grace, and then out of
     * the running lobby (M10), which the other still owns.
     */
    public static void arenaAbsentLeavesLobby(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            controller.setDisconnectGraceTicks(10); // well before the empty arena's first wave ends it (3 s)
            ServerPlayer owner = helper.makeMockServerPlayerInLevel();
            ServerPlayer member = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(owner);
            moddedClient.accept(member);
            UUID memberId = member.getUUID();
            ArenaRun run;
            UUID lobbyId;
            try {
                run = startArena(helper, controller, spawnerRel, owner, member, "gt_mabsent_");
                lobbyId = run.lobbyId();
            } catch (RuntimeException e) {
                server.getPlayerList().remove(member);
                server.getPlayerList().remove(owner);
                throw e;
            }
            server.getPlayerList().remove(member); // the "crash"
            ArenaRun started = run;
            whenTrue(helper, 5, () -> started.disconnectedAt().containsKey(memberId),
                "the absentee's disconnect is on record while the owner plays on", () -> {
                    helper.assertTrue(started.participants().get(memberId).status() == ParticipantStatus.DOWNED,
                        "the absentee is downed: " + started.participants().get(memberId));
                    whenTrue(helper, 100, () -> started.participants().get(memberId).status() == ParticipantStatus.REMOVED,
                        () -> "out of the arena past grace: " + started.participants().get(memberId), () -> {
                            try {
                                Lobby lobby = controller.getLobbyById(lobbyId);
                                helper.assertTrue(lobby != null && !lobby.isMember(memberId),
                                    "the absentee left the running lobby: " + lobby);
                                helper.assertTrue(lobby.isOwner(owner.getUUID()), "the owner still owns it");
                                helper.assertTrue(controller.getLobbyByMember(memberId) == null,
                                    "the absentee is free to join another lobby");
                                helper.assertTrue(ArenaRunLifecycle.exitEarly(server, owner), "the owner leaves too");
                            } finally {
                                server.getPlayerList().remove(owner);
                                PendingRestoreStore.get(server).take(memberId);
                            }
                            helper.succeed();
                        });
                });
        });
    }

    /** M10: a player who exits a running arena leaves its lobby at once; the last one is kept until the run ends. */
    public static void arenaExitLeavesLobby(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer owner = helper.makeMockServerPlayerInLevel();
            ServerPlayer member = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(owner);
            moddedClient.accept(member);
            try {
                ArenaRun run = startArena(helper, controller, spawnerRel, owner, member, "gt_mexit_");
                // The owner leaves first: ownership goes to the member still in the run.
                helper.assertTrue(ArenaRunLifecycle.exitEarly(server, owner), "the owner exits");
                Lobby lobby = controller.getLobbyById(run.lobbyId());
                helper.assertTrue(lobby != null && !lobby.isMember(owner.getUUID()), "the owner left the running lobby");
                helper.assertTrue(lobby.isOwner(member.getUUID()), "the member owns it now");
                helper.assertTrue(controller.getLobbyByMember(owner.getUUID()) == null, "the owner is free");
                helper.assertTrue(ArenaRunLifecycle.exitEarly(server, member), "the member exits");
                // The last one out stays in the lobby (it must not be empty while the run goes); the run nobody is
                // left in is lost as abandoned and takes the lobby with it when it closes.
                helper.assertTrue(controller.getLobbyByMember(member.getUUID()) != null
                    || !controller.getActiveRuns().containsValue(run), "the last member is kept until the run ends");
                whenTrue(helper, 60, () -> run.phase() == net.ledok.arenas_ld.arena.run.ArenaPhase.CLOSING
                        || run.phase() == net.ledok.arenas_ld.arena.run.ArenaPhase.DONE
                        || !controller.getActiveRuns().containsValue(run),
                    () -> "the run nobody is left in ends: " + run.phase(), () -> {
                        server.getPlayerList().remove(member);
                        server.getPlayerList().remove(owner);
                        helper.succeed();
                    });
            } catch (RuntimeException e) {
                server.getPlayerList().remove(member);
                server.getPlayerList().remove(owner);
                throw e;
            }
        });
    }

    // ── M9: the wave-mob leash ──────────────────────────────────────────────

    /** A run mob found past the battle radius (+ the margin) is put back inside within a second. */
    public static void arenaMobLeash(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        ServerLevel level = helper.getLevel();
        BlockPos center = helper.absolutePos(spawnerRel);
        // Outside this test's own space (9.5 blocks out): own batch, so no neighbor test's setup clears it. That spot
        // can be in a chunk the test doesn't hold: a mob added there before the chunk is loaded can't be looked up, so
        // the run counts it as gone (a fresh run doesn't wait for the chunks around it). The chunk is held first.
        net.minecraft.world.phys.Vec3 outside = new net.minecraft.world.phys.Vec3(center.getX() + 0.5 + 9.5, center.getY(),
            center.getZ() + 0.5);
        net.minecraft.world.level.ChunkPos chunk = new net.minecraft.world.level.ChunkPos(BlockPos.containing(outside));
        boolean heldBefore = level.getForcedChunks().contains(chunk.toLong());
        level.setChunkForced(chunk.x, chunk.z, true);
        Mob mob = EntityType.HUSK.create(level); // no burning in daylight
        helper.assertTrue(mob != null, "a husk");
        mob.setNoAi(true);
        net.ledok.arenas_ld.util.EntityEquipmentHelper.markRunMob(mob); // persistent, as a real wave mob
        mob.moveTo(outside.x, outside.y, outside.z, 0f, 0f);
        ServerPlayer[] owner = new ServerPlayer[1];
        // Also after a failure: a run left behind keeps its player on a team without friendly fire, and every mock player
        // has the same name, so later PvP tests would do no damage.
        Runnable cleanup = () -> {
            mob.discard();
            if (owner[0] != null) {
                ArenaRunLifecycle.exitEarly(level.getServer(), owner[0]);
                level.getServer().getPlayerList().remove(owner[0]);
            }
            level.setChunkForced(chunk.x, chunk.z, heldBefore);
        };
        whenTrue(helper, LEASH_CHUNK_TICKS, () -> level.isPositionEntityTicking(BlockPos.containing(outside)),
            () -> "the chunk outside the arena is loaded", cleanup, () -> {
                ArenaRun run;
                try {
                    ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
                    ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
                    spawner.setBattleRadius(4);
                    owner[0] = helper.makeMockServerPlayerInLevel();
                    moddedClient.accept(owner[0]);
                    run = startArena(helper, controller, spawnerRel, owner[0], null, "gt_mleash_");
                    helper.assertTrue(level.addFreshEntity(mob) && level.getEntity(mob.getUUID()) == mob,
                        "the husk is in the world");
                    java.lang.reflect.Method add = ArenaRun.class.getDeclaredMethod("addAliveMob", UUID.class);
                    add.setAccessible(true);
                    add.invoke(run, mob.getUUID()); // tracked as a wave mob of the run
                } catch (ReflectiveOperationException e) {
                    cleanup.run();
                    throw new IllegalStateException(e);
                } catch (RuntimeException e) {
                    cleanup.run();
                    throw e;
                }
                double limit = 4 + 4; // battle radius + the leash margin
                whenTrue(helper, 30, () -> horizontalDistanceSq(mob, center) <= limit * limit,
                    () -> "the strayed mob is pulled back: " + Math.sqrt(horizontalDistanceSq(mob, center))
                        + " (phase " + run.phase() + ", removed " + mob.getRemovalReason() + ", tracked "
                        + run.aliveMobs().contains(mob.getUUID()) + ")", cleanup, () -> {
                        boolean live = mob.isAlive() && run.aliveMobs().contains(mob.getUUID());
                        cleanup.run();
                        helper.assertTrue(live, "still a live wave mob of the run");
                        helper.succeed();
                    });
            });
    }

    /** Ticks the leash test waits for its chunk: the test server runs thousands a second, a chunk needs real time. */
    private static final int LEASH_CHUNK_TICKS = 20_000;

    // ── helpers ─────────────────────────────────────────────────────────────

    /** An arena run on an empty spawner for {@code owner} (and {@code member}, when given); returns the run. */
    private static ArenaRun startArena(GameTestHelper helper, ArenaControllerBlockEntity controller, BlockPos spawnerRel,
                                       ServerPlayer owner, @org.jetbrains.annotations.Nullable ServerPlayer member,
                                       String idPrefix) {
        ServerLevel level = helper.getLevel();
        ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
        helper.assertTrue(ActivityRegistry.changeId(controller, testId(idPrefix)) == null, "test id set");
        BlockPos spawnerPos = helper.absolutePos(spawnerRel);
        spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
        helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
        helper.assertTrue(controller.createLobby(owner), "the owner makes a lobby");
        if (member != null) {
            helper.assertTrue(controller.joinLobby(member, controller.getLobbyByMember(owner.getUUID()).lobbyId()),
                "the member joins");
        }
        helper.assertTrue(controller.startRun(owner), "the run starts");
        helper.assertTrue(controller.getActiveRuns().size() == 1, "one run");
        return controller.getActiveRuns().values().iterator().next();
    }

    private static double horizontalDistanceSq(Entity entity, BlockPos center) {
        double dx = entity.getX() - (center.getX() + 0.5);
        double dz = entity.getZ() - (center.getZ() + 0.5);
        return dx * dx + dz * dz;
    }

    private static String testId(String prefix) {
        return ResourceLocation.fromNamespaceAndPath("arenas_ld", prefix + UUID.randomUUID().toString().substring(0, 8))
            .toString();
    }

    /** Runs {@code then} on the first tick {@code ready} holds, failing after {@code ticks} ticks. */
    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, String what, Runnable then) {
        whenTrue(helper, ticks, ready, () -> what, then);
    }

    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, Supplier<String> what,
                                 Runnable then) {
        whenTrue(helper, ticks, ready, what, () -> { }, then);
    }

    /** As above; {@code onTimeout} cleans up before the test fails. */
    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, Supplier<String> what,
                                 Runnable onTimeout, Runnable then) {
        if (ready.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            String message = what.get();
            onTimeout.run();
            helper.fail("timed out waiting: " + message);
        } else {
            helper.runAfterDelay(1, () -> whenTrue(helper, ticks - 1, ready, what, onTimeout, then));
        }
    }
}
