package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.ledok.arenas_ld.util.RunSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Restart, disconnect and offline-at-run-end coverage (4.47.0, review "code-health"): the paths that only break on a
 * live server, after a restart or when somebody's connection drops, and that the refactors after this one lean on.
 *
 * <p>Disconnects go through the player's real connection ({@link #disconnect}), so the loader's disconnect event and
 * every run system's listener run as on a server; a returning player joins with the same UUID and the deferred join
 * handlers run the next tick.
 */
public final class RestartGameTests {
    /**
     * Per running test: what the loader needs done to a fresh test player before mod payloads may be sent to it
     * (NeoForge refuses payloads on a channel the client never opened). Keyed by the test's helper, weakly, so a
     * finished test leaves nothing behind and tests running side by side never see each other's hook.
     */
    private static final java.util.Map<GameTestHelper, java.util.function.Consumer<ServerPlayer>> ACCEPT_PAYLOADS =
        java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private RestartGameTests() {
    }

    /**
     * Runs {@code test} with {@code acceptPayloads} applied to every test player it makes (the NeoForge holder passes
     * its channel opener; Fabric needs nothing).
     */
    public static void withPayloads(GameTestHelper helper, java.util.function.Consumer<ServerPlayer> acceptPayloads,
                                    java.util.function.Consumer<GameTestHelper> test) {
        ACCEPT_PAYLOADS.put(helper, acceptPayloads);
        test.accept(helper);
    }

    // ── controller save → load → save ────────────────────────────────────────

    /**
     * Each controller type, with settings away from their defaults, saves, loads into a fresh block entity and saves
     * again to the same tag (lists compared as sets: their order is not part of the contract). A field that is saved
     * but not read back, or read into the wrong place, shows up here as the path where the two saves differ.
     */
    public static void controllerSaveRoundTrip(GameTestHelper helper) {
        HolderLookup.Provider registries = helper.getLevel().registryAccess();
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos instance = helper.absolutePos(new BlockPos(5, 1, 5));
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_roundtrip_" + suffix());
        RunSettings settings = new RunSettings(RunSettings.REQUIRED, 2.5, false);

        // Detached block entities (no level): nothing registers with the activity index or the run managers.
        var dungeonState = BlockRegistry.DUNGEON_CONTROLLER_BLOCK.defaultBlockState();
        DungeonControllerBlockEntity dungeon = new DungeonControllerBlockEntity(pos, dungeonState);
        dungeon.storeActivityId(id);
        dungeon.setCooldownTicks(1234);
        dungeon.setCloseTimerSeconds(77);
        dungeon.setRespawnTimeTicks(321);
        dungeon.setDeathTimePenaltyTicks(45);
        dungeon.setMaxPartySize(3);
        dungeon.setInviteExpiryTicks(999);
        dungeon.setDisconnectGraceTicks(555);
        dungeon.setLobbyOfflineTimeoutTicks(4444);
        dungeon.addInstance(instance, Level.NETHER);
        dungeon.setRunSettings(settings);
        CompoundTag dungeonSaved = dungeon.saveWithoutMetadata(registries);
        DungeonControllerBlockEntity dungeonLoaded = new DungeonControllerBlockEntity(pos, dungeonState);
        dungeonLoaded.loadWithComponents(dungeonSaved, registries);
        helper.assertTrue(!dungeonLoaded.settingsLoadFailed(), "the dungeon controller loads its own save");
        helper.assertTrue(id.equals(dungeonLoaded.activityId()), "dungeon: the activity id comes back");
        helper.assertTrue(dungeonLoaded.getCooldownTicks() == 1234 && dungeonLoaded.getRespawnTimeTicks() == 321
                && dungeonLoaded.getMaxPartySize() == 3 && dungeonLoaded.getDisconnectGraceTicks() == 555
                && dungeonLoaded.getLobbyOfflineTimeoutTicks() == 4444 && dungeonLoaded.getInviteExpiryTicks() == 999
                && dungeonLoaded.getDeathTimePenaltyTicks() == 45,
            "dungeon: the timings come back");
        helper.assertTrue(dungeonLoaded.getInstances().equals(List.of(instance))
            && dungeonLoaded.getInstanceDimension(instance).equals(Level.NETHER), "dungeon: the instance and its dimension come back");
        helper.assertTrue(settings.equals(dungeonLoaded.getRunSettings()), "dungeon: the run settings come back");
        assertSameSave(helper, "dungeon", dungeonSaved, dungeonLoaded.saveWithoutMetadata(registries));

        var raidState = BlockRegistry.RAID_CONTROLLER_BLOCK.defaultBlockState();
        RaidControllerBlockEntity raid = new RaidControllerBlockEntity(pos, raidState);
        raid.storeActivityId(id);
        raid.setCooldownTicks(1234);
        raid.setCloseTimerSeconds(77);
        raid.setRespawnTimeTicks(321);
        raid.setDeathTimePenaltyTicks(45);
        raid.setMaxPartySize(3);
        raid.setInviteExpiryTicks(999);
        raid.setDisconnectGraceTicks(555);
        raid.setLobbyOfflineTimeoutTicks(4444);
        raid.addInstance(instance, Level.NETHER);
        raid.setRunSettings(settings);
        CompoundTag raidSaved = raid.saveWithoutMetadata(registries);
        RaidControllerBlockEntity raidLoaded = new RaidControllerBlockEntity(pos, raidState);
        raidLoaded.loadWithComponents(raidSaved, registries);
        helper.assertTrue(!raidLoaded.settingsLoadFailed(), "the raid controller loads its own save");
        helper.assertTrue(id.equals(raidLoaded.activityId()), "raid: the activity id comes back");
        helper.assertTrue(raidLoaded.getCooldownTicks() == 1234 && raidLoaded.getRespawnTimeTicks() == 321
                && raidLoaded.getMaxPartySize() == 3 && raidLoaded.getDisconnectGraceTicks() == 555,
            "raid: the timings come back");
        helper.assertTrue(raidLoaded.getInstances().size() == 1 && raidLoaded.getInstances().get(0).spawnerPos().equals(instance)
            && raidLoaded.getInstances().get(0).dimension().equals(Level.NETHER), "raid: the instance comes back");
        helper.assertTrue(settings.equals(raidLoaded.getRunSettings()), "raid: the run settings come back");
        assertSameSave(helper, "raid", raidSaved, raidLoaded.saveWithoutMetadata(registries));

        var arenaState = BlockRegistry.ARENA_CONTROLLER_BLOCK.defaultBlockState();
        ArenaControllerBlockEntity arena = new ArenaControllerBlockEntity(pos, arenaState);
        arena.storeActivityId(id);
        arena.setCooldownTicks(1234);
        arena.setCloseTimerSeconds(77);
        arena.setRespawnTimeTicks(321);
        arena.setDeathTimePenaltyTicks(45);
        arena.setMaxPartySize(3);
        arena.setInviteExpiryTicks(999);
        arena.setDisconnectGraceTicks(555);
        arena.setLobbyOfflineTimeoutTicks(4444);
        arena.setMaxWave(12);
        arena.addInstance(instance, Level.NETHER);
        CompoundTag arenaSaved = arena.saveWithoutMetadata(registries);
        ArenaControllerBlockEntity arenaLoaded = new ArenaControllerBlockEntity(pos, arenaState);
        arenaLoaded.loadWithComponents(arenaSaved, registries);
        helper.assertTrue(!arenaLoaded.settingsLoadFailed(), "the arena controller loads its own save");
        helper.assertTrue(id.equals(arenaLoaded.activityId()), "arena: the activity id comes back");
        helper.assertTrue(arenaLoaded.getCooldownTicks() == 1234 && arenaLoaded.getRespawnTimeTicks() == 321
                && arenaLoaded.getMaxPartySize() == 3 && arenaLoaded.getDisconnectGraceTicks() == 555
                && arenaLoaded.getMaxWave() == 12,
            "arena: the timings and the wave ceiling come back");
        helper.assertTrue(arenaLoaded.getInstances().size() == 1 && arenaLoaded.getInstances().get(0).spawnerPos().equals(instance)
            && arenaLoaded.getInstances().get(0).dimension().equals(Level.NETHER), "arena: the instance comes back");
        assertSameSave(helper, "arena", arenaSaved, arenaLoaded.saveWithoutMetadata(registries));
        helper.succeed();
    }

    // ── dungeon ──────────────────────────────────────────────────────────────

    /**
     * A dungeon player drops, the server "restarts" inside their grace (the controller is saved and loaded back in
     * place, as a reboot reads its chunk), and they come back: the disconnect survived the save, the run manager
     * points at the loaded run, and the player stands in it again.
     */
    public static void dungeonRestartWithinGrace(GameTestHelper helper) {
        DungeonSetup setup = dungeonSetup(helper);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = setup.controller(helper);
            controller.setDisconnectGraceTicks(20 * 60);
            ServerPlayer player = startDungeon(helper, setup, controller);
            UUID uuid = player.getUUID();
            BlockPos dbsPos = setup.dbsPos();
            disconnect(player);
            DungeonRun before = controller.getActiveRuns().get(dbsPos);
            helper.assertTrue(before != null && before.isDisconnected(uuid)
                && before.participants().get(uuid).status() == ParticipantStatus.DISCONNECTED, "the drop is on record");

            // The restart: what the chunk holds is read back into the controller, as on boot.
            CompoundTag saved = controller.saveWithoutMetadata(level.registryAccess());
            controller.loadWithComponents(saved, level.registryAccess());
            DungeonRun reloaded = controller.getActiveRuns().get(dbsPos);
            helper.assertTrue(reloaded != null && reloaded != before, "the run was read back from the save");
            helper.assertTrue(reloaded.isDisconnected(uuid)
                && reloaded.participants().get(uuid).status() == ParticipantStatus.DISCONNECTED
                && reloaded.returnPoints().containsKey(uuid), "the disconnect and the way home survive the save");
            helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid) == reloaded,
                "the run manager is pointed at the loaded run (it is rebuilt from the save on boot)");

            ServerPlayer back = survivalPlayer(helper, setup.home(), uuid);
            Supplier<RunParticipant> participant = () -> reloaded.participants().get(uuid);
            whenTrue(helper, 60, () -> participant.get().status() == ParticipantStatus.ACTIVE,
                () -> "back in the loaded run standing: " + participant.get(), () -> {
                    try {
                        helper.assertTrue(!reloaded.isDisconnected(uuid), "the disconnect is cleared");
                        helper.assertTrue(back.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "playing, not a spectator");
                        helper.assertTrue(DungeonRunLifecycle.exitEarly(server, back), "they can leave the loaded run");
                        helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid) == null, "and are out of it");
                    } finally {
                        server.getPlayerList().remove(back);
                    }
                    helper.succeed();
                });
        });
    }

    /**
     * A dungeon player stays away past their grace: they are taken out of the run, the way home is kept in the
     * {@link PendingRestoreStore}, the abandoned run ends, and when they log in they are sent home and the entry is used up.
     */
    public static void dungeonGraceExpires(GameTestHelper helper) {
        DungeonSetup setup = dungeonSetup(helper);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = setup.controller(helper);
            controller.setDisconnectGraceTicks(10);
            ServerPlayer player = startDungeon(helper, setup, controller);
            UUID uuid = player.getUUID();
            DungeonRun run = controller.getActiveRuns().get(setup.dbsPos());
            disconnect(player);
            whenTrue(helper, 80, () -> run.participants().get(uuid).status() == ParticipantStatus.REMOVED,
                () -> "out of the run past grace: " + run.participants().get(uuid), () -> {
                    helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid) == null, "the manager forgot them");
                    whenTrue(helper, 40, () -> !controller.getActiveRuns().containsKey(setup.dbsPos()),
                        "the run nobody is left in ends", () ->
                            expectSentHome(helper, uuid, setup.home(), helper.absolutePos(new BlockPos(7, 1, 7)), true));
                });
        });
    }

    // ── raid ─────────────────────────────────────────────────────────────────

    /** A raid player drops and comes back within grace: held downed meanwhile, back in the raid (not removed) after. */
    public static void raidDisconnectGrace(GameTestHelper helper) {
        RaidSetup setup = raidSetup(helper);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity controller = setup.controller(helper);
            controller.setDisconnectGraceTicks(20 * 60);
            ServerPlayer player = startRaid(helper, setup, controller);
            UUID uuid = player.getUUID();
            RaidRun run = controller.getActiveRuns().get(setup.key());
            disconnect(player);
            helper.assertTrue(run.disconnectedAt().containsKey(uuid)
                && run.participants().get(uuid).status() == ParticipantStatus.DOWNED, "the drop holds them downed");
            helper.runAfterDelay(20, () -> {
                helper.assertTrue(controller.getActiveRuns().get(setup.key()) == run, "the raid waits for them");
                helper.assertTrue(run.participants().get(uuid).status() != ParticipantStatus.REMOVED, "still in it");
                ServerPlayer back = survivalPlayer(helper, setup.home(), uuid);
                whenTrue(helper, 40, () -> !run.disconnectedAt().containsKey(uuid),
                    "the return is noticed", () -> {
                        try {
                            helper.assertTrue(run.participants().get(uuid).status() != ParticipantStatus.REMOVED,
                                "back in the raid, not out of it: " + run.participants().get(uuid));
                            endRaid(helper, setup, controller);
                            helper.assertTrue(back.blockPosition().equals(setup.home()),
                                "sent home at the end: " + back.blockPosition());
                        } finally {
                            server.getPlayerList().remove(back);
                        }
                        helper.succeed();
                    });
            });
        });
    }

    /**
     * A raid player stays away past grace: out of the raid, which then ends with nobody left; the way home waits in
     * the store and is used on their next login.
     */
    public static void raidGraceExpires(GameTestHelper helper) {
        RaidSetup setup = raidSetup(helper);
        helper.runAfterDelay(3, () -> {
            RaidControllerBlockEntity controller = setup.controller(helper);
            controller.setDisconnectGraceTicks(10);
            ServerPlayer player = startRaid(helper, setup, controller);
            UUID uuid = player.getUUID();
            RaidRun run = controller.getActiveRuns().get(setup.key());
            disconnect(player);
            whenTrue(helper, 80, () -> run.participants().get(uuid).status() == ParticipantStatus.REMOVED,
                () -> "out of the raid past grace: " + run.participants().get(uuid), () ->
                    whenTrue(helper, 60, () -> !controller.getActiveRuns().containsKey(setup.key()),
                        "the raid nobody is left in ends", () ->
                            expectSentHome(helper, uuid, setup.home(), helper.absolutePos(new BlockPos(7, 1, 1)), true)));
        });
    }

    /**
     * 4.62.2, hardcore: a player who drops is held, not out. Back in time they stand in the fight again with the health
     * they left with; past the usual disconnect grace (5 minutes by default, 10 s here) they are out of the raid, which
     * ends a one-player raid.
     */
    public static void raidHardcoreAway(GameTestHelper helper) {
        RaidSetup setup = raidSetup(helper);
        helper.runAfterDelay(3, () -> {
            RaidControllerBlockEntity controller = setup.controller(helper);
            helper.assertTrue(controller.getDisconnectGraceTicks() == 20 * 60 * 5, "5 minutes by default: "
                + controller.getDisconnectGraceTicks());
            controller.setDisconnectGraceTicks(200);
            ServerPlayer player = startRaid(helper, setup, controller, true);
            UUID uuid = player.getUUID();
            RaidRun run = controller.getActiveRuns().get(setup.key());
            helper.assertTrue(run.hardcoreEnabled(), "a hardcore raid");
            player.setHealth(3.0F);
            disconnect(player);
            helper.assertTrue(run.disconnectedAt().containsKey(uuid) && run.downedPlayers().containsKey(uuid)
                && !run.downedPlayers().get(uuid).isOut(), "held, not out: " + run.downedPlayers().get(uuid));
            helper.runAfterDelay(20, () -> {
                ServerPlayer back = survivalPlayer(helper, setup.home(), uuid);
                whenTrue(helper, 40, () -> !run.disconnectedAt().containsKey(uuid), "the return is noticed", () -> {
                    helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE
                        && !run.downedPlayers().containsKey(uuid)
                        && back.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "back in the fight: "
                        + run.participants().get(uuid) + " " + back.gameMode.getGameModeForPlayer());
                    helper.assertTrue(back.getHealth() < 10.0F, "no heal for a relog: " + back.getHealth());
                    disconnect(back);
                    helper.runAfterDelay(150, () -> {
                        helper.assertTrue(run.outcome() == net.ledok.arenas_ld.raid.run.RaidOutcome.IN_PROGRESS
                            && !run.downedPlayers().get(uuid).isOut(), "still time to come back: " + run.outcome());
                        whenTrue(helper, 200, () -> run.outcome() != net.ledok.arenas_ld.raid.run.RaidOutcome.IN_PROGRESS,
                            "away too long: out of the raid, and it ends", helper::succeed);
                    });
                });
            });
        });
    }

    /**
     * 4.60.4 (audit H3): BusyLib's busy marks live in memory only, so a restart drops them. A raid or arena player who
     * reconnects into a restored run is busy again (dungeons always were).
     */
    public static void busyAfterRestart(GameTestHelper helper) {
        RaidSetup setup = raidSetup(helper);
        BlockPos arenaControllerRel = new BlockPos(9, 1, 1);
        BlockPos arenaSpawnerRel = new BlockPos(9, 1, 5);
        helper.setBlock(arenaControllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(arenaSpawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = setup.controller(helper);
            ServerPlayer raider = startRaid(helper, setup, controller);
            ArenaStart arena = startArena(helper, arenaControllerRel, arenaSpawnerRel,
                helper.absolutePos(new BlockPos(11, 1, 6)), "gt_abusy_");
            try {
                RaidRun raid = controller.getActiveRuns().get(setup.key());
                // What a restart leaves: the runs are restored, the busy marks are not.
                net.ledok.arenas_ld.util.BusyStateCompat.clearBusy(raider.getUUID(),
                    net.ledok.arenas_ld.raid.run.RaidRunLifecycle.BUSY_REASON);
                net.ledok.arenas_ld.util.BusyStateCompat.clearBusy(arena.player().getUUID(),
                    net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.BUSY_REASON);
                net.ledok.arenas_ld.raid.run.RaidRunLifecycle.handlePlayerReconnect(level, controller, raid, raider);
                net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.handlePlayerReconnect(level, arena.controller(), arena.run(),
                    arena.player());
                helper.assertTrue(net.ledok.arenas_ld.util.BusyStateCompat.reasons(raider.getUUID())
                    .contains(net.ledok.arenas_ld.raid.run.RaidRunLifecycle.BUSY_REASON), "the raider is busy again");
                helper.assertTrue(net.ledok.arenas_ld.util.BusyStateCompat.reasons(arena.player().getUUID())
                    .contains(net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.BUSY_REASON), "the arena player is busy again");
            } finally {
                server.getPlayerList().remove(raider);
                server.getPlayerList().remove(arena.player());
            }
            helper.succeed();
        });
    }

    // ── arena ────────────────────────────────────────────────────────────────

    /**
     * The arena run ends (staff) while its player is offline: the run holds still while they are away, ending it
     * stores the way home, and their next login uses it.
     */
    public static void arenaOfflineAtRunEnd(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_offend_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
            helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
            controller.setDisconnectGraceTicks(20 * 60);
            BlockPos home = helper.absolutePos(new BlockPos(3, 1, 6));
            ServerPlayer player = survivalPlayer(helper, home);
            UUID uuid = player.getUUID();
            try {
                helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            ArenaRun run = controller.getActiveRuns().values().iterator().next();
            disconnect(player);
            helper.assertTrue(run.disconnectedAt().containsKey(uuid), "the drop is on record");
            helper.runAfterDelay(10, () -> {
                helper.assertTrue(controller.getActiveRuns().containsValue(run), "the run holds still while they are away");
                ArenasApi.InstanceRef instance = new ArenasApi.InstanceRef(level.dimension(), spawnerPos);
                helper.assertTrue(ArenasApi.forceEnd(server, id, instance) == null, "staff end the run");
                helper.assertTrue(ArenasApi.forceEnd(server, id, null) == null, "and close it at once");
                helper.assertTrue(controller.getActiveRuns().isEmpty(), "no run left");
                expectSentHome(helper, uuid, home, helper.absolutePos(new BlockPos(7, 1, 1)), true);
            });
        });
    }

    /**
     * RunExit (4.47.0): an arena {@code /exit} mid-run sends the player home, takes them out of the run and clears
     * their busy state; a second exit finds nothing, and the run nobody is left in ends.
     */
    public static void arenaExitMidRun(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            BlockPos home = helper.absolutePos(new BlockPos(3, 1, 6));
            ArenaStart start = startArena(helper, controllerRel, spawnerRel, home, "gt_aexit_");
            ServerPlayer player = start.player();
            UUID uuid = player.getUUID();
            ArenaRun run = start.run();
            try {
                helper.assertTrue(!player.blockPosition().equals(home), "the player is in the arena");
                helper.assertTrue(net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.exitEarly(server, player), "they leave");
                helper.assertTrue(player.blockPosition().equals(home), "sent home: " + player.blockPosition());
                helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.REMOVED, "out of the run");
                // 4.60.4 (audit H1): online but out of the run, so no wave loot, heal or repair reaches them.
                helper.assertTrue(net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.onlineParticipants(helper.getLevel(), run)
                    .isEmpty(), "a player who left gets no wave rewards");
                helper.assertTrue(!run.returnPoints().containsKey(uuid), "the way home is used up");
                helper.assertTrue(!net.ledok.arenas_ld.util.BusyStateCompat.reasons(uuid)
                    .contains(net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.BUSY_REASON), "no longer busy in the arena");
                helper.assertTrue(!net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.exitEarly(server, player),
                    "a second exit finds no run");
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            // Lost as abandoned: the run moves to CLOSING (its close timer then removes it) or is gone already.
            whenTrue(helper, 60, () -> run.phase() == net.ledok.arenas_ld.arena.run.ArenaPhase.CLOSING
                    || run.phase() == net.ledok.arenas_ld.arena.run.ArenaPhase.DONE
                    || !start.controller().getActiveRuns().containsValue(run),
                () -> "the run nobody is left in ends: " + run.phase(), () -> {
                    try {
                        helper.assertTrue(player.blockPosition().equals(home), "the end does not move them again");
                    } finally {
                        server.getPlayerList().remove(player);
                    }
                    helper.succeed();
                });
        });
    }

    /**
     * RunExit (4.47.0): an arena player offline past grace is taken out of the run, and their way home moves from the
     * run to the {@link PendingRestoreStore} at once (the arena used to keep it in the run); the next login uses it.
     */
    public static void arenaGraceExpires(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            BlockPos home = helper.absolutePos(new BlockPos(3, 1, 6));
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            controller.setDisconnectGraceTicks(10);
            ArenaStart start = startArena(helper, controllerRel, spawnerRel, home, "gt_agrace_");
            UUID uuid = start.player().getUUID();
            ArenaRun run = start.run();
            disconnect(start.player());
            helper.assertTrue(run.disconnectedAt().containsKey(uuid), "the drop is on record");
            whenTrue(helper, 80, () -> run.participants().get(uuid).status() == ParticipantStatus.REMOVED,
                () -> "out of the arena past grace: " + run.participants().get(uuid), () -> {
                    helper.assertTrue(!run.returnPoints().containsKey(uuid), "the way home left the run");
                    helper.assertTrue(!run.disconnectedAt().containsKey(uuid), "the disconnect is cleared");
                    expectSentHome(helper, uuid, home, helper.absolutePos(new BlockPos(7, 1, 1)), true);
                });
        });
    }

    private record ArenaStart(ArenaControllerBlockEntity controller, ServerPlayer player, ArenaRun run) {
    }

    /** A one-player arena run on an empty arena spawner (as arenaOfflineAtRunEnd); the player stood at {@code home}. */
    private static ArenaStart startArena(GameTestHelper helper, BlockPos controllerRel, BlockPos spawnerRel, BlockPos home,
                                         String idPrefix) {
        ServerLevel level = helper.getLevel();
        ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
        ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", idPrefix + suffix());
        helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
        BlockPos spawnerPos = helper.absolutePos(spawnerRel);
        spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
        helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
        ServerPlayer player = survivalPlayer(helper, home);
        try {
            helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");
            helper.assertTrue(controller.getActiveRuns().size() == 1, "one run");
        } catch (RuntimeException e) {
            level.getServer().getPlayerList().remove(player);
            throw e;
        }
        return new ArenaStart(controller, player, controller.getActiveRuns().values().iterator().next());
    }

    // ── PendingRestoreStore ──────────────────────────────────────────────────

    /**
     * The store's own save: entries come back exactly (a replaced one as its newest value), a broken entry is skipped
     * without losing the rest, {@code take} uses an entry up. Then the live store: an entry for a player with no run
     * sends them there on login.
     */
    public static void pendingRestoreStore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        HolderLookup.Provider registries = level.registryAccess();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        PlayerReturnPoint replaced = new PlayerReturnPoint(level.dimension(), new Vec3(9.5, 70, 9.5), 0f, 0f,
            GameType.SURVIVAL, false);
        PlayerReturnPoint firstPoint = new PlayerReturnPoint(level.dimension(), new Vec3(1.5, 64.25, -2.75), 90f, -12.5f,
            GameType.ADVENTURE, true);
        PlayerReturnPoint secondPoint = new PlayerReturnPoint(Level.NETHER, new Vec3(-100.5, 40, 3.125), -45f, 30f,
            GameType.SURVIVAL, false);
        PendingRestoreStore store = new PendingRestoreStore();
        store.put(first, replaced);
        store.put(first, firstPoint);
        store.put(second, secondPoint);
        CompoundTag saved = store.save(new CompoundTag(), registries);

        PendingRestoreStore loaded = loadStore(helper, saved, registries);
        helper.assertTrue(firstPoint.equals(loaded.take(first)), "the replaced entry comes back as its newest value");
        helper.assertTrue(loaded.take(first) == null, "take uses the entry up");
        helper.assertTrue(secondPoint.equals(loaded.take(second)), "another dimension's entry comes back exactly");

        CompoundTag damaged = saved.copy();
        CompoundTag broken = new CompoundTag();
        broken.putUUID("uuid", UUID.randomUUID()); // no returnPoint
        damaged.getList("restores", Tag.TAG_COMPOUND).add(broken);
        PendingRestoreStore partial = loadStore(helper, damaged, registries);
        helper.assertTrue(secondPoint.equals(partial.take(second)), "a broken entry is skipped, the rest still loads");

        // The live store, read by the login handlers of every run system.
        UUID returning = UUID.randomUUID();
        BlockPos home = helper.absolutePos(new BlockPos(2, 1, 2));
        PendingRestoreStore.get(level.getServer()).put(returning,
            new PlayerReturnPoint(level.dimension(), Vec3.atBottomCenterOf(home), 0f, 0f, GameType.SURVIVAL, true));
        expectSentHome(helper, returning, home, helper.absolutePos(new BlockPos(6, 1, 6)), false);
    }

    private static PendingRestoreStore loadStore(GameTestHelper helper, CompoundTag tag, HolderLookup.Provider registries) {
        try {
            // The store's loader is private (only the world's data storage calls it); the test reads it the same way.
            var load = PendingRestoreStore.class.getDeclaredMethod("load", CompoundTag.class, HolderLookup.Provider.class);
            load.setAccessible(true);
            return (PendingRestoreStore) load.invoke(null, tag, registries);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("PendingRestoreStore.load not found", e);
        }
    }

    // ── setups ───────────────────────────────────────────────────────────────

    private record DungeonSetup(BlockPos controllerRel, BlockPos dbsPos, BlockPos home) {
        DungeonControllerBlockEntity controller(GameTestHelper helper) {
            return helper.getBlockEntity(controllerRel);
        }
    }

    /** The smallest dungeon that starts: a boss spawner with one room and one mob spawner (as dungeonPreparation). */
    private static DungeonSetup dungeonSetup(GameTestHelper helper) {
        BlockPos dbsRel = new BlockPos(1, 1, 1);
        BlockPos roomRel = new BlockPos(3, 1, 1);
        BlockPos spawnerRel = new BlockPos(3, 1, 3);
        BlockPos controllerRel = new BlockPos(6, 1, 6);
        helper.setBlock(dbsRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(roomRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(dbsRel);
        RoomControllerBlockEntity room = helper.getBlockEntity(roomRel);
        helper.assertTrue(dbs.addRoom(helper.absolutePos(roomRel)), "room linked");
        helper.assertTrue(room.toggleSpawner(helper.absolutePos(spawnerRel)), "spawner linked");
        dbs.setEntrancePosition(helper.absolutePos(new BlockPos(1, 1, 4)), helper.getLevel().dimension());
        return new DungeonSetup(controllerRel, helper.absolutePos(dbsRel), helper.absolutePos(new BlockPos(5, 1, 3)));
    }

    /** Starts a one-player dungeon run on {@code setup}; the player stood at {@code setup.home()} before it. */
    private static ServerPlayer startDungeon(GameTestHelper helper, DungeonSetup setup, DungeonControllerBlockEntity controller) {
        ServerLevel level = helper.getLevel();
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_restart_" + suffix());
        helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
        controller.addInstance(setup.dbsPos(), level.dimension());
        ServerPlayer player = survivalPlayer(helper, setup.home());
        try {
            helper.assertTrue(controller.createLobby(player).isPresent(), "lobby created");
            controller.toggleReady(player);
            // Game tests run with the start countdown off (ArenasLdGametests), so this launches at once.
            net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(player, controller);
            helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID()) != null
                && controller.getActiveRuns().containsKey(setup.dbsPos()), "the run starts");
            helper.assertTrue(!player.blockPosition().equals(setup.home()), "the player is in the dungeon");
        } catch (RuntimeException e) {
            level.getServer().getPlayerList().remove(player);
            throw e;
        }
        return player;
    }

    private record RaidSetup(BlockPos controllerRel, InstanceKey key, BlockPos home, ResourceLocation id) {
        RaidControllerBlockEntity controller(GameTestHelper helper) {
            return helper.getBlockEntity(controllerRel);
        }
    }

    private static RaidSetup raidSetup(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        return new RaidSetup(controllerRel, new InstanceKey(helper.getLevel().dimension(), helper.absolutePos(spawnerRel)),
            helper.absolutePos(new BlockPos(3, 1, 6)),
            ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_rgrace_" + suffix()));
    }

    /** Starts a one-player raid (an iron golem boss held still, as raidBossChunks); the player stood at home before. */
    private static ServerPlayer startRaid(GameTestHelper helper, RaidSetup setup, RaidControllerBlockEntity controller) {
        return startRaid(helper, setup, controller, false);
    }

    private static ServerPlayer startRaid(GameTestHelper helper, RaidSetup setup, RaidControllerBlockEntity controller,
                                          boolean hardcore) {
        ServerLevel level = helper.getLevel();
        BlockPos spawnerPos = setup.key().pos();
        RaidBossSpawnerBlockEntity spawner = (RaidBossSpawnerBlockEntity) blockEntity(level, spawnerPos);
        helper.assertTrue(ActivityRegistry.changeId(controller, setup.id().toString()) == null, "test id set");
        spawner.setMobId("minecraft:iron_golem");
        spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 2)), level.dimension());
        helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");
        ServerPlayer player = survivalPlayer(helper, setup.home());
        try {
            helper.assertTrue(controller.createLobby(player) && (!hardcore || controller.setLobbyModifier(player,
                net.ledok.arenas_ld.rewards.RunModifierCatalog.HARDCORE, true))
                && controller.toggleReady(player) && controller.startRaid(player), "the raid starts");
            RaidRun run = controller.getActiveRuns().get(setup.key());
            helper.assertTrue(run != null && run.bossUuid() != null, "the raid has a boss");
            Entity boss = level.getEntity(run.bossUuid());
            if (boss instanceof Mob mob) {
                mob.setNoAi(true); // a wandering boss only adds noise to a test about players
            }
        } catch (RuntimeException e) {
            level.getServer().getPlayerList().remove(player);
            throw e;
        }
        return player;
    }

    private static void endRaid(GameTestHelper helper, RaidSetup setup, RaidControllerBlockEntity controller) {
        MinecraftServer server = helper.getLevel().getServer();
        helper.assertTrue(ArenasApi.forceEnd(server, setup.id(), null) == null, "staff end the raid");
        helper.assertTrue(ArenasApi.forceEnd(server, setup.id(), null) == null, "and close it at once");
        helper.assertTrue(controller.getActiveRuns().isEmpty(), "no raid left");
    }

    private static BlockEntity blockEntity(ServerLevel level, BlockPos pos) {
        return Objects.requireNonNull(level.getBlockEntity(pos), () -> "no block entity at " + pos);
    }

    // ── shared ───────────────────────────────────────────────────────────────

    /**
     * {@code uuid} logs in at {@code joinAt}; the login handlers send them to {@code home} the next tick and the
     * store has nothing left for them. Ends the test.
     *
     * @param expectStored check first that the store holds their way home (taken and put back: it has no peek)
     */
    private static void expectSentHome(GameTestHelper helper, UUID uuid, BlockPos home, BlockPos joinAt, boolean expectStored) {
        MinecraftServer server = helper.getLevel().getServer();
        PendingRestoreStore store = PendingRestoreStore.get(server);
        if (expectStored) {
            PlayerReturnPoint stored = store.take(uuid);
            helper.assertTrue(stored != null && BlockPos.containing(stored.pos()).equals(home),
                "the way home is stored for their next login: " + stored);
            store.put(uuid, stored);
        }
        ServerPlayer back = survivalPlayer(helper, joinAt, uuid);
        whenTrue(helper, 40, () -> back.blockPosition().equals(home),
            () -> "sent home on login: " + back.blockPosition() + " vs " + home, () -> {
                try {
                    helper.assertTrue(store.take(uuid) == null, "the stored way home is used up");
                    helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid) == null, "in no run");
                } finally {
                    server.getPlayerList().remove(back);
                }
                helper.succeed();
            });
    }

    /**
     * Drops the player's connection the way a kick does: the channel closes and the connection handles the
     * disconnection, so the loader's disconnect event fires (every run system's listener runs) and the player leaves
     * the player list. Both loaders fire PLAYER_DISCONNECT from {@code PlayerList.remove} (Fabric since 4.62.2, by a
     * mixin), which this path runs.
     */
    private static void disconnect(ServerPlayer player) {
        player.connection.disconnect(Component.literal("gametest disconnect"));
    }

    /** A save and its reload's save must match; lists are compared without their order. */
    private static void assertSameSave(GameTestHelper helper, String what, CompoundTag first, CompoundTag second) {
        String diff = tagDiff(what, first, second);
        helper.assertTrue(diff == null, "the reloaded " + what + " controller saves the same tag; differs at " + diff);
    }

    private static String tagDiff(String path, Tag a, Tag b) {
        if (a instanceof CompoundTag ca && b instanceof CompoundTag cb) {
            if (!ca.getAllKeys().equals(cb.getAllKeys())) {
                return path + " (keys " + ca.getAllKeys() + " vs " + cb.getAllKeys() + ")";
            }
            for (String key : ca.getAllKeys()) {
                String diff = tagDiff(path + "." + key, ca.get(key), cb.get(key));
                if (diff != null) {
                    return diff;
                }
            }
            return null;
        }
        if (a instanceof ListTag la && b instanceof ListTag lb) {
            if (la.size() != lb.size()) {
                return path + " (" + la.size() + " vs " + lb.size() + " entries)";
            }
            List<Tag> unmatched = new ArrayList<>(lb);
            outer:
            for (int i = 0; i < la.size(); i++) {
                for (Iterator<Tag> it = unmatched.iterator(); it.hasNext(); ) {
                    if (tagDiff("", la.get(i), it.next()) == null) {
                        it.remove();
                        continue outer;
                    }
                }
                return path + "[" + i + "] (no match for " + la.get(i) + ")";
            }
            return null;
        }
        return Objects.equals(a, b) ? null : path + " (" + a + " vs " + b + ")";
    }

    /** A survival test player that mobs attack, kept alive by Resistance V and Regeneration (as in ApiGameTests). */
    private static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos at) {
        return survivalPlayer(helper, at, UUID.randomUUID());
    }

    private static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos at, UUID uuid) {
        ServerLevel level = helper.getLevel();
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(
            new com.mojang.authlib.GameProfile(uuid, "ald_gt_" + suffix()), false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        java.util.function.Consumer<ServerPlayer> accept = ACCEPT_PAYLOADS.get(helper);
        if (accept != null) {
            accept.accept(player);
        }
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
            net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE, 20 * 600, 4, false, false));
        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
            net.minecraft.world.effect.MobEffects.REGENERATION, 20 * 600, 4, false, false));
        return player;
    }

    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, String what, Runnable then) {
        whenTrue(helper, ticks, ready, () -> what, then);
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

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
