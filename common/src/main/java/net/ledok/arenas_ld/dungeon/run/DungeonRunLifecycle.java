package net.ledok.arenas_ld.dungeon.run;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.room.RunRoom;
import net.ledok.arenas_ld.dungeon.room.RoomEffectData;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.ledok.arenas_ld.util.DebugLog;
import net.ledok.arenas_ld.util.LobbyChatActions;
import net.ledok.arenas_ld.util.RunPartyTeams;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.ledok.arenas_ld.util.PlayerStatsStore;
import net.ledok.arenas_ld.util.RewardCommands;
import net.ledok.arenas_ld.util.RewardDelivery;
import net.ledok.arenas_ld.util.RunChunkTickets;
import net.ledok.arenas_ld.util.RunHudSync;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DungeonRunLifecycle {
    public static final String BUSY_REASON = net.ledok.busylib.BusyReasons.IN_DUNGEON;

    private DungeonRunLifecycle() {
    }

    public static void tick(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        if (run.phase() != DungeonPhase.DONE && world.dimension().equals(run.dbsDimension())
                && world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity pinned) {
            // 4.61.0 (audit M4): the run keeps its file dungeon (after a restart: the one built now) to the end.
            pinned.pinFileDungeon(run);
        }
        if (run.phase() != DungeonPhase.DONE && world.dimension().equals(run.dbsDimension())
                && !RunChunkTickets.isHeld(RunChunkTickets.owner(run.dbsDimension(), run.dbsPos()))) {
            // A run restored after a restart: tickets aren't saved, so take them again.
            holdChunksForRun(world, run.dbsPos());
            RunChunkTickets.markRestored(world.getServer(), RunChunkTickets.owner(run.dbsDimension(), run.dbsPos()));
        }
        net.ledok.arenas_ld.util.HomeChunks.tick(world.getServer(), run.returnPoints());
        switch (run.phase()) {
            case STARTING -> tickStarting(world, controller, run);
            case RUNNING -> tickRunning(world, controller, run);
            case CLOSING -> tickClosing(world, controller, run);
            case DONE -> {
                // Should be removed from controller already.
            }
        }
    }

    public static boolean testRoom(ServerPlayer player, ServerLevel world, DungeonControllerBlockEntity controller,
                                   BlockPos dbsPos, int roomNumber) {
        if (!player.hasPermissions(2) || BusyStateCompat.isBusy(player.getUUID())
            || net.ledok.arenas_ld.util.RunItemRestrictions.isPlayerInRun(player)
            || !controller.getInstances().contains(dbsPos)
            || !controller.getInstanceDimension(dbsPos).equals(world.dimension())
            || controller.holdsInstance(new net.ledok.arenas_ld.activity.InstanceKey(world.dimension(), dbsPos))
            || !(world.getBlockEntity(dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs)) return false;
        RoomSource source = RoomSource.of(world, dbs);
        if (roomNumber < 1 || roomNumber > source.rooms().size()) return false;
        BlockPos room = source.rooms().get(roomNumber - 1);
        RunRoom roomController = source.room(room);
        if (roomController == null || roomController.getRespawnPositions().isEmpty()) return false;
        DifficultyTier tier = controller.enabledTiers().stream().findFirst().orElse(DifficultyTier.NORMAL);
        return startRun(world, controller, dbsPos, List.of(player.getUUID()), tier, false,
            player.getScoreboardName(), List.of(), null, room) != null;
    }

    @Nullable
    public static DungeonRun startRun(
        ServerLevel world,
        DungeonControllerBlockEntity controller,
        BlockPos dbsPos,
        List<UUID> partyUuids,
        DifficultyTier tier,
        boolean hardcore,
        String ownerName,
        java.util.Collection<String> runModifiers,
        @Nullable net.ledok.arenas_ld.dungeon.lobby.Lobby lobby
    ) {
        return startRun(world, controller, dbsPos, partyUuids, tier, hardcore, ownerName, runModifiers, lobby, null);
    }

    private static @Nullable DungeonRun startRun(ServerLevel world, DungeonControllerBlockEntity controller,
                                                  BlockPos dbsPos, List<UUID> partyUuids, DifficultyTier tier,
                                                  boolean hardcore, String ownerName, java.util.Collection<String> runModifiers,
                                                  @Nullable net.ledok.arenas_ld.dungeon.lobby.Lobby lobby,
                                                  @Nullable BlockPos practiceRoom) {
        // The controller checked these a moment ago, so a refusal here is a race or a broken setup: say which.
        net.ledok.arenas_ld.activity.StartDiagnostics.Reason refused = null;
        if (controller.getActiveRuns().containsKey(dbsPos)) {
            refused = net.ledok.arenas_ld.activity.StartDiagnostics.Reason.RUN_ACTIVE;
        } else if (net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeldByOther(controller,
            new net.ledok.arenas_ld.activity.InstanceKey(world.dimension(), dbsPos))) {
            refused = net.ledok.arenas_ld.activity.StartDiagnostics.Reason.INSTANCE_HELD;
        } else if (controller.getInstanceCooldownTimers().containsKey(dbsPos)) {
            refused = net.ledok.arenas_ld.activity.StartDiagnostics.Reason.COOLDOWN;
        } else if (!(world.getBlockEntity(dbsPos) instanceof DungeonBossSpawnerBlockEntity)) {
            refused = net.ledok.arenas_ld.activity.StartDiagnostics.Reason.SPAWNER_MISSING;
        }
        if (refused != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(controller, lobby, partyUuids, true, refused);
            return null;
        }
        DungeonBossSpawnerBlockEntity dbs = (DungeonBossSpawnerBlockEntity) world.getBlockEntity(dbsPos);
        // 4.61.0 (audit M4): no run is on this instance (checked above), so a pin left by an earlier one goes and the
        // new run may take a newer file; it pins its own below.
        dbs.pinFileDungeon(null);

        // A dungeon with no rooms would count as cleared on its first tick and pay out in full.
        // Branching dungeons also need explicit Start/Final markers before a run may begin.
        RoomSource source = RoomSource.of(world, dbs);
        boolean branching = source.branching();
        // 4.63.0: a proximity file (not a practice room) walks its encounters by presence: no doors to check.
        net.ledok.arenas_ld.dungeon.file.FileDungeon proximityFile =
            practiceRoom == null ? ProximityProgression.proximityFile(source) : null;
        if (practiceRoom == null && (source.rooms().isEmpty() || branching)) {
            BlockPos startRoom = source.startRoom();
            BlockPos finalRoom = source.finalRoom();
            Component error = source.unavailable();
            if (error != null) {
                // a linked dungeon file that isn't loaded
            } else if (source.rooms().isEmpty()) {
                error = Component.translatable("message.arenas_ld.dungeon.no_rooms");
            } else if (startRoom == null || finalRoom == null) {
                error = Component.translatable("message.arenas_ld.dungeon.no_start_final_marker");
            } else if (source.room(startRoom) == null) {
                error = Component.translatable("message.arenas_ld.dungeon.start_room_no_entrance");
            } else if (proximityFile != null) {
                error = ProximityProgression.startError(world.getServer(), proximityFile);
            } else {
                // The way in: the start room needs at least one boundary door (a door no other
                // room shares) — that's the one opened armed at run start.
                BlockPos startRoomPos = startRoom;
                boolean hasBoundaryDoor = RoomGraph.build(world, source).doorsOf(startRoomPos).stream()
                    .anyMatch(door -> door.partnerOf(startRoomPos) == null);
                if (!hasBoundaryDoor) {
                    error = Component.translatable("message.arenas_ld.dungeon.start_room_no_entrance");
                }
            }
            if (error != null) {
                net.ledok.arenas_ld.activity.StartDiagnostics.record(controller, error);
                for (UUID uuid : partyUuids) {
                    ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
                    if (player != null) {
                        player.sendSystemMessage(error.copy().withStyle(ChatFormatting.RED));
                    }
                }
                return null;
            }
        }

        TierConfig tierConfig = controller.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
        DungeonRun run = new DungeonRun(tier, tierConfig, hardcore, dbsPos, world.dimension(), world.getGameTime(), ownerName);
        run.setRunModifiers(runModifiers);
        run.rewardTable().take(controller.activityId());
        run.setPractice(practiceRoom != null);
        // Audit L6: the mode is fixed now; a marker set or cleared mid-run doesn't switch it.
        run.setBranching(branching);
        // 4.63.0: the file's testNoPayout and proximity progression are fixed now, like the mode.
        run.setTestNoPayout(source instanceof RoomSource.File fileSource && fileSource.dungeon().file().testNoPayout());
        if (proximityFile != null) {
            run.setProximity(ProximityProgression.begin(run, proximityFile));
        }
        run.registerRestoredIndex();
        dbs.pinFileDungeon(run);
        if (lobby != null) {
            var stats = controller.runStats(run);
            var players = partyUuids.stream().map(world.getServer().getPlayerList()::getPlayer)
                .filter(java.util.Objects::nonNull).toList();
            if (!net.ledok.arenas_ld.util.RunRentals.beginRun(world.getServer(), stats, controller, lobby, players)) {
                // RunRentals told the party why; the status command still shows it.
                net.ledok.arenas_ld.activity.StartDiagnostics.record(controller,
                    Component.translatable("message.arenas_ld.start.refused.rental"));
                stats.discard(world.getServer());
                return null;
            }
        }

        ServerLevel targetLevel = world.getServer().getLevel(dbs.getEntranceDimension());
        if (targetLevel == null) {
            targetLevel = world;
        }

        // Audit L8: until the controller holds the run, a throw would leave the party registered and busy in a run
        // nothing ticks; it is undone instead (and rethrown: the lobby's launch reports the failed start).
        List<UUID> registered = new ArrayList<>();
        try {
            holdChunksForRun(world, dbsPos);

            for (UUID uuid : partyUuids) {
                ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
                if (player == null) continue;

                run.addParticipant(new RunParticipant(
                    uuid,
                    player.getGameProfile().getName(),
                    ParticipantStatus.ACTIVE,
                    world.getGameTime()
                ));
                run.setReturnPoint(uuid, PlayerReturnPoint.capture(player, true));
                // Everyone is online now; the snapshot pays an offline winner their perks later.
                net.ledok.arenas_ld.util.EndRewardPerks.snapshot(run.perkSnapshots(), uuid, net.ledok.arenas_ld.util.EndRewardPerks.Mode.DUNGEON);
                registered.add(uuid);
                ArenasLdMod.DUNGEON_MANAGER.registerParticipant(uuid, run);
                net.ledok.arenas_ld.util.RunLeftovers.enter(controller, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run), uuid);
                BusyStateCompat.setBusy(uuid, BUSY_REASON);
                addToPartyTeam(world, run, player);
                if (!run.paysNothing()) PlayerStatsStore.get(world.getServer()).recordRunStart(uuid, PlayerStatsStore.Mode.DUNGEON);
            }

            // Freeze the per-player HP multiplier at run start — players leaving mid-run don't weaken it.
            run.setPartyHealthMultiplier(controller.resolvePartyHealthMultiplier(run.participants().size()));

            for (BlockPos roomPos : source.rooms()) {
                RunRoom roomController = source.room(roomPos);
                if (roomController != null) {
                    roomController.reset(world);
                }
            }

            // Branching: the start room begins like any other — its boundary doors (spawn-side,
            // shared with no other room) open armed/orange; doors into neighbor rooms stay shut.
            if (!run.practice() && branching && source.startButton() && source.startRoom() != null) {
                // 4.59.0 START button: the way in stays closed until a party member presses START (tickStartButton).
                run.setStartButton(DungeonRun.START_WAITING);
            } else if (!run.practice() && branching && run.proximity() == null && source.startRoom() != null
                    && source.room(source.startRoom()) instanceof RunRoom startRoom) {
                BlockPos startRoomPos = source.startRoom();
                for (RoomGraph.Door door : RoomGraph.build(world, source).doorsOf(startRoomPos)) {
                    if (door.partnerOf(startRoomPos) == null) {
                        startRoom.setDoorGroupState(world, door.anchor(), false, true);
                    }
                }
            }

            // Register the run before moving anyone: if a teleport throws (e.g. vanilla
            // chunk-tracking corruption), the run must still exist and tick so it can be
            // forfeited normally and reconnect recovery works, instead of leaving players
            // registered to a run no controller knows about.
            controller.startRun(dbsPos, run);
        } catch (RuntimeException | Error e) {
            abortStart(world, controller, run, registered, e);
            throw e;
        }

        BlockPos entrance = dbs.getAbsoluteEntrancePos();
        if (practiceRoom != null && source.room(practiceRoom) instanceof RunRoom room) {
            targetLevel = world;
            entrance = room.getRespawnPositions().getFirst();
        }
        DebugLog.log("startRun: dbs={} in {} -> entrance={} in {}, party={}",
            dbsPos, world.dimension().location(), entrance, targetLevel.dimension().location(), partyUuids.size());
        List<ServerPlayer> arrived = new ArrayList<>();
        for (UUID uuid : partyUuids) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null) continue;
            arrived.add(player);
            try {
                DebugLog.log("startRun: teleporting {}", DebugLog.describe(player));
                net.ledok.arenas_ld.util.RunPlayerSafety.secure(player);
                player.setGameMode(GameType.ADVENTURE);
                player.teleportTo(targetLevel, entrance.getX() + 0.5, entrance.getY(), entrance.getZ() + 0.5, 0.0f, 0.0f);
                DebugLog.log("startRun: teleported {}", DebugLog.describe(player));
            } catch (Exception e) {
                ArenasLdMod.LOGGER.error("Failed to teleport {} into dungeon run at {}; relogging will pull them back into the run",
                    player.getGameProfile().getName(), dbsPos, e);
            }
        }

        net.ledok.arenas_ld.util.HomeChunks.keep(world.getServer(), run.returnPoints());
        // Their spell summons left here by an earlier run go; this run's own and real pets stay.
        net.ledok.arenas_ld.util.RunLeftovers.startSweep(net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run), arrived);
        if (practiceRoom != null && !arrived.isEmpty()) beginRoomEntry(world, run, practiceRoom, arrived.getFirst());
        if (!run.practice()) {
            // First runs only: the details key, /exit forfeits, the death penalty, hardcore.
            int penalty = run.dungeonTimerTicks() > 0 ? controller.getDeathTimePenaltyTicks() : 0;
            for (ServerPlayer player : arrived) {
                net.ledok.arenas_ld.util.RunBriefing.maybeSend(player, PlayerStatsStore.Mode.DUNGEON, penalty,
                    run.hardcoreEnabled(), net.ledok.arenas_ld.stats.RunDetails.runOf(player.getUUID()) != null);
            }
        }

        controller.syncAdminViewers();
        return run;
    }

    /**
     * Audit L8: undoes a start that threw before the controller held the run: the party is unregistered, no longer
     * busy and off the run team, the chunk tickets and the file pin go, the rentals are taken back. Nobody was moved
     * yet. Best effort: a second failure is added to the first, which the caller rethrows.
     */
    private static void abortStart(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                   List<UUID> registered, Throwable cause) {
        ArenasLdMod.LOGGER.error("Dungeon run at {} failed to start; undoing it for {} player(s)",
            run.dbsPos(), registered.size(), cause);
        try {
            var key = net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run);
            for (UUID uuid : registered) {
                ArenasLdMod.DUNGEON_MANAGER.unregisterParticipant(uuid);
                BusyStateCompat.clearBusy(uuid, BUSY_REASON);
                net.ledok.arenas_ld.util.RunLeftovers.left(world.getServer(), uuid, key);
            }
            teardownPartyTeam(world, run, Set.of());
            if (controller.getActiveRuns().get(run.dbsPos()) == run) {
                controller.removeRun(run.dbsPos());
            }
            releaseChunksForRun(world, run);
            if (world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs) {
                dbs.pinFileDungeon(null);
            }
            if (run.runStatsOrNull() != null) {
                net.ledok.arenas_ld.util.RunRentals.cancelRun(world.getServer(), run.runStatsOrNull());
                run.runStatsOrNull().discard(world.getServer());
            }
        } catch (RuntimeException e) {
            cause.addSuppressed(e);
        }
    }

    private static void tickStarting(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        run.setPhase(DungeonPhase.RUNNING);
    }

    private static void tickRunning(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        if (run.registerRestoredIndex()) {
            run.markDoorsToRestore();
            for (var entry : run.participants().entrySet()) {
                if (entry.getValue().status() != ParticipantStatus.REMOVED) {
                    ArenasLdMod.DUNGEON_MANAGER.registerParticipant(entry.getKey(), run);
                }
            }
            if (world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs) {
                RoomSource restored = RoomSource.of(world, dbs);
                for (BlockPos roomPos : restored.rooms()) {
                    if (restored.room(roomPos) instanceof RunRoom room) {
                        for (UUID mobUuid : room.getAliveMobs()) {
                            ArenasLdMod.DUNGEON_MANAGER.registerMob(mobUuid, run);
                        }
                    }
                }
            }
        }

        // Everyone has left the run for good (hardcore deaths / forfeits past grace). End it now
        // instead of letting the dungeon timer count down to zero with nobody inside.
        boolean anyRemaining = run.participants().values().stream()
            .anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (!anyRemaining) {
            handleLoss(world, controller, run, DungeonOutcome.LOSS_ABANDONED);
            return;
        }
        if (allOut(run)) { // only one-life runs put players out; that may have been switched off since (Prisms_LD failing)
            handleLoss(world, controller, run, DungeonOutcome.LOSS_WIPED);
            return;
        }

        run.setDungeonTimerTicks(run.dungeonTimerTicks() - 1);
        if (run.dungeonTimerTicks() <= 0) {
            handleLoss(world, controller, run, DungeonOutcome.LOSS_TIMEOUT);
            return;
        }

        if (!anyParticipantPresent(world, run)) {
            handleLoss(world, controller, run, DungeonOutcome.LOSS_ABANDONED);
            return;
        }

        BlockEntity dbsBe = world.getBlockEntity(run.dbsPos());
        if (!(dbsBe instanceof DungeonBossSpawnerBlockEntity dbs)) {
            handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED);
            return;
        }

        RunChunkTickets.Owner ticketOwner = RunChunkTickets.owner(run.dbsDimension(), run.dbsPos());
        if (!run.straysSwept() && RunChunkTickets.entitiesLoaded(world, ticketOwner)) {
            // Audit L1: mobs an earlier run on this instance left behind (lost track of: a broken room, a restart)
            // go once the instance's entities are loaded; this run's own carry its start tick and stay.
            run.markStraysSwept();
            Set<ChunkPos> chunks = new HashSet<>();
            for (RunChunkTickets.HeldChunk held : RunChunkTickets.held(ticketOwner)) {
                if (held.level().equals(world.dimension())) {
                    chunks.add(held.chunk());
                }
            }
            sweepStrayMobs(world, run.dbsDimension(), run.dbsPos(), run.startTick(), chunks);
        }

        if (run.proximity() != null) {
            // 4.63.0: encounters by presence (ProximityProgression), no doors.
            ProximityProgression.tick(world, controller, run, dbs);
            tickDownedPlayers(world, controller, run);
            tickDisconnectedPlayers(world, controller, run);
            return;
        }
        if (!run.practice() && ProximityProgression.proximityFile(RoomSource.of(world, dbs)) != null) {
            // 4.63.0: a door run whose file became a proximity file (a restart picked up a new file): it has no doors
            // to walk, so it ends instead of waiting for its timer.
            ArenasLdMod.LOGGER.warn("[proximity] run={} started with doors but its file is proximity now; ended",
                ProximityProgression.runId(run));
            handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED,
                Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.file_changed",
                    "This dungeon's file no longer uses proximity progression; the run ends without a win."));
            return;
        }
        if (run.practice() || run.branching(() -> isBranching(world, dbs))) {
            tickBranching(world, controller, run, dbs);
            tickDownedPlayers(world, controller, run);
            tickDisconnectedPlayers(world, controller, run);
            return;
        }

        RoomSource source = RoomSource.of(world, dbs);
        List<BlockPos> rooms = source.rooms();
        if (rooms.isEmpty()) {
            // Every room was unlinked mid-run: nothing was cleared, so this is no win.
            handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED);
            return;
        }
        if (run.currentRoomIndex() >= rooms.size()) {
            handleWin(world, controller, run);
            return;
        }

        BlockPos currentRoomPos = rooms.get(run.currentRoomIndex());
        RunRoom room = source.room(currentRoomPos);
        if (room == null) {
            // Audit L3: the room lost its controller mid-run. As in a branching run (finishRoom), it counts as cleared
            // with no reward, its doors open (the ones remembered for it), and the run goes on; downed players and
            // disconnect grace keep ticking.
            ArenasLdMod.LOGGER.warn("Dungeon run at {}: room {} ({} of {}) lost its controller; auto-clearing",
                run.dbsPos(), currentRoomPos, run.currentRoomIndex() + 1, rooms.size());
            for (BlockPos door : run.currentRoomDoors()) {
                RunRoom.applyDoor(world, currentRoomPos, door, false, false);
            }
            run.setCurrentRoomDoors(List.of());
            int next = run.currentRoomIndex() + 1;
            if (next >= rooms.size()) {
                logLastRoomMissing(controller, run, currentRoomPos);
                handleWin(world, controller, run);
                return;
            }
            run.setCurrentRoomIndex(next);
            if (next == rooms.size() - 1) bossRoomReached(world, run);
            tickDownedPlayers(world, controller, run);
            tickDisconnectedPlayers(world, controller, run);
            return;
        }
        if (run.currentRoomDoors().isEmpty() && !room.getDoorPositions().isEmpty()) {
            // Audit L3: remembered (and saved), so the room can still be opened if it loses its controller.
            run.setCurrentRoomDoors(room.getDoorPositions());
        }

        if (!room.isActivated()) {
            // A room that can never spawn a mob clears, so the run isn't stuck until its timer runs out.
            room.activateOrClearIfEmpty(world, run.resolvedTierConfig(), run.partyHealthMultiplier());
            addProtectTargetToPartyTeam(world, run, room);
            for (UUID uuid : room.getAliveMobs()) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
        } else {
            room.refreshAliveMobs(world, () -> RunChunkTickets.entitiesLoaded(world, RunChunkTickets.owner(run.dbsDimension(), run.dbsPos())));
            if (room.pollProtectTargetDied()) {
                handleLoss(world, controller, run, DungeonOutcome.LOSS_OBJECTIVE);
                return;
            }
            if (room.isReachZoneActive()) room.tickReachZone(world, activePlayers(world, run));
            for (UUID uuid : room.tickWaveProgression(world, run.resolvedTierConfig(), run.partyHealthMultiplier())) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
            if (room.isCleared()) {
                room.openDoor(world); // before the reward: if it fails, this tick runs again
                int next = run.currentRoomIndex() + 1;
                if (next < rooms.size()) run.setCurrentRoomIndex(next); // the room counts as done before it pays
                payRoom(world, controller, run, room);
                if (next >= rooms.size()) {
                    handleWin(world, controller, run);
                } else {
                    if (next == rooms.size() - 1) bossRoomReached(world, run);
                    run.setCurrentRoomDoors(List.of()); // the next room's are remembered when it first ticks
                    net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
                        null, null, net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 0.6f, 1.4f);
                }
            }
        }

        tickDownedPlayers(world, controller, run);
        tickDisconnectedPlayers(world, controller, run);
        updateDungeonTimeBossBar(world, run, room);
    }

    /** Branching mode iff the DBS has a Start or Final room marker set (doors are direction-free
     *  and can't tell the modes apart); legacy marker-less dungeons keep the index walk. */
    private static boolean isBranching(ServerLevel world, DungeonBossSpawnerBlockEntity dbs) {
        return RoomSource.of(world, dbs).branching();
    }

    private static final int ROOM_GRACE_TICKS = 60; // 3 s between lock-in and the first wave

    /**
     * Graph-based progression: EXPLORING (no current room; watch entrance doors) → PENDING
     * (party locked in, grace countdown, spawn telegraph) → ACTIVE (wave machine) → cleared:
     * open all doors and either win (final room) or return to EXPLORING.
     */
    private static void tickBranching(ServerLevel world, DungeonControllerBlockEntity controller,
                                      DungeonRun run, DungeonBossSpawnerBlockEntity dbs) {
        RoomSource source = RoomSource.of(world, dbs);
        followFileDungeon(world, run, source);
        if (run.takeDoorsToRestore() && !run.practice()) {
            restoreDoorStates(world, run, source);
        }
        BlockPos current = run.currentRoomPos();

        // ---- EXPLORING ----
        if (current == null && run.startButton() == DungeonRun.START_WAITING) {
            tickStartButton(world, run);
            return;
        }
        if (current == null) {
            Map<BlockPos, BlockPos> detection = run.entranceDetectionCache();
            if (detection == null) {
                RoomGraph graph = RoomGraph.build(world, source);
                detection = graph.buildEntranceDetectionMap(roomPos ->
                    source.room(roomPos) instanceof RunRoom room
                        && !room.isActivated() && !room.isCleared());
                run.setEntranceDetectionCache(detection);
            }
            // Touching an entrance door registers the player on that room (touching another
            // room's door later re-registers them) and marks them glowing so the rest of the
            // party can see who waits where; the room locks in once its configured share of
            // the online party is registered on it. A player who touches a door and turns back
            // stays registered — there is no room geometry to tell "inside" from "outside".
            Map<UUID, BlockPos> registrations = run.roomEntryRegistrations();
            Set<UUID> active = run.activeParticipantUuids();
            boolean changed = false;
            for (var it = registrations.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                if (!active.contains(entry.getKey())) {
                    setEntryGlow(world, entry.getKey(), false);
                    it.remove();
                    changed = true;
                }
            }
            int online = 0;
            for (UUID uuid : active) {
                ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
                if (player == null || player.level() != world) continue;
                online++;
                BlockPos hit = detection.get(player.blockPosition());
                if (hit == null) {
                    hit = detection.get(BlockPos.containing(player.getEyePosition()));
                }
                if (hit != null && !hit.equals(registrations.put(uuid, hit))) {
                    changed = true;
                    setEntryGlow(world, uuid, true);
                }
            }
            // Quotas are cheap but not free: re-evaluate on registration changes and on the
            // 1 s heartbeat (which catches quota shifts with no door touches — a logout, say).
            if (changed || run.entryEvalHeartbeat()) {
                evaluateRoomEntry(world, run, registrations, online);
            }
            if (RunHudSync.isSendTick(world)) {
                sendRunHud(world, run, exploreHudLabel(run, source), net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
            }
            return;
        }

        RunRoom room = source.room(current);
        if (room == null) {
            // Controller broken/removed mid-run: treat as cleared so the party isn't caged.
            ArenasLdMod.LOGGER.warn("Dungeon run at {}: current room {} lost its controller; auto-clearing",
                run.dbsPos(), current);
            finishRoom(world, controller, run, dbs, current, null);
            return;
        }
        if (run.currentRoomDoors().isEmpty()) {
            // 4.61.0 (audit M4): remembered (and saved), so the room can be opened even if it loses its controller.
            List<BlockPos> doors = room.getDoorPositions();
            if (!doors.isEmpty()) {
                run.setCurrentRoomDoors(doors);
            }
        }

        // ---- PENDING (grace countdown) ----
        if (run.pendingGraceTicks() > 0) {
            run.setPendingGraceTicks(run.pendingGraceTicks() - 1);
            if (run.pendingGraceTicks() == 0) {
                run.setPendingGraceTicks(-1);
                if (run.startButton() == DungeonRun.START_COUNTDOWN) {
                    // START pressed 3 s ago: the start room's way in opens now, with its first wave.
                    run.setStartButton(DungeonRun.START_NONE);
                    for (RoomGraph.Door door : RoomGraph.build(world, source).doorsOf(current)) {
                        if (door.partnerOf(current) == null) {
                            room.setDoorGroupState(world, door.anchor(), false, false);
                        }
                    }
                }
                room.activateOrAutoClear(world, run.resolvedTierConfig(), run.partyHealthMultiplier());
                addProtectTargetToPartyTeam(world, run, room);
                if (room.isCleared()) {
                    finishRoom(world, controller, run, dbs, current, room);
                    return;
                }
                for (UUID uuid : room.getAliveMobs()) {
                    ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
                }
                net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
                    Component.translatable("title.arenas_ld.dungeon.go").withStyle(ChatFormatting.RED), null,
                    net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.6f);
            } else {
                int graceSeconds = (run.pendingGraceTicks() + 19) / 20;
                if (RunHudSync.isSendTick(world)) sendRunHud(world, run, Component.translatable("hud.arenas_ld.dungeon.ready", graceSeconds),
                    net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
                return;
            }
        }

        // ---- ACTIVE (wave machine, mirrors the legacy activated branch) ----
        if (!room.isActivated() && !room.isCleared()) {
            // 4.61.0 (audit M3): the room went idle under the party (the Room Controller's Reset button mid-run, or
            // chunks saved at different moments before a crash): start it again as the grace end does, instead of
            // leaving the party behind closed doors until the dungeon timer runs out.
            ArenasLdMod.LOGGER.warn("Dungeon run at {}: current room {} is idle mid-run; activating it again",
                run.dbsPos(), current);
            room.activateOrAutoClear(world, run.resolvedTierConfig(), run.partyHealthMultiplier());
            addProtectTargetToPartyTeam(world, run, room);
            if (room.isCleared()) {
                finishRoom(world, controller, run, dbs, current, room);
                return;
            }
            for (UUID uuid : room.getAliveMobs()) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
        }
        room.refreshAliveMobs(world, () -> RunChunkTickets.entitiesLoaded(world, RunChunkTickets.owner(run.dbsDimension(), run.dbsPos())));
        if (room.pollProtectTargetDied()) {
            handleLoss(world, controller, run, DungeonOutcome.LOSS_OBJECTIVE);
            return;
        }
        if (room.isReachZoneActive()) room.tickReachZone(world, activePlayers(world, run));
        for (UUID uuid : room.tickWaveProgression(world, run.resolvedTierConfig(), run.partyHealthMultiplier())) {
            ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
        }
        if (room.pollWaveCountdownStarted()) {
            sendTelegraph(world, run, room.getUpcomingWaveSpawnPositions(world), ROOM_GRACE_TICKS);
        }
        if (room.isCleared()) {
            finishRoom(world, controller, run, dbs, current, room);
            return;
        }
        updateDungeonTimeBossBar(world, run, room);
    }

    // ---- START button (4.59.0, LeDok 2026-12-05) ----

    /** Prompt ids: {@code arenas_ld:dungeon_start/<instance>}. */
    private static final String START_PREFIX = "dungeon_start/";
    /**
     * Who was sent the chat fallback for which run (no click layer on their client); not saved, resent after a restart.
     * Audit L4: keyed by the run ({@link #startChatKey}), not only its instance, so the next run there sends it again;
     * an entry goes on the press, when the run ends, and when its player leaves the run or disconnects.
     */
    private static final Map<UUID, String> START_CHAT_SENT = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean startHandlerRegistered;

    /** Audit L4: one run (its instance and start tick), for {@link #START_CHAT_SENT}. */
    private static String startChatKey(DungeonRun run) {
        return run.dbsDimension().location() + "@" + run.dbsPos().asLong() + "@" + run.startTick();
    }

    /**
     * Audit L4: the run no longer waits for START for these players (it ended, or they left it): the button goes and
     * their chat-fallback mark too. A no-op for a run that isn't waiting for START.
     */
    private static void hideStartPrompt(MinecraftServer server, DungeonRun run, Iterable<UUID> players) {
        if (run.startButton() != DungeonRun.START_WAITING) {
            return;
        }
        var id = startPromptId(run);
        String key = startChatKey(run);
        for (UUID uuid : players) {
            START_CHAT_SENT.remove(uuid, key);
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player != null) {
                net.ledok.arenas_ld.util.RunPrompts.hide(player, id);
            }
        }
    }

    private static net.minecraft.resources.ResourceLocation startPromptId(DungeonRun run) {
        return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID,
            START_PREFIX + Long.toUnsignedString(run.dbsPos().asLong(), 36));
    }

    /**
     * While the run waits for START: once a second every active party member here sees the button (a client without
     * Eden's click layer gets one clickable chat line, {@code /arenasld start}), and the HUD says to press it.
     */
    static void tickStartButton(ServerLevel world, DungeonRun run) {
        if (!startHandlerRegistered) {
            startHandlerRegistered = true;
            net.ledok.arenas_ld.util.RunPrompts.handle(START_PREFIX, (player, id) -> pressStart(player));
        }
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        sendRunHud(world, run, net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("hud.arenas_ld.dungeon.press_start")),
            net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
        var prompt = net.ledok.arenas_ld.api.ArenasApi.Prompt.of(startPromptId(run),
            Component.translatable("prompt.arenas_ld.start.title"))
            .withSubtitle(Component.translatable("prompt.arenas_ld.start.subtitle"));
        String chatKey = startChatKey(run);
        for (UUID uuid : run.activeParticipantUuids()) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null || player.level() != world) {
                continue;
            }
            if (!net.ledok.arenas_ld.util.RunPrompts.show(player, prompt)
                    && !chatKey.equals(START_CHAT_SENT.put(uuid, chatKey))) {
                // Audit L20: with fallbacks, for a client older than the START keys (4.59.0).
                player.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.dungeon.start_chat",
                    Component.translatable("message.arenas_ld.dungeon.start_chat.button").withStyle(style -> style
                        .withColor(ChatFormatting.GREEN).withBold(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                            net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, "/arenasld start"))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent(
                            net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                            Component.translatable("prompt.arenas_ld.start.subtitle")))))));
            }
        }
    }

    /**
     * A party member pressed START (the button, or {@code /arenasld start}): the start room gets ready, as an auto start
     * does (the "Get ready" countdown and the spawn markers, 3 s), and its way in opens with the first wave. No
     * teleport, no lock-in. Returns false (telling the player why) when there is nothing to start.
     */
    public static boolean pressStart(ServerPlayer player) {
        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID());
        // Audit L4: only while the run is played; a run that ended waiting for START (on its exit timer) starts nothing.
        if (run == null || !stillPlaying(run) || run.outcome() != DungeonOutcome.IN_PROGRESS
                || run.startButton() != DungeonRun.START_WAITING || run.currentRoomPos() != null
                || !run.activeParticipantUuids().contains(player.getUUID())) {
            player.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.dungeon.start_nothing")
                .withStyle(ChatFormatting.GRAY)));
            return false;
        }
        ServerLevel world = player.server.getLevel(run.dbsDimension());
        if (world == null || !(world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return false;
        }
        if (run.proximity() != null) {
            // 4.63.0: no way in to open and nothing spawns now: the encounters start by presence from here on.
            var promptId = startPromptId(run);
            for (UUID uuid : run.participants().keySet()) {
                START_CHAT_SENT.remove(uuid);
                ServerPlayer member = world.getServer().getPlayerList().getPlayer(uuid);
                if (member != null) {
                    net.ledok.arenas_ld.util.RunPrompts.hide(member, promptId);
                    member.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable(
                        "message.arenas_ld.dungeon.start_pressed", player.getDisplayName()).withStyle(ChatFormatting.GOLD)));
                }
            }
            run.setStartButton(DungeonRun.START_NONE);
            ProximityProgression.log(run, run.dbsPos(), world.getGameTime(), run.proximity().current(), "start_waiting",
                ProximityProgression.state(run.proximity()), "start_pressed", 0, "-", 0, 0);
            net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(), null, null,
                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
            return true;
        }
        RoomSource source = RoomSource.of(world, dbs);
        BlockPos start = source.startRoom();
        if (start == null || !(source.room(start) instanceof RunRoom startRoom)) {
            return false;
        }
        run.setStartButton(DungeonRun.START_COUNTDOWN);
        run.setCurrentRoomPos(start);
        run.setPendingGraceTicks(ROOM_GRACE_TICKS);
        run.invalidateEntranceDetectionCache();
        var id = startPromptId(run);
        for (UUID uuid : run.participants().keySet()) {
            START_CHAT_SENT.remove(uuid);
            ServerPlayer member = world.getServer().getPlayerList().getPlayer(uuid);
            if (member != null) {
                net.ledok.arenas_ld.util.RunPrompts.hide(member, id);
                member.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.dungeon.start_pressed",
                    player.getDisplayName()).withStyle(ChatFormatting.GOLD)));
            }
        }
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.dungeon.get_ready").withStyle(ChatFormatting.YELLOW), null,
            net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
        sendTelegraph(world, run, startRoom.getFirstWaveSpawnPositions(world), ROOM_GRACE_TICKS);
        return true;
    }

    /**
     * The party reached the Final room (a room is entered once per run): every player still in the run gets their relic
     * charges back, wherever they are, also downed ones ({@code RescueCompat}); who is offline gets them on their return.
     */
    static void bossRoomReached(ServerLevel world, DungeonRun run) {
        if (run.practice() || !net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().relic_refill_boss_room) return;
        for (RunParticipant participant : run.participants().values()) {
            if (participant.status() == ParticipantStatus.REMOVED) continue;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(participant.playerUuid());
            if (player != null) {
                net.ledok.arenas_ld.util.RescueCompat.refillRelics(player);
            } else {
                run.missRelicRefill(participant.playerUuid());
            }
        }
    }

    /** Locks the party into the entered room and starts the grace countdown. */
    private static void beginRoomEntry(ServerLevel world, DungeonRun run, BlockPos roomPos, ServerPlayer enterer) {
        RunRoom room = roomOf(world, run, roomPos);
        if (room == null) {
            return;
        }
        run.setCurrentRoomPos(roomPos);
        run.setPendingGraceTicks(ROOM_GRACE_TICKS);
        run.invalidateEntranceDetectionCache();
        if (world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs
                && roomPos.equals(RoomSource.of(world, dbs).finalRoom())) {
            bossRoomReached(world, run);
        }
        // Lock-in. A door shared with a cleared neighbor closes behind the party — intended.
        room.closeAllDoors(world);

        // A lingering loot popup (a bonus room's reward, say) leaves the screen now: the next
        // fight is starting and the popup's long hold exists for the calm between rooms.
        for (UUID uuid : run.participants().keySet()) {
            ServerPlayer participant = world.getServer().getPlayerList().getPlayer(uuid);
            if (participant != null) {
                net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(
                    participant, net.ledok.arenas_ld.packet.LootHudClearPayload.INSTANCE);
            }
        }

        // Rooms can be entered from any side: each player teleports to the respawn point
        // nearest their own position, so a party split across two doors enters on both sides.
        boolean hasRespawns = !room.getRespawnPositions().isEmpty();
        for (UUID uuid : run.activeParticipantUuids()) {
            boolean isEnterer = uuid.equals(enterer.getUUID());
            if (isEnterer && !hasRespawns) {
                continue; // no respawn point: the enterer stays put, others gather on them
            }
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null) continue;
            BlockPos respawn = hasRespawns ? room.closestRespawnPos(player.blockPosition()) : null;
            if (respawn != null) {
                player.teleportTo(world, respawn.getX() + 0.5, respawn.getY(), respawn.getZ() + 0.5,
                    player.getYRot(), player.getXRot());
            } else if (!isEnterer) {
                player.teleportTo(world, enterer.getX(), enterer.getY(), enterer.getZ(),
                    player.getYRot(), player.getXRot());
            }
        }

        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.dungeon.get_ready").withStyle(ChatFormatting.YELLOW), null,
            net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
        sendTelegraph(world, run, room.getFirstWaveSpawnPositions(world), ROOM_GRACE_TICKS);
    }

    /** The last room lost its Room Controller: still a win (LeDok 2026-12-24, audit L3), but an error for the builders. */
    private static void logLastRoomMissing(DungeonControllerBlockEntity controller, DungeonRun run, BlockPos roomPos) {
        ArenasLdMod.LOGGER.error("Dungeon {} (instance at {} in {}): the last room at {} has no Room Controller any more; the "
            + "run is won without its fight. Put the Room Controller back, or unlink the room", controller.activityId(),
            run.dbsPos().toShortString(), run.dbsDimension().location(), roomPos.toShortString());
    }

    /** Room cleared (or unrecoverable): grant reward, unlock, and advance — win if it was the final room. */
    private static void finishRoom(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                   DungeonBossSpawnerBlockEntity dbs, BlockPos roomPos,
                                   @Nullable RunRoom room) {
        if (run.practice()) {
            run.setOutcome(DungeonOutcome.WIN);
            broadcastToParty(world, run, Component.translatableWithFallback("message.arenas_ld.instance.test_complete",
                "Test room completed."), null);
            finalize(world, controller, run);
            return;
        }
        if (room != null) {
            openClearedRoomDoors(world, dbs, roomPos, room);
        } else {
            openLostRoomDoors(world, run, dbs, roomPos);
        }
        run.addClearedRoom(roomPos);
        run.setCurrentRoomPos(null);
        run.setPendingGraceTicks(-1);
        run.invalidateEntranceDetectionCache();
        if (room != null) payRoom(world, controller, run, room); // after the room counts as done
        if (roomPos.equals(RoomSource.of(world, dbs).finalRoom())) {
            if (room == null) logLastRoomMissing(controller, run, roomPos);
            handleWin(world, controller, run);
            return;
        }
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            null, null, net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 0.6f, 1.4f);
        if (room != null) {
            autoStartNext(world, run, dbs, roomPos, room);
        }
    }

    /**
     * Auto start (4.50.0, LeDok 2026-12-05, for linear dungeons): when the cleared room has exactly one uncleared
     * neighbor and that room has {@link net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig#autoStart}, the doors
     * between them open fully and that room starts at once — no door to cross, no lock-in, no teleport; the usual 3 s
     * "Get ready" countdown and spawn markers, then its first wave. Cleared rooms stay open behind the party, so it can
     * fall back while mobs are alive. At a branch (two or more uncleared neighbors) nothing starts: the doors stay armed.
     *
     * @return whether a room was started
     */
    public static boolean autoStartNext(ServerLevel world, DungeonRun run, DungeonBossSpawnerBlockEntity dbs,
                                 BlockPos clearedPos, RunRoom cleared) {
        RoomSource source = RoomSource.of(world, dbs);
        BlockPos next = null;
        List<RoomGraph.Door> between = new ArrayList<>();
        for (RoomGraph.Door door : RoomGraph.build(world, source).doorsOf(clearedPos)) {
            BlockPos partner = door.partnerOf(clearedPos);
            if (partner == null || !(source.room(partner) instanceof RunRoom other)
                    || other.isCleared() || other.isActivated()) {
                continue;
            }
            if (next != null && !next.equals(partner)) {
                return false; // a branch: the party picks a side through the armed doors
            }
            next = partner;
            between.add(door);
        }
        if (next == null || !(source.room(next) instanceof RunRoom nextRoom)
                || !nextRoom.getObjective().autoStart()) {
            return false;
        }
        for (RoomGraph.Door door : between) {
            cleared.setDoorGroupState(world, door.anchor(), false, false);
        }
        clearEntryRegistrations(world, run);
        run.setCurrentRoomPos(next);
        run.setPendingGraceTicks(ROOM_GRACE_TICKS);
        run.invalidateEntranceDetectionCache();
        if (next.equals(source.finalRoom())) bossRoomReached(world, run);
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.dungeon.get_ready").withStyle(ChatFormatting.YELLOW), null,
            net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
        sendTelegraph(world, run, nextRoom.getFirstWaveSpawnPositions(world), ROOM_GRACE_TICKS);
        return true;
    }

    /**
     * Graph-aware door states when a room clears: a door whose partner room is already cleared
     * (or absent — spawn-side/dead-end) opens fully invisible; a door to a still-pending partner
     * opens ARMED (orange) — passable, and crossing it activates that room. This also retints the
     * shared door of a previously-cleared neighbor from armed to fully open.
     */
    private static void openClearedRoomDoors(ServerLevel world, DungeonBossSpawnerBlockEntity dbs,
                                             BlockPos roomPos, RunRoom room) {
        RoomSource source = RoomSource.of(world, dbs);
        for (RoomGraph.Door door : RoomGraph.build(world, source).doorsOf(roomPos)) {
            BlockPos partnerPos = door.partnerOf(roomPos);
            boolean partnerPending = partnerPos != null
                && source.room(partnerPos) instanceof RunRoom partner
                && !partner.isCleared();
            room.setDoorGroupState(world, door.anchor(), false, partnerPending);
        }
    }

    /**
     * 4.61.0 (audit M4): the doors of a room that lost its controller (or its file room) open as a cleared room's do:
     * armed toward a room still to clear, else fully open. The room isn't in the door graph any more, so its doors
     * are the ones the run remembered for it (saved with the run).
     */
    private static void openLostRoomDoors(ServerLevel world, DungeonRun run, DungeonBossSpawnerBlockEntity dbs,
                                          BlockPos roomPos) {
        List<BlockPos> doors = roomPos.equals(run.currentRoomPos()) ? run.currentRoomDoors() : List.of();
        if (doors.isEmpty()) {
            ArenasLdMod.LOGGER.warn("Dungeon run at {}: no doors known for lost room {}; none opened",
                run.dbsPos(), roomPos);
            return;
        }
        RoomSource source = RoomSource.of(world, dbs);
        Map<BlockPos, RoomGraph.Door> byAnchor = new HashMap<>();
        for (RoomGraph.Door door : RoomGraph.build(world, source).doors()) {
            byAnchor.put(door.anchor(), door);
        }
        for (BlockPos doorPos : doors) {
            RoomGraph.Door door = byAnchor.get(RoomGraph.canonicalAnchor(RoomGraph.expandDoorGroup(world, doorPos)));
            boolean partnerPending = false;
            if (door != null) {
                for (BlockPos other : door.rooms()) {
                    if (!other.equals(roomPos) && source.room(other) instanceof RunRoom partner && !partner.isCleared()) {
                        partnerPending = true;
                    }
                }
            }
            RunRoom.applyDoor(world, roomPos, doorPos, false, partnerPending);
        }
    }

    /**
     * 4.61.0 (audit M4): a file run follows the file dungeon instance its boss spawner gives it. When that changes
     * (the first tick, after a restart, or a rebuild), the run's room positions move to where their room keys are
     * now, and the entrance detection cache and door registrations go (they hold positions of the old instance).
     */
    private static void followFileDungeon(ServerLevel world, DungeonRun run, RoomSource source) {
        if (!(source instanceof RoomSource.File file) || run.usesRoomKeysOf(file.dungeon())) {
            return;
        }
        Map<BlockPos, String> keys = new HashMap<>();
        for (BlockPos pos : file.dungeon().roomPositions()) {
            net.ledok.arenas_ld.dungeon.file.FileRoom room = file.dungeon().room(pos);
            if (room != null) {
                keys.put(pos, room.key());
            }
        }
        BlockPos before = run.currentRoomPos();
        if (run.followRoomKeys(file.dungeon(), keys)) {
            clearEntryRegistrations(world, run);
            if (!java.util.Objects.equals(before, run.currentRoomPos())) {
                DebugLog.log("file dungeon at {}: current room moved {} -> {}", run.dbsPos(), before, run.currentRoomPos());
            }
        }
    }

    /**
     * 4.61.0 (audit M3): after a restore, the doors as the run state says, since the door blocks and the run may have
     * been saved at different moments: every cleared room's doors open (as when it cleared), then the room the party
     * is locked into closes. A room with auto start may have started without a lock-in (open behind the party), and
     * the start room under START is never locked, so their doors are left alone.
     */
    private static void restoreDoorStates(ServerLevel world, DungeonRun run, RoomSource source) {
        if (!run.branching(source::branching)) {
            return;
        }
        RoomGraph graph = null;
        for (BlockPos clearedPos : run.clearedRooms()) {
            if (!(source.room(clearedPos) instanceof RunRoom cleared)) {
                continue;
            }
            if (graph == null) {
                graph = RoomGraph.build(world, source);
            }
            for (RoomGraph.Door door : graph.doorsOf(clearedPos)) {
                BlockPos partnerPos = door.partnerOf(clearedPos);
                boolean partnerPending = partnerPos != null
                    && source.room(partnerPos) instanceof RunRoom partner
                    && !partner.isCleared();
                cleared.setDoorGroupState(world, door.anchor(), false, partnerPending);
            }
        }
        BlockPos current = run.currentRoomPos();
        if (current != null && run.startButton() == DungeonRun.START_NONE
                && source.room(current) instanceof RunRoom room && !room.isCleared()
                && !room.getObjective().autoStart()) {
            room.closeAllDoors(world);
        }
        DebugLog.log("restore: door states re-applied for dbs {} ({} cleared rooms, current {})",
            run.dbsPos(), run.clearedRooms().size(), current);
    }

    /**
     * Re-evaluates per-room entry quotas: locks in a room that reached its configured share of
     * the online party (each room's own {@code entryPercent}, rounded up, at least 1) and
     * otherwise caches the fullest room's numbers for the HUD's "Waiting players x/y" line.
     */
    private static void evaluateRoomEntry(ServerLevel world, DungeonRun run,
                                          Map<UUID, BlockPos> registrations, int online) {
        Map<BlockPos, Integer> counts = new HashMap<>();
        for (BlockPos roomPos : registrations.values()) {
            counts.merge(roomPos, 1, Integer::sum);
        }
        int bestCount = 0;
        int bestRequired = 1;
        for (Map.Entry<BlockPos, Integer> entry : counts.entrySet()) {
            int percent = roomOf(world, run, entry.getKey()) instanceof RunRoom room
                ? room.getObjective().clampedEntryPercent()
                : net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig.DEFAULT_ENTRY_PERCENT;
            int required = Math.max(1, (int) Math.ceil(online * percent / 100.0));
            if (entry.getValue() >= required) {
                ServerPlayer enterer = pickEnterer(world, registrations, entry.getKey());
                if (enterer != null) {
                    clearEntryRegistrations(world, run);
                    beginRoomEntry(world, run, entry.getKey(), enterer);
                    return;
                }
            }
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                bestRequired = required;
            }
        }
        run.setEntryWaiting(bestCount, bestRequired);
    }

    /** Clears all door registrations and the waiting HUD numbers, removing each player's glow. */
    private static void clearEntryRegistrations(ServerLevel world, DungeonRun run) {
        for (UUID uuid : run.roomEntryRegistrations().keySet()) {
            setEntryGlow(world, uuid, false);
        }
        run.roomEntryRegistrations().clear();
        run.setEntryWaiting(0, 1);
    }

    /** The waiting-at-a-door glow: outline only, no particles, gone once the room locks in. */
    private static void setEntryGlow(ServerLevel world, UUID uuid, boolean on) {
        ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
        if (player == null) {
            return;
        }
        if (on) {
            if (!player.hasEffect(net.minecraft.world.effect.MobEffects.GLOWING)) {
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.GLOWING,
                    net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION, 0, false, false));
            }
        } else {
            player.removeEffect(net.minecraft.world.effect.MobEffects.GLOWING);
        }
    }

    /**
     * Audit L5: a player back in the run who isn't registered at a door loses a door glow they still have (it was set
     * before they left, and the save kept it). Only that glow: infinite and hidden, as {@link #setEntryGlow} gives it.
     */
    private static void clearStaleEntryGlow(ServerPlayer player, DungeonRun run) {
        if (run.roomEntryRegistrations().containsKey(player.getUUID())) {
            return;
        }
        MobEffectInstance glow = player.getEffect(net.minecraft.world.effect.MobEffects.GLOWING);
        if (glow != null && glow.isInfiniteDuration() && !glow.isVisible()) {
            player.removeEffect(net.minecraft.world.effect.MobEffects.GLOWING);
        }
    }

    /** The registered player to anchor the room entry on — the gather point when the room has
     *  no respawn points. Null only if every player registered on the room is offline. */
    @Nullable
    private static ServerPlayer pickEnterer(ServerLevel world, Map<UUID, BlockPos> registrations,
                                            BlockPos roomPos) {
        for (Map.Entry<UUID, BlockPos> entry : registrations.entrySet()) {
            if (!roomPos.equals(entry.getValue())) continue;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null && player.level() == world) {
                return player;
            }
        }
        return null;
    }

    private static Component exploreHudLabel(DungeonRun run, RoomSource source) {
        Component base = Component.translatable("hud.arenas_ld.dungeon.explore",
            run.clearedRooms().size(), source.rooms().size());
        if (run.entryWaitingRequired() > 1 && run.entryWaitingCount() > 0) {
            return base.copy().append(" · ").append(Component.translatable(
                "hud.arenas_ld.dungeon.waiting", run.entryWaitingCount(), run.entryWaitingRequired()));
        }
        return base;
    }

    /**
     * Puts a freshly spawned PROTECT target on the run's no-friendly-fire party team, so players
     * can't damage the mob they're defending. No-op when the room has no live target.
     */
    private static void addProtectTargetToPartyTeam(ServerLevel world, DungeonRun run, RunRoom room) {
        UUID targetUuid = room.getProtectTargetUuid();
        if (targetUuid == null) {
            return;
        }
        Entity target = world.getEntity(targetUuid);
        PlayerTeam team = world.getScoreboard().getPlayerTeam(teamNameFor(run));
        if (target != null && team != null) {
            world.getScoreboard().addPlayerToTeam(target.getStringUUID(), team);
        }
    }

    /** The run's current room controller (branching current room or legacy index), or {@code null}. */
    @Nullable
    private static RunRoom activeRoomController(ServerLevel world, DungeonBossSpawnerBlockEntity dbs, DungeonRun run) {
        RoomSource source = RoomSource.of(world, dbs);
        if (run.proximity() != null) {
            return ProximityProgression.currentRoom(source, run.proximity()); // 4.63.0: the current encounter
        }
        BlockPos roomPos = run.currentRoomPos();
        if (roomPos == null) {
            List<BlockPos> rooms = source.rooms();
            int index = run.currentRoomIndex();
            if (index < 0 || index >= rooms.size()) {
                return null;
            }
            roomPos = rooms.get(index);
        }
        return source.room(roomPos);
    }

    /** The room at {@code pos} of the run's dungeon, or null (no boss spawner, no such room). */
    @Nullable
    private static RunRoom roomOf(ServerLevel world, DungeonRun run, BlockPos pos) {
        return world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs
            ? RoomSource.of(world, dbs).room(pos) : null;
    }

    /** Protect target HP% of the run's active room, or -1 when it has no live protect target. */
    private static int activeProtectTargetPercent(ServerLevel world, DungeonRun run) {
        BlockEntity dbsBe = world.getBlockEntity(run.dbsPos());
        if (!(dbsBe instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return -1;
        }
        RunRoom room = activeRoomController(world, dbs, run);
        return room != null ? room.getProtectTargetHealthPercent(world) : -1;
    }

    /** Sends the spawn-telegraph highlight to every non-removed online participant. */
    static void sendTelegraph(ServerLevel world, DungeonRun run, List<BlockPos> positions, int ticks) {
        if (positions.isEmpty()) {
            return;
        }
        net.ledok.arenas_ld.dungeon.packet.SpawnTelegraphPayload payload =
            new net.ledok.arenas_ld.dungeon.packet.SpawnTelegraphPayload(positions, ticks);
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() == ParticipantStatus.REMOVED) continue;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null) {
                net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(player, payload);
            }
        }
    }

    /** 4.61.0 (audit M5): the longest the end of the close timer waits for the run's entities to load, in ticks. */
    private static final int FINALIZE_ENTITY_WAIT_TICKS = 200;

    private static void tickClosing(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        if (run.closeTimerTicks() > 0) {
            run.setCloseTimerTicks(run.closeTimerTicks() - 1);
            updateCloseTimerBossBar(world, run);
        }
        if (run.closeTimerTicks() <= 0) {
            // 4.61.0 (audit M5): the finalize despawns the rooms' mobs by UUID; one still on disk (a run restored on
            // its exit timer, right after a restart) would be missed and stay in the world, so wait for the entities
            // to load, at most FINALIZE_ENTITY_WAIT_TICKS.
            if (!RunChunkTickets.entitiesLoaded(world, RunChunkTickets.owner(run.dbsDimension(), run.dbsPos()))
                    && run.waitBeforeFinalize(FINALIZE_ENTITY_WAIT_TICKS)) {
                return;
            }
            finalize(world, controller, run);
        }
    }

    static void handleWin(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        if (!stillPlaying(run)) {
            return; // already won or lost: never pay or report twice
        }
        hideStartPrompt(world.getServer(), run, run.participants().keySet()); // audit L4
        long runDurationTicks = world.getGameTime() - run.startTick();
        int runDurationSeconds = (int) (runDurationTicks / 20);
        // The shared completion payout (also the raid's); the leaderboard is the dungeon's own step,
        // for each online winner before their delivery.
        // Every step on its own (audit 2027-01-02, H1): whatever fails, the run reaches its exit timer below.
        net.ledok.arenas_ld.rewards.CompletionPayout.Win win = completionWin(world, controller, run);
        // Each online winner's place on this tier's board, appended to their own win line below.
        java.util.Map<UUID, net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement> placements = new java.util.HashMap<>();
        net.ledok.arenas_ld.util.Payouts.step("The dungeon's completion reward", () ->
            net.ledok.arenas_ld.rewards.CompletionPayout.payWinners(win, run.lootEligibleUuids(), player ->
                placements.put(player.getUUID(), controller.addLeaderboardEntry(
                    run.tier(),
                    new LeaderboardEntry(player.getGameProfile().getName(), runDurationSeconds, System.currentTimeMillis())
                ))));

        net.ledok.arenas_ld.util.Payouts.step("Clearing the dungeon's effects", () -> clearRunEffects(world, run));
        // After the effect wipe, so a command may hand out a buff. Offline winners get their
        // per-player commands on their next join.
        net.ledok.arenas_ld.util.Payouts.step("The dungeon's reward commands", () ->
            net.ledok.arenas_ld.rewards.CompletionPayout.runCommands(win, run.lootEligibleUuids()));

        net.ledok.arenas_ld.util.Payouts.step("The dungeon's win message", () -> {
            for (UUID uuid : run.participants().keySet()) {
                ServerPlayer participant = world.getServer().getPlayerList().getPlayer(uuid);
                if (participant != null) {
                    net.minecraft.network.chat.MutableComponent line =
                        Component.translatable("message.arenas_ld.dungeon.win", runDurationSeconds);
                    net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement placement = placements.get(uuid);
                    net.minecraft.network.chat.MutableComponent rank = placement == null ? null : controller.finalPlacement(
                        run.tier(), participant.getGameProfile().getName(), placement).describe(run.tier());
                    if (rank != null) {
                        line.append(" ").append(rank);
                    }
                    participant.sendSystemMessage(line);
                }
            }
        });
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.victory").withStyle(ChatFormatting.GREEN), null,
            net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);

        run.setOutcome(DungeonOutcome.WIN);
        run.setPhase(DungeonPhase.CLOSING);
        net.ledok.arenas_ld.util.RescueCompat.standUp(world.getServer(), run.participants().keySet());
        int closeTicks = controller.getCloseTimerSeconds() * 20;
        run.setInitialCloseTimerTicks(closeTicks);
        run.setCloseTimerTicks(closeTicks);
        // Swap the run timer for the close countdown right away, not on the next second tick.
        RunHudSync.send(world, hudTargets(run), closeHudPayload(run));
        sendExitPrompt(world, run);
        fireRunResult(world, controller, run, net.ledok.arenas_ld.api.ArenasApi.Outcome.WIN);
    }

    /** Reports the finished run to {@code ArenasApi} run listeners. */
    private static void fireRunResult(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                      net.ledok.arenas_ld.api.ArenasApi.Outcome outcome) {
        if (run.paysNothing()) return; // 4.63.0: a testNoPayout run reports to no hook either
        net.ledok.arenas_ld.activity.RunEvents.fire(controller, run.tier(), outcome,
            run.startTick(), world.getGameTime(), 0,
            run.participants());
    }

    /** This run's win, as the shared completion payout reads it. */
    static net.ledok.arenas_ld.rewards.CompletionPayout.Win completionWin(ServerLevel world,
                                                                        DungeonControllerBlockEntity controller,
                                                                        DungeonRun run) {
        // The controller's own base rolls when it has them, else the global completion_loot_rolls.
        return new net.ledok.arenas_ld.rewards.CompletionPayout.Win(world,
            net.ledok.arenas_ld.rewards.CompletionPayout.Mode.DUNGEON, controller.activityId(), run.tier(),
            run.hardcoreEnabled(), run.runModifiers(), net.ledok.arenas_ld.util.RunSettings.of(controller).lootRolls(),
            run.resolvedTierConfig().rewards(), run.perkSnapshots(), run.runStatsOrNull(), Vec3.atCenterOf(run.dbsPos()),
            run.paysNothing(), run.rewardTable().get(controller.activityId()), run.startPartySize(),
            run.finishPartySize());
    }

    /**
     * Whether the run is still being played. Winning and losing both move it on to CLOSING (or
     * DONE), so a second win or loss on the same run is refused.
     */
    public static boolean stillPlaying(DungeonRun run) {
        return run.phase() == DungeonPhase.STARTING || run.phase() == DungeonPhase.RUNNING;
    }

    /**
     * Staff ends one run ({@code ArenasApi.forceEnd}). A run still being played takes the loss path
     * as {@link DungeonOutcome#ENDED_BY_STAFF}: no rewards, {@code Outcome.FORCED} reported once,
     * boss room mobs gone, then the usual exit timer ({@code /exit} works). A run already on its
     * exit timer, or stuck in a phase it can't leave (a corrupt save), is closed now: players go
     * home, its result stays, nothing is reported or paid again.
     *
     * @return whether the run was ended or closed
     */
    public static boolean forceEnd(MinecraftServer server, DungeonControllerBlockEntity controller, DungeonRun run) {
        if (controller.getActiveRuns().get(run.dbsPos()) != run) {
            return false; // finalized already
        }
        // The same level the controller ticks the run in.
        ServerLevel world = server.getLevel(run.dbsDimension());
        if (world == null && controller.getLevel() instanceof ServerLevel own) {
            world = own;
        }
        if (world == null) {
            return false;
        }
        if (stillPlaying(run) && run.outcome() == DungeonOutcome.IN_PROGRESS) {
            handleLoss(world, controller, run, DungeonOutcome.ENDED_BY_STAFF);
        } else {
            finalize(world, controller, run);
        }
        return true;
    }

    /**
     * The run's phase line for staff ({@code ArenasApi.status}). Reads the run, plus the boss
     * spawner's room markers when its chunk is loaded (it is while the run holds its tickets);
     * never loads a chunk.
     *
     * @param world the boss spawner's level, or null when it is gone
     */
    public static Component statusPhase(@Nullable ServerLevel world, DungeonRun run) {
        return switch (run.phase()) {
            case STARTING -> Component.translatable("status.arenas_ld.dungeon.starting");
            case RUNNING -> runningStatusPhase(world, run);
            case CLOSING, DONE -> Component.translatable(switch (run.outcome()) {
                case WIN -> "status.arenas_ld.dungeon.closing_won";
                case ENDED_BY_STAFF -> "status.arenas_ld.dungeon.closing_forced";
                default -> "status.arenas_ld.dungeon.closing_lost";
            });
        };
    }

    private static Component runningStatusPhase(@Nullable ServerLevel world, DungeonRun run) {
        if (run.proximity() != null) {
            return ProximityProgression.status(run, run.proximity()); // 4.63.0
        }
        DungeonBossSpawnerBlockEntity dbs = world != null && world.isLoaded(run.dbsPos())
            && world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity loaded ? loaded : null;
        int cleared = run.clearedRooms().size();
        BlockPos room = run.currentRoomPos();
        if (room != null) {
            // Branching, locked into a room.
            if (dbs != null && room.equals(RoomSource.of(world, dbs).finalRoom())) {
                return Component.translatable("status.arenas_ld.dungeon.boss_room");
            }
            return Component.translatable(run.pendingGraceTicks() > 0
                ? "status.arenas_ld.dungeon.entering_room" : "status.arenas_ld.dungeon.room", cleared + 1);
        }
        Boolean branching = run.branchingOrNull(); // audit L6: the run's own mode when known
        if (cleared > 0 || (branching != null ? branching : dbs != null && isBranching(world, dbs))) {
            return Component.translatable("status.arenas_ld.dungeon.exploring", cleared);
        }
        if (dbs == null) {
            // Legacy or branching with nothing cleared yet: only the spawner can tell.
            return Component.translatable("status.arenas_ld.dungeon.running");
        }
        int rooms = dbs.getRoomOffsets().size();
        int index = run.currentRoomIndex();
        if (rooms > 0 && index >= rooms - 1) {
            return Component.translatable("status.arenas_ld.dungeon.boss_room"); // legacy: the last room
        }
        return Component.translatable("status.arenas_ld.dungeon.room_of", index + 1, rooms);
    }

    static void handleLoss(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run, DungeonOutcome reason) {
        handleLoss(world, controller, run, reason, null);
    }

    /** {@link #handleLoss}; {@code message} (when not null) is sent to the party instead of the outcome's own line. */
    static void handleLoss(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run, DungeonOutcome reason,
                           @Nullable Component message) {
        if (!stillPlaying(run)) {
            return; // already won or lost: never report twice or overwrite the result
        }
        BlockEntity dbsBe = world.getBlockEntity(run.dbsPos());
        RoomSource lossSource = dbsBe instanceof DungeonBossSpawnerBlockEntity lossDbs ? RoomSource.of(world, lossDbs) : null;
        if (lossSource != null && !lossSource.rooms().isEmpty() && run.currentRoomIndex() < lossSource.rooms().size()) {
            // Branching dungeons name their boss room explicitly; legacy = last room in the list.
            BlockPos lastRoomPos = lossSource.finalRoom() != null
                ? lossSource.finalRoom()
                : lossSource.rooms().get(lossSource.rooms().size() - 1);
            if (lossSource.room(lastRoomPos) instanceof RunRoom bossRoom) {
                for (UUID bossUuid : new ArrayList<>(bossRoom.getAliveMobs())) {
                    Entity entity = world.getEntity(bossUuid);
                    if (entity != null && entity.isAlive()) {
                        entity.discard();
                    }
                }
            }
        }
        if (dbsBe instanceof DungeonBossSpawnerBlockEntity lossDbs
                && activeRoomController(world, lossDbs, run) instanceof RunRoom currentRoom) {
            // Audit L7: the room the party fought in stops too, so nobody is downed on the exit timer.
            for (UUID mobUuid : new ArrayList<>(currentRoom.getAliveMobs())) {
                Entity entity = world.getEntity(mobUuid);
                if (entity != null && entity.isAlive()) {
                    entity.discard();
                }
            }
        }

        clearRunEffects(world, run);
        // Audit L4: a run that ends while it waits for START (its timer ran out, staff ended it) takes the button away.
        hideStartPrompt(world.getServer(), run, run.participants().keySet());

        String messageKey = switch (reason) {
            case LOSS_TIMEOUT -> "message.arenas_ld.dungeon.loss_timeout";
            case LOSS_ABANDONED -> "message.arenas_ld.dungeon.loss_abandoned";
            case LOSS_WIPED -> "message.arenas_ld.dungeon.loss_wiped";
            case LOSS_FORCED -> "message.arenas_ld.dungeon.loss_spawner_missing";
            case LOSS_OBJECTIVE -> "message.arenas_ld.dungeon.loss_objective";
            case ENDED_BY_STAFF -> "message.arenas_ld.dungeon.loss_forced";
            default -> "message.arenas_ld.dungeon.loss_timeout";
        };
        Component lossLine = message != null
            ? net.ledok.arenas_ld.util.ServerTexts.withFallbacks(message).copy().withStyle(ChatFormatting.RED)
            : Component.translatable(messageKey);
        for (UUID uuid : run.participants().keySet()) {
            ServerPlayer participant = world.getServer().getPlayerList().getPlayer(uuid);
            if (participant != null) {
                participant.sendSystemMessage(lossLine);
            }
        }
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.defeat").withStyle(ChatFormatting.RED), null,
            net.minecraft.sounds.SoundEvents.ANVIL_LAND, 0.6f, 0.7f);

        run.setOutcome(reason);
        fireRunResult(world, controller, run, reason == DungeonOutcome.ENDED_BY_STAFF
            ? net.ledok.arenas_ld.api.ArenasApi.Outcome.FORCED
            : net.ledok.arenas_ld.api.ArenasApi.Outcome.LOSS);

        // If nobody is left in the run, there's no one to wait for — close out immediately
        // rather than ticking through the (pointless) close timer.
        boolean anyRemaining = run.participants().values().stream()
            .anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (run.practice() || !anyRemaining) {
            finalize(world, controller, run);
            return;
        }

        run.setPhase(DungeonPhase.CLOSING);
        net.ledok.arenas_ld.util.RescueCompat.standUp(world.getServer(), run.participants().keySet());
        int closeTicks = controller.getCloseTimerSeconds() * 20;
        run.setInitialCloseTimerTicks(closeTicks);
        run.setCloseTimerTicks(closeTicks);
        // Swap the run timer for the close countdown right away, not on the next second tick.
        RunHudSync.send(world, hudTargets(run), closeHudPayload(run));
        sendExitPrompt(world, run);
    }

    static void finalize(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        // Players who left early, or whose run was stuck (a corrupt save), may be in another run
        // by now: their registration, busy flag, team, HUD and whereabouts belong to that one.
        Set<UUID> elsewhere = playersInOtherRuns(run);
        hideStartPrompt(world.getServer(), run, run.participants().keySet()); // audit L4 (a stuck run closed by staff)
        for (UUID uuid : run.participants().keySet()) {
            if (elsewhere.contains(uuid)) {
                continue;
            }
            ArenasLdMod.DUNGEON_MANAGER.unregisterParticipant(uuid);
            BusyStateCompat.clearBusy(uuid, BUSY_REASON);
        }
        BlockEntity managerDbsBe = world.getBlockEntity(run.dbsPos());
        if (managerDbsBe instanceof DungeonBossSpawnerBlockEntity managerDbs) {
            RoomSource managerSource = RoomSource.of(world, managerDbs);
            for (BlockPos roomPos : managerSource.rooms()) {
                if (managerSource.room(roomPos) instanceof RunRoom roomController) {
                    for (UUID mobUuid : roomController.getAliveMobs()) {
                        ArenasLdMod.DUNGEON_MANAGER.unregisterMob(mobUuid);
                    }
                }
            }
        }

        for (Map.Entry<UUID, PlayerReturnPoint> entry : run.returnPoints().entrySet()) {
            if (elsewhere.contains(entry.getKey())) {
                continue;
            }
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null) {
                // Offline at run end — persist the eject so they're sent home on next login.
                PendingRestoreStore.keep(world.getServer(), entry.getKey(), entry.getValue());
                continue;
            }
            applyReturnPoint(world.getServer(), player, entry.getValue());
        }
        // Everyone is home: what they leave behind follows (pets, thrown items) or goes (summons).
        for (UUID uuid : run.participants().keySet()) {
            net.ledok.arenas_ld.util.RunLeftovers.left(world.getServer(), uuid, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run));
        }

        teardownPartyTeam(world, run, elsewhere);
        hideBossBars(world, run, elsewhere);
        run.setPhase(DungeonPhase.DONE);
        controller.removeRun(run.dbsPos());
        if (!run.practice()) controller.startInstanceCooldown(run.dbsPos());
        // A practice or testNoPayout run (4.63.0) leaves no run record (stats, details, boards).
        if (run.paysNothing() && run.runStatsOrNull() != null) run.runStatsOrNull().discard(world.getServer());
        ProximityProgression.forget(run);

        if (controller.getPendingInstanceRemovals().contains(run.dbsPos())) {
            controller.executePendingRemoval(run.dbsPos());
        }

        BlockEntity dbsBe = world.getBlockEntity(run.dbsPos());
        if (dbsBe instanceof DungeonBossSpawnerBlockEntity dbs) {
            RoomSource resetSource = RoomSource.of(world, dbs);
            for (BlockPos roomPos : resetSource.rooms()) {
                if (resetSource.room(roomPos) instanceof RunRoom roomController) {
                    roomController.reset(world);
                }
            }
        }
        releaseChunksForRun(world, run);
        controller.syncAdminViewers();
    }

    /**
     * Sends every still-present participant a clickable "[Exit Now]" chat button so they can leave
     * the moment the run ends instead of waiting out the close timer. Click routes to
     * {@code /arenasld exit} → {@link #exitEarly}.
     */
    private static void sendExitPrompt(ServerLevel world, DungeonRun run) {
        MutableComponent button = LobbyChatActions.button(
            Component.translatable("message.arenas_ld.dungeon.exit_button"),
            0x55FF55,
            "/exit",
            Component.translatable("message.arenas_ld.dungeon.exit_hover"));
        Component line = Component.translatable("message.arenas_ld.dungeon.exit_prompt").append(button);
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() == ParticipantStatus.REMOVED) {
                continue;
            }
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null) {
                player.sendSystemMessage(line);
            }
        }
    }

    /**
     * Pulls a single player out of their dungeon run before its shared timers elapse.
     * Two situations:
     * <ul>
     *   <li>CLOSING — the run already ended; they skip the close-timer wait.</li>
     *   <li>STARTING/RUNNING — a voluntary mid-run forfeit: they're sent home and removed, and
     *       the run continues for the rest of the party (or ends as abandoned next tick if
     *       they were the last one in).</li>
     * </ul>
     * Triggered by /exit and the "[Exit Now]" chat button.
     *
     * @return true if the player was in a run and removed; false otherwise.
     */
    public static boolean exitEarly(MinecraftServer server, ServerPlayer player) {
        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player.getUUID());
        if (run == null || run.phase() == DungeonPhase.DONE) {
            return false;
        }
        return net.ledok.arenas_ld.util.RunExit.leave(server, player, exitAdapter(server, run));
    }

    /**
     * This run seen by {@link net.ledok.arenas_ld.util.RunExit}, the shared one-player way out. The
     * dungeon's own parts stay here: the run's level may be gone (unloaded dimension), the manager
     * keeps a player → run index, and the last one out of an ended run finalizes it via its controller.
     */
    private static net.ledok.arenas_ld.util.RunExit.Adapter exitAdapter(MinecraftServer server, DungeonRun run) {
        ServerLevel world = server.getLevel(run.dbsDimension());
        return new net.ledok.arenas_ld.util.RunExit.Adapter() {
            @Override public String mode() { return "dungeon"; }
            @Override public Map<UUID, RunParticipant> participants() { return run.participants(); }
            @Override public boolean ended() { return run.phase() == DungeonPhase.CLOSING; }
            @Override public long now() {
                if (world != null) return world.getGameTime();
                // No level to read the time from: the newest time any participant was seen.
                long latest = 0L;
                for (RunParticipant p : run.participants().values()) latest = Math.max(latest, p.lastSeenTick());
                return latest;
            }
            @Override public PlayerReturnPoint returnPoint(UUID player) { return run.returnPoints().get(player); }
            @Override public void forgetReturnPoint(UUID player) { run.removeReturnPoint(player); }
            @Override public void markRemoved(UUID player, long now) {
                hideStartPrompt(server, run, List.of(player)); // audit L4: no START button for a player who left
                RunParticipant participant = run.participants().get(player);
                if (participant != null) {
                    run.updateParticipant(participant.withStatus(ParticipantStatus.REMOVED, now));
                }
                run.clearDowned(player);
                run.clearDisconnected(player);
            }
            @Override public void unregister(UUID player) { ArenasLdMod.DUNGEON_MANAGER.unregisterParticipant(player); }
            @Override public String busyReason() { return BUSY_REASON; }
            @Override public void leavePartyTeam(String playerName) {
                if (world != null) removeFromPartyTeam(world, run, playerName);
            }
            @Override public net.ledok.arenas_ld.util.RunLeftovers.RunKey leftoversKey() {
                return net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run);
            }
            @Override public void finishRun() {
                if (world == null) return;
                DungeonControllerBlockEntity controller = ArenasLdMod.DUNGEON_MANAGER.findControllerForRun(server, run);
                if (controller != null) {
                    DungeonRunLifecycle.finalize(world, controller, run);
                }
            }
        };
    }

    /** Hardcore: every player still in the run is out (dead), so nobody can fight on. */
    public static boolean allOut(DungeonRun run) {
        for (RunParticipant participant : run.participants().values()) {
            if (participant.status() == ParticipantStatus.REMOVED) {
                continue;
            }
            DownedPlayer downed = run.downedPlayers().get(participant.playerUuid());
            if (downed == null || !downed.isOut()) {
                return false;
            }
        }
        return true;
    }

    private static void tickDownedPlayers(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        Map<UUID, DownedPlayer> downedCopy = new HashMap<>(run.downedPlayers());
        for (Map.Entry<UUID, DownedPlayer> entry : downedCopy.entrySet()) {
            // Pause the respawn countdown while the player is offline; it resumes on reconnect.
            if (run.isDisconnected(entry.getKey())) {
                continue;
            }
            DownedPlayer ticked = entry.getValue().tick();
            if (ticked.isReadyToRespawn()) {
                respawnDownedPlayer(world, controller, run, entry.getKey());
                run.clearDowned(entry.getKey());
            } else {
                run.setDowned(ticked);
            }
        }
    }

    /**
     * Whether anyone is still in the run: a non-removed participant who is online (in any
     * dimension — the entrance may be in another one), or offline but still inside disconnect
     * grace. Only when nobody is, the run is abandoned. It used to end the moment nobody was
     * online in the boss spawner's level, so the last player's grace never applied: a dropped
     * connection, and every server restart, lost the run.
     *
     * <p>A participant who is offline with no disconnect on record (the server stopped without one,
     * a crash, or the run predates this check) starts their grace now.
     */
    private static boolean anyParticipantPresent(ServerLevel world, DungeonRun run) {
        long now = world.getGameTime();
        boolean present = false;
        for (Map.Entry<UUID, RunParticipant> entry : new ArrayList<>(run.participants().entrySet())) {
            RunParticipant participant = entry.getValue();
            if (participant.status() == ParticipantStatus.REMOVED) {
                continue; // a hardcore-dead or forfeited player must not keep an empty run alive
            }
            present = true;
            UUID uuid = entry.getKey();
            if (world.getServer().getPlayerList().getPlayer(uuid) == null && !run.isDisconnected(uuid)) {
                DebugLog.log("tick: {} is offline with no disconnect on record; grace starts now", uuid);
                run.updateParticipant(participant.withStatus(ParticipantStatus.DISCONNECTED, now));
                run.markDisconnected(uuid, now);
            }
        }
        return present;
    }

    private static void tickDisconnectedPlayers(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run) {
        long now = world.getGameTime();
        int grace = controller.getDisconnectGraceTicks();
        for (Map.Entry<UUID, Long> entry : new HashMap<>(run.disconnectedAt()).entrySet()) {
            if (now - entry.getValue() > grace) {
                net.ledok.arenas_ld.util.RunExit.expire(world.getServer(), entry.getKey(), exitAdapter(world.getServer(), run));
            }
        }
    }

    /** The run's active players: online, in the run's world, not downed or on the ground (a REACH_ZONE room counts them). */
    private static List<ServerPlayer> activePlayers(ServerLevel world, DungeonRun run) {
        List<ServerPlayer> out = new ArrayList<>();
        for (var entry : run.participants().entrySet()) {
            UUID uuid = entry.getKey();
            if (entry.getValue().status() == net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus.REMOVED) {
                continue;
            }
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player != null && player.level() == world && !run.isDowned(uuid) && !player.isSpectator()
                    && !net.ledok.arenas_ld.util.RescueCompat.isDown(player)) {
                out.add(player);
            }
        }
        return out;
    }

    private static void updateDungeonTimeBossBar(ServerLevel world, DungeonRun run, RunRoom room) {
        // The HUD draws the countdown itself from remainingTicks, so the label only carries
        // objective context. The boss-HP slot shows a protect target's health, or the health
        // of the current wave's boss mob(s) — any mob flagged as boss, vanilla or modded.
        // Everything below only reads room state, so it is built on send ticks only (the run
        // details screen's lastHud then refreshes once a second, as often as it is read).
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        int targetPercent = room.getProtectTargetHealthPercent(world);
        int bossHp = roomBossHpPercent(world, room);
        Component label;
        if (targetPercent >= 0) {
            bossHp = Math.min(100, targetPercent);
            label = room.getTotalWaves() > 1
                ? Component.translatable("hud.arenas_ld.dungeon.protect_waves",
                    room.getWaveDisplay(), room.getTotalWaves(), room.getAliveMobs().size())
                : Component.translatable("hud.arenas_ld.dungeon.protect", room.getAliveMobs().size());
        } else if (room.getObjective().type() == net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig.Type.SURVIVE
                && room.getSurviveTicksRemaining() > 0) {
            int surviveSeconds = (room.getSurviveTicksRemaining() + 19) / 20;
            label = Component.translatable("hud.arenas_ld.dungeon.survive",
                String.format("%d:%02d", surviveSeconds / 60, surviveSeconds % 60));
        } else if (room.isReachZoneActive()) {
            label = Component.translatable("hud.arenas_ld.dungeon.reach_zone",
                room.getZoneInside(), room.getZoneRequired(), room.getAliveMobs().size());
        } else if (room.getTotalWaves() > 1) {
            label = Component.translatable("hud.arenas_ld.dungeon.waves",
                room.getWaveDisplay(), room.getTotalWaves(), room.getAliveMobs().size());
        } else {
            label = Component.translatable("hud.arenas_ld.dungeon.kill_all", room.getAliveMobs().size());
        }

        var goalZone = room.isReachZoneActive()
            ? net.ledok.arenas_ld.packet.RunHudPayload.GoalZone.between(world.dimension(), room.getZoneCornerA(), room.getZoneCornerB())
            : null;
        sendRunHud(world, run, label, bossHp, goalZone);
    }

    /**
     * Combined health of the room's live boss mobs as a whole percent (ceil'd so it never
     * reads 0% while a boss lives), or NO_BOSS_HP when the current wave has no boss.
     */
    static int roomBossHpPercent(ServerLevel world, RunRoom room) {
        List<Entity> bosses = new ArrayList<>();
        for (UUID uuid : room.getBossMobs()) {
            Entity entity = world.getEntity(uuid);
            if (entity instanceof net.minecraft.world.entity.LivingEntity living
                && (living.isAlive() || net.ledok.arenas_ld.util.RunSplits.pendingSplit(living))) {
                bosses.add(living);
            }
        }
        // A split boss (slime, magma cube) and its parts are one bar over their whole tree.
        double[] health = net.ledok.arenas_ld.util.RunSplits.health(bosses);
        if (health[1] <= 0) {
            return net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP;
        }
        return Math.min(100, (int) Math.ceil(health[0] * 100.0 / health[1]));
    }

    /**
     * A run slime split ({@link net.ledok.arenas_ld.util.RunSplits}): its part joins the parent's dungeon run and room,
     * as a boss when the parent was one.
     */
    public static void onSplitPart(ServerLevel level, UUID parent, net.minecraft.world.entity.LivingEntity part) {
        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForEntity(parent);
        if (run == null) {
            return;
        }
        ArenasLdMod.DUNGEON_MANAGER.registerMob(part.getUUID(), run);
        ServerLevel dbsLevel = level.getServer().getLevel(run.dbsDimension());
        if (dbsLevel == null || !(dbsLevel.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return;
        }
        RoomSource splitSource = RoomSource.of(dbsLevel, dbs);
        for (BlockPos roomPos : splitSource.rooms()) {
            if (splitSource.room(roomPos) instanceof RunRoom room && room.getAliveMobs().contains(parent)) {
                if (room.getBossMobs().contains(parent)) {
                    room.trackBossMob(part.getUUID());
                } else {
                    room.trackSpawnedMob(part.getUUID());
                }
                return;
            }
        }
    }

    /** Once-a-second RUN-kind HUD update carrying the dungeon timer plus the given context line. */
    static void sendRunHud(ServerLevel world, DungeonRun run, Component label, int bossHp) {
        sendRunHud(world, run, label, bossHp, null);
    }

    private static void sendRunHud(ServerLevel world, DungeonRun run, Component label, int bossHp,
                                   @Nullable net.ledok.arenas_ld.packet.RunHudPayload.GoalZone goalZone) {
        int totalTicks = run.resolvedTierConfig().dungeonTimeSeconds() * 20;
        var payload = new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.RUN, label,
            Math.max(0, run.dungeonTimerTicks()), totalTicks, run.hardcoreEnabled(), bossHp, goalZone);
        rememberHud(run, payload);
        RunHudSync.tickSend(world, hudTargets(run), payload);
    }

    /** The run details screen shows what the run HUD shows (room line, timer, boss HP). */
    private static void rememberHud(DungeonRun run, net.ledok.arenas_ld.packet.RunHudPayload payload) {
        if (run.runStatsOrNull() != null) {
            run.runStatsOrNull().lastHud = payload;
        }
    }

    private static net.ledok.arenas_ld.packet.RunHudPayload closeHudPayload(DungeonRun run) {
        return new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.CLOSE,
            Component.translatable("hud.arenas_ld.close"),
            Math.max(0, run.closeTimerTicks()), run.initialCloseTimerTicks(),
            run.hardcoreEnabled(), net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
    }

    private static void updateCloseTimerBossBar(ServerLevel world, DungeonRun run) {
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        var payload = closeHudPayload(run);
        rememberHud(run, payload);
        RunHudSync.tickSend(world, hudTargets(run), payload);
    }

    private static void hideBossBars(ServerLevel world, DungeonRun run, Set<UUID> except) {
        List<UUID> targets = hudTargets(run);
        targets.removeAll(except);
        RunHudSync.hide(world, targets);
    }

    /** Online, non-removed participants — the audience for the run HUD bar. */
    private static List<UUID> hudTargets(DungeonRun run) {
        List<UUID> targets = new ArrayList<>();
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() != ParticipantStatus.REMOVED) {
                targets.add(entry.getKey());
            }
        }
        return targets;
    }

    /**
     * Grants the room's configured clear reward to every loot-eligible player. No-op when the
     * room has no reward configured (the default). Loot and currency reach offline players via
     * the economy inbox when available; effects and skill XP require the player to be online. A failure is logged;
     * call it after the room counts as done, so nothing is paid twice.
     */
    static void payRoom(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run, RunRoom room) {
        net.ledok.arenas_ld.util.Payouts.step("The reward of room " + room.roomPos().toShortString(),
            () -> grantRoomReward(world, controller, run, room));
    }

    private static void grantRoomReward(ServerLevel world, DungeonControllerBlockEntity controller,
                                        DungeonRun run, RunRoom room) {
        RoomRewardConfig reward = room.getRoomReward();
        if (reward.isEmpty() || run.testNoPayout()) { // 4.63.0: a testNoPayout run pays no room reward either
            return;
        }
        boolean puffishLoaded = net.ledok.arenas_ld.platform.ArenasPlatform.INSTANCE.isModLoaded("puffish_skills");
        List<MobEffectInstance> effectInstances = resolveRewardEffects(reward.effects());

        // The same formula as a completion, from one roll of the room's table (effects stay single).
        net.ledok.arenas_ld.rewards.RunRewardContext runContext = net.ledok.arenas_ld.rewards.RunRewardContext.of(
            controller.activityId(), net.ledok.arenas_ld.activity.ActivityHost.difficultyId(run.tier()),
            net.ledok.arenas_ld.rewards.RewardModifiers.Mode.DUNGEON, run.hardcoreEnabled(), run.runModifiers(),
            run.startPartySize(), run.finishPartySize());
        List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers =
            net.ledok.arenas_ld.rewards.RewardModifiers.forRun(runContext);
        // 4.53.3: the currency cap and the transaction row's note ("… · room Hall").
        int runLevel = run.resolvedTierConfig().effectiveRunLevel();
        String currencyNote = RewardDelivery.rewardNote(controller.activityId(),
            net.ledok.arenas_ld.activity.ActivityHost.difficultyId(run.tier()), runLevel,
            "room " + (room.getRoomName().isBlank() ? room.roomPos().toShortString() : room.getRoomName()));
        for (UUID uuid : run.lootEligibleUuids()) {
            try {
                ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
                net.ledok.arenas_ld.util.EndRewardPerks perks = net.ledok.arenas_ld.util.EndRewardPerks.resolve(
                    run.perkSnapshots(), uuid, player != null, net.ledok.arenas_ld.util.EndRewardPerks.Mode.DUNGEON);
                boolean xpPaid = player != null && puffishLoaded;
                // Audit L16: the XP level window as a completion applies it (CompletionPayout): the player's class level
                // against the tier's run level; no conversions when it leaves them no XP, and it cuts their XP last.
                int classLevel = xpPaid ? net.ledok.arenas_ld.rewards.RaidExperiencePacing.classLevel(player) : -1;
                List<net.ledok.arenas_ld.rewards.RewardModifier> modifiers = net.ledok.arenas_ld.rewards.XpLevelWindow.conversionsFor(
                    net.ledok.arenas_ld.rewards.RewardPayout.join(net.ledok.arenas_ld.rewards.RewardPayout.join(
                        perks.modifiers(), net.ledok.arenas_ld.util.RunRentals.rewardModifiers(run.runStatsOrNull(), uuid)), runModifiers),
                    "dungeon", classLevel, runLevel);
                net.ledok.arenas_ld.rewards.RewardPayout payout = net.ledok.arenas_ld.rewards.RewardPayout.compute(1,
                    reward.currency(), reward.skillXp(), net.ledok.arenas_ld.rewards.RewardPayout.conversionsIfXpPaid(
                        modifiers, xpPaid), // 4.61.0 (audit M15)
                    false, world.random).withCurrencyCap(net.ledok.arenas_ld.rewards.CurrencyCap.forLevel(runLevel));
                if (xpPaid) {
                    payout = net.ledok.arenas_ld.rewards.XpLevelWindow.apply(payout, "dungeon", classLevel, runLevel);
                }
                long currency = payout.currency();
                int skillXp = payout.xp();
                List<ItemStack> loot = payout.rolls() <= 0 ? List.of() : RewardDelivery.rollLoot(world, reward.lootTableId(), player,
                    player != null ? player.position() : Vec3.atCenterOf(room.roomPos()), payout.rolls(), runContext);

                if (player == null) {
                    RewardDelivery.giveStacksOffline(run.runStatsOrNull(), uuid, loot, "DUNGEON_LOOT");
                    RewardDelivery.giveCurrency(world.getServer(), uuid, currency, "DUNGEON_REWARD", currencyNote);
                    continue;
                }

                List<net.ledok.arenas_ld.packet.LootRewardPayload.Entry> delivered =
                    RewardDelivery.giveStacks(run.runStatsOrNull(), player, loot, "DUNGEON_LOOT");
                RewardDelivery.giveCurrency(world.getServer(), uuid, currency, "DUNGEON_REWARD", currencyNote);

                int grantedXp = 0;
                if (skillXp > 0 && puffishLoaded
                        && net.ledok.arenas_ld.compat.PuffishSkillsCompat.addExperience(player, skillXp)) {
                    grantedXp = skillXp;
                }
                for (MobEffectInstance instance : effectInstances) {
                    player.addEffect(new MobEffectInstance(instance));
                }

                RewardDelivery.notify(player, net.ledok.arenas_ld.packet.LootRewardPayload.Source.ROOM_CLEAR,
                    delivered, effectInstances, RewardDelivery.displayableCurrency(currency), grantedXp);
            } catch (OutOfMemoryError e) {
                throw e;
            } catch (Throwable t) {
                net.ledok.arenas_ld.util.Payouts.failed(world.getServer(), "The room reward", uuid, t);
            }
        }

        // Online winners only: a room clears mid-run, and an offline player there is out of the run.
        RewardCommands.run(world, Vec3.atCenterOf(room.roomPos()), run.lootEligibleUuids(), reward.commands(), false);
    }

    /** Resolves configured effect IDs to instances; unknown or malformed IDs are logged and skipped. */
    private static List<MobEffectInstance> resolveRewardEffects(List<RoomEffectData> effects) {
        List<MobEffectInstance> resolved = new ArrayList<>();
        for (RoomEffectData data : effects) {
            ResourceLocation id = ResourceLocation.tryParse(data.effectId().trim());
            if (id == null) {
                ArenasLdMod.LOGGER.warn("Invalid room reward effect id: {}", data.effectId());
                continue;
            }
            ResourceKey<MobEffect> key = ResourceKey.create(Registries.MOB_EFFECT, id);
            BuiltInRegistries.MOB_EFFECT.getHolder(key).ifPresentOrElse(
                // ambient=false, visible=false (no particles), showIcon=true so the buff still shows in the HUD
                holder -> resolved.add(new MobEffectInstance(holder,
                    Math.max(1, data.durationSeconds()) * 20, Math.max(0, data.amplifier()),
                    false, false, true)),
                () -> ArenasLdMod.LOGGER.warn("Unknown room reward effect: {}", id));
        }
        return resolved;
    }

    /** Strips all status effects from every online participant — a run ending wipes buffs and debuffs alike. */
    private static void clearRunEffects(ServerLevel world, DungeonRun run) {
        for (UUID uuid : run.participants().keySet()) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player != null) {
                player.removeAllEffects();
                net.ledok.arenas_ld.util.RescueCompat.runOver(player); // Prisms_LD's own effects
            }
        }
    }

    public static void handlePlayerDown(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run, ServerPlayer player) {
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null) {
            return;
        }
        if (!stillPlaying(run)) {
            // Audit L7: the run is over (its exit timer runs): a lethal hit now (a mob still about, lava, a fall) downs
            // nobody, who would stay a spectator with a countdown that never runs. Back to full health instead.
            player.setHealth(player.getMaxHealth());
            player.clearFire();
            return;
        }
        if (run.oneLife()) {
            // One life each: out of the fight for good, but still in the run. They watch the party and, if it wins,
            // are revived at the end (return point: game mode, full health) and get the rewards like everyone.
            run.updateParticipant(participant.downed(world.getGameTime()));
            run.setDowned(DownedPlayer.out(player.getUUID()));
            player.setGameMode(GameType.SPECTATOR);
            player.setHealth(1.0F);
            net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
            player.sendSystemMessage(net.ledok.arenas_ld.util.RescueCompat.outMessage(run.hardcoreEnabled()));
            broadcastToParty(world, run, net.ledok.arenas_ld.util.RescueCompat.outPartyMessage(run.hardcoreEnabled(),
                participant.playerName()), player.getUUID());
            return;
        }

        run.updateParticipant(participant.downed(world.getGameTime()));
        // At least dungeon_respawn_min_ticks. Defending a target makes downed teammates costlier: the
        // revive takes 50% longer. Every earlier death in this run adds respawn_per_death_ticks.
        int respawnTicks = net.ledok.arenas_ld.util.RespawnDelays.dungeonBase(controller.getRespawnTimeTicks());
        if (activeProtectTargetPercent(world, run) >= 0) {
            respawnTicks = respawnTicks * 3 / 2;
        }
        respawnTicks += net.ledok.arenas_ld.util.RespawnDelays.perDeathExtra(participant.deaths());
        run.setDowned(new DownedPlayer(player.getUUID(), respawnTicks));
        int penalty = controller.getDeathTimePenaltyTicks();
        int timerBefore = run.dungeonTimerTicks();
        if (penalty > 0) {
            run.setDungeonTimerTicks(Math.max(0, run.dungeonTimerTicks() - penalty));
        }
        player.setGameMode(GameType.SPECTATOR);
        player.setHealth(1.0F);
        // Watching a teammate, or held near where they fell (not a free spectator).
        net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
        // Who took them down, what it cost the timer (what really came off it), when they are back.
        player.sendSystemMessage(net.ledok.arenas_ld.util.DownedRecap.line(player,
            Component.translatable("message.arenas_ld.dungeon.you_are_downed"),
            timerBefore - run.dungeonTimerTicks(), respawnTicks, run.runStatsOrNull() != null));
    }

    private static void respawnDownedPlayer(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run, UUID uuid) {
        ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
        if (player == null) {
            return;
        }

        BlockEntity dbsBe = world.getBlockEntity(run.dbsPos());
        if (dbsBe instanceof DungeonBossSpawnerBlockEntity dbs) {
            net.ledok.arenas_ld.util.DownedSpectators.release(player);
            player.setGameMode(GameType.ADVENTURE);
            // Back from downed with a clean slate: every status effect goes, buffs too, as on leaving the run. The
            // run modifiers' own effects aren't status effects (an attribute, the client's ice, damage hooks) and stay.
            player.removeAllEffects();
            // In a protect room, revived players come back with the target's HP% — a battered
            // target means battered reinforcements.
            int protectPercent = activeProtectTargetPercent(world, run);
            player.setHealth(protectPercent >= 0
                ? Math.max(1.0F, player.getMaxHealth() * protectPercent / 100.0F)
                : player.getMaxHealth());
            // Full hunger bar on the way back in; saturation stays as it is (LeDok 2026-11-09).
            player.getFoodData().setFoodLevel(20);
            teleportToRoomRespawnOrEntrance(world, dbs, run, player);
            net.ledok.arenas_ld.util.RespawnShield.grant(player);
            net.ledok.arenas_ld.util.RunRentals.reequip(player);
        }

        RunParticipant participant = run.participants().get(uuid);
        if (participant != null) {
            run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, world.getGameTime()));
        }
    }

    /** Respawn position of the run's active room closest to {@code near}, or {@code null} if the active room has none. */
    @Nullable
    private static BlockPos activeRoomRespawnPos(ServerLevel world, DungeonBossSpawnerBlockEntity dbs, DungeonRun run, BlockPos near) {
        // Branching: the locked/pending room is authoritative; while EXPLORING, fall back to the
        // most recently cleared room that has a respawn point, so respawns track the party's
        // progress instead of dumping players back at the dungeon entrance.
        RoomSource source = RoomSource.of(world, dbs);
        if (run.proximity() != null) {
            // 4.63.0: the last cleared encounter's respawns, else the start room's (never the fight in progress).
            return ProximityProgression.respawn(source, run.proximity(), near);
        }
        BlockPos branchingRoom = run.currentRoomPos();
        if (branchingRoom != null) {
            return source.room(branchingRoom) instanceof RunRoom room
                ? room.closestRespawnPos(near)
                : null;
        }
        if (run.branching(source::branching)) { // audit L6: the run's own mode
            List<BlockPos> cleared = new ArrayList<>(run.clearedRooms());
            for (int i = cleared.size() - 1; i >= 0; i--) {
                if (source.room(cleared.get(i)) instanceof RunRoom clearedRoom
                        && !clearedRoom.getRespawnPositions().isEmpty()) {
                    return clearedRoom.closestRespawnPos(near);
                }
            }
            return null;
        }
        List<BlockPos> rooms = source.rooms();
        int index = run.currentRoomIndex();
        if (index < 0 || index >= rooms.size()) {
            return null;
        }
        return source.room(rooms.get(index)) instanceof RunRoom room
            ? room.closestRespawnPos(near)
            : null;
    }

    /**
     * Teleports the player to the run's active room respawn point, falling back to the dungeon
     * entrance when the active room has none. The active room is read now (not when the player
     * went down), so clearing rooms while a teammate is away pushes their respawn forward.
     */
    private static void teleportToRoomRespawnOrEntrance(ServerLevel world, DungeonBossSpawnerBlockEntity dbs, DungeonRun run, ServerPlayer player) {
        BlockPos roomRespawn = activeRoomRespawnPos(world, dbs, run, player.blockPosition());
        if (roomRespawn != null) {
            DebugLog.log("teleport to room respawn {} in {}: {}", roomRespawn, world.dimension().location(), DebugLog.describe(player));
            player.teleportTo(world, roomRespawn.getX() + 0.5, roomRespawn.getY(), roomRespawn.getZ() + 0.5, 0.0F, 0.0F);
            return;
        }
        ServerLevel target = world.getServer().getLevel(dbs.getEntranceDimension());
        if (target == null) {
            target = world;
        }
        BlockPos entrance = dbs.getAbsoluteEntrancePos();
        DebugLog.log("teleport to entrance {} in {}: {}", entrance, target.dimension().location(), DebugLog.describe(player));
        player.teleportTo(target, entrance.getX() + 0.5, entrance.getY(), entrance.getZ() + 0.5, 0.0F, 0.0F);
    }

    /** Teleports a player to a captured return point and restores their pre-run game mode + health. */
    private static void applyReturnPoint(MinecraftServer server, ServerPlayer player, PlayerReturnPoint rp) {
        // Wipes effects as the return point says: a dungeon's always, a raid's pending restore
        // picked up here never (as a raid exit does).
        net.ledok.arenas_ld.util.ReturnPoints.apply(server, player, rp);
    }

    /** Sends a message to every online, non-removed participant except {@code except} (nullable). */
    static void broadcastToParty(ServerLevel world, DungeonRun run, Component message, @Nullable UUID except) {
        net.ledok.arenas_ld.util.ReturnPoints.broadcast(world.getServer(), run.participants(), message, except);
    }

    // ── Party team (temporary no-PvP team for the duration of the run) ──────────

    private static String teamNameFor(DungeonRun run) {
        return RunPartyTeams.teamName("ald_d_", run.dbsDimension(), run.dbsPos());
    }

    /** Moves the player onto the run's no-PvP team, remembering their prior team. */
    private static void addToPartyTeam(ServerLevel world, DungeonRun run, ServerPlayer player) {
        RunPartyTeams.add(world, teamNameFor(run), player);
    }

    /** Takes one member off the run team and gives back their prior team (works for offline players). */
    private static void removeFromPartyTeam(ServerLevel world, DungeonRun run, String playerName) {
        RunPartyTeams.remove(world, teamNameFor(run), playerName);
    }

    /** Gives every member (but {@code except}) back their prior team and deletes the temporary run team. */
    private static void teardownPartyTeam(ServerLevel world, DungeonRun run, Set<UUID> except) {
        RunPartyTeams.teardown(world, teamNameFor(run), RunPartyTeams.legacyTeamName("ald_d_", run.dbsPos()),
            run.participants().values().stream()
            .filter(p -> !except.contains(p.playerUuid()))
            .map(RunParticipant::playerName).toList());
    }

    /**
     * Participants the run manager has in a different run now (another instance; a copied
     * controller's twin of this run counts as this run).
     */
    private static Set<UUID> playersInOtherRuns(DungeonRun run) {
        Set<UUID> elsewhere = new HashSet<>();
        for (UUID uuid : run.participants().keySet()) {
            DungeonRun current = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid);
            if (current != null && current != run
                    && !(current.dbsPos().equals(run.dbsPos()) && current.dbsDimension().equals(run.dbsDimension()))) {
                elsewhere.add(uuid);
            }
        }
        return elsewhere;
    }

    /**
     * Marks a participant DISCONNECTED and starts their grace countdown. Any DOWNED state is left
     * intact (its respawn timer is paused while offline) and the party is notified. Called from
     * the connection listener on logout.
     */
    public static void handlePlayerDisconnect(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        // Audit L4: back online, they get the START chat line again (Eden's click layer forgets its prompts itself).
        START_CHAT_SENT.remove(uuid);
        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid);
        if (run == null) {
            return;
        }
        ServerLevel world = server.getLevel(run.dbsDimension());
        if (world == null) {
            return;
        }
        RunParticipant participant = run.participants().get(uuid);
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) {
            return;
        }
        long now = world.getGameTime();
        if (run.roomEntryRegistrations().remove(uuid) != null) {
            // Audit L5: the door glow goes now, while the player is still here; the next tick couldn't reach them.
            player.removeEffect(net.minecraft.world.effect.MobEffects.GLOWING);
        }
        DebugLog.log("disconnect: {} leaves run at {} (status was {})", DebugLog.describe(player), run.dbsPos(), participant.status());
        run.updateParticipant(participant.withStatus(ParticipantStatus.DISCONNECTED, now));
        run.markDisconnected(uuid, now);

        DungeonControllerBlockEntity controller = ArenasLdMod.DUNGEON_MANAGER.findControllerForRun(server, run);
        if (controller != null) {
            // At shutdown this runs after the last tick (whose autosave may have saved the chunk
            // already): mark it again so the disconnect is in the save and grace carries over.
            controller.setChanged();
        }
        int graceSeconds = controller != null ? Math.max(0, controller.getDisconnectGraceTicks() / 20) : 0;
        broadcastToParty(world, run, Component.translatable(
            "message.arenas_ld.dungeon.party_disconnected", participant.playerName(), graceSeconds)
            .withStyle(ChatFormatting.YELLOW), uuid);
    }

    /**
     * Restores a player on login. Resolution order: a persisted eject (forfeited or run ended
     * while offline) wins; otherwise, if they're still within their grace window in an active run,
     * they're put back into the run (kept downed if they went down before quitting). Called from
     * the connection listener on join.
     */
    public static void handlePlayerReconnect(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        DebugLog.log("reconnect: {}", DebugLog.describe(player));

        // The store is shared by every mode (an arena player past grace lands here too).
        if (net.ledok.arenas_ld.util.ReturnPoints.applyPending(server, player)) {
            return;
        }

        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid);
        if (run == null) {
            DebugLog.log("reconnect: no run for {}", player.getScoreboardName());
            return;
        }

        // Orphaned run: no loaded controller owns it (controllers keep their own chunk
        // force-loaded, so this means the run isn't ticking — e.g. a crash during start
        // aborted registration). Eject instead of teleporting into a dead dungeon.
        if (ArenasLdMod.DUNGEON_MANAGER.findControllerForRun(server, run) == null) {
            DebugLog.log("reconnect: run at {} is orphaned, ejecting {}", run.dbsPos(), player.getScoreboardName());
            PlayerReturnPoint rp = run.returnPoints().get(uuid);
            if (rp != null) {
                applyReturnPoint(server, player, rp);
                run.removeReturnPoint(uuid);
            } else {
                player.setGameMode(GameType.SURVIVAL);
            }
            removeFromPartyTeam(player.serverLevel(), run, player.getScoreboardName());
            ArenasLdMod.DUNGEON_MANAGER.unregisterParticipant(uuid);
            BusyStateCompat.clearBusy(uuid, BUSY_REASON);
            net.ledok.arenas_ld.util.RunLeftovers.left(server, uuid, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run));
            player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon.run_ended_while_away")
                .withStyle(ChatFormatting.YELLOW));
            return;
        }

        RunParticipant participant = run.participants().get(uuid);
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) {
            PlayerReturnPoint rp = run.returnPoints().get(uuid);
            if (rp != null) {
                applyReturnPoint(server, player, rp);
            }
            net.ledok.arenas_ld.util.RunLeftovers.left(server, uuid, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run));
            return;
        }

        ServerLevel world = server.getLevel(run.dbsDimension());
        long now = world != null ? world.getGameTime() : participant.lastSeenTick();
        run.clearDisconnected(uuid);
        if (run.takeMissedRelicRefill(uuid)) net.ledok.arenas_ld.util.RescueCompat.refillRelics(player);
        ArenasLdMod.DUNGEON_MANAGER.registerParticipant(uuid, run);
        BusyStateCompat.setBusy(uuid, BUSY_REASON);
        clearStaleEntryGlow(player, run);

        DungeonBossSpawnerBlockEntity dbs = world != null
            && world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity d ? d : null;

        if (run.isDowned(uuid)) {
            DebugLog.log("reconnect: rejoining run at {} as DOWNED, dbs {}", run.dbsPos(), dbs != null ? "loaded" : "NOT LOADED");
            run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, now));
            player.setGameMode(GameType.SPECTATOR);
            player.setHealth(1.0F);
            if (dbs != null) {
                teleportToRoomRespawnOrEntrance(world, dbs, run, player);
            }
            // Held at the respawn point they were put on (or watching a teammate).
            net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
            player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon.reconnected_downed")
                .withStyle(ChatFormatting.YELLOW));
        } else {
            DebugLog.log("reconnect: rejoining run at {} as ACTIVE, dbs {}", run.dbsPos(), dbs != null ? "loaded" : "NOT LOADED");
            run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, now));
            player.setGameMode(GameType.ADVENTURE);
            // No heal: the health saved at logout stays, so a relog at low HP can't skip a death (respawn delay,
            // time penalty, hardcore elimination). The move to the current room's respawn stays: the party may
            // have gone on and shut the doors behind them.
            if (dbs != null) {
                teleportToRoomRespawnOrEntrance(world, dbs, run, player);
            }
            player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon.reconnected"));
        }

        if (world != null) {
            broadcastToParty(world, run, Component.translatable(
                "message.arenas_ld.dungeon.party_reconnected", participant.playerName())
                .withStyle(ChatFormatting.GREEN), uuid);
        }
    }

    /**
     * Keeps the run's chunks loaded — the boss spawner, rooms, spawners, door anchors, protect spot
     * and the entrance (which may be in another dimension) — with tickets owned by this instance.
     */
    public static void holdChunksForRun(ServerLevel world, BlockPos dbsPos) {
        Set<RunChunkTickets.HeldChunk> chunks = new HashSet<>();
        for (ChunkPos chunk : collectRunChunks(world, dbsPos)) {
            chunks.add(new RunChunkTickets.HeldChunk(world.dimension(), chunk));
        }
        RunChunkTickets.HeldChunk entrance = entranceChunk(world, dbsPos);
        if (entrance != null) {
            chunks.add(entrance);
        }
        DebugLog.log("hold: {} chunks for dbs {} in {}: {}", chunks.size(), dbsPos, world.dimension().location(), chunks);
        RunChunkTickets.hold(world.getServer(), RunChunkTickets.owner(world.dimension(), dbsPos), chunks);
    }

    /**
     * What a run on this instance loads while its party waits to start ({@link net.ledok.arenas_ld.util.RunPreparation}):
     * the run's own chunks and a square of {@code radius} chunks around the entrance, where everyone arrives.
     */
    public static Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> preloadChunks(ServerLevel world, BlockPos dbsPos, int radius) {
        Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> chunks = new HashSet<>();
        for (ChunkPos chunk : collectRunChunks(world, dbsPos)) {
            chunks.add(new net.ledok.arenas_ld.util.RunPreparation.HeldChunk(world.dimension(), chunk));
        }
        if (world.getBlockEntity(dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs && dbs.getAbsoluteEntrancePos() != null) {
            ServerLevel entranceLevel = world.getServer().getLevel(dbs.getEntranceDimension());
            net.ledok.arenas_ld.util.RunPreparation.square(chunks,
                entranceLevel != null ? entranceLevel.dimension() : world.dimension(), dbs.getAbsoluteEntrancePos(), radius);
        }
        return chunks;
    }

    /** Where the party of a dungeon on this instance arrives ({@link net.ledok.arenas_ld.util.RunPreparation.Hooks#arrival}). */
    public static Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrivalChunks(ServerLevel world, BlockPos dbsPos) {
        if (!(world.getBlockEntity(dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs) || dbs.getAbsoluteEntrancePos() == null) {
            return Set.of();
        }
        ServerLevel entranceLevel = world.getServer().getLevel(dbs.getEntranceDimension());
        return net.ledok.arenas_ld.util.RunPreparation.arrivalAt(
            entranceLevel != null ? entranceLevel.dimension() : world.dimension(), dbs.getAbsoluteEntrancePos());
    }

    /**
     * Audit L1: discards the loaded mobs in {@code chunks} that an earlier run on this instance spawned and lost track
     * of (a room broken or unlinked mid-run, a mob counted dead after a restart): they carry this instance's run key
     * ({@link net.ledok.arenas_ld.stats.RunStats#MOB_TAG_PREFIX}) with another start tick. The run starting at
     * {@code startTick} keeps its own, and other instances' and activities' mobs carry other keys. Mobs of a run that
     * kept no stats (practice, stats off) carry no key and are left alone.
     *
     * @return how many were discarded
     */
    public static int sweepStrayMobs(ServerLevel world, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dbsDimension,
                                     BlockPos dbsPos, long startTick, java.util.Collection<ChunkPos> chunks) {
        if (chunks.isEmpty()) {
            return 0;
        }
        String instance = net.ledok.arenas_ld.stats.RunStats.MOB_TAG_PREFIX
            + net.ledok.arenas_ld.stats.RunStats.instanceKeyPrefix(dbsDimension, dbsPos);
        String own = instance + startTick;
        int discarded = 0;
        for (ChunkPos chunk : chunks) {
            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(chunk.getMinBlockX(), world.getMinBuildHeight(),
                chunk.getMinBlockZ(), chunk.getMaxBlockX() + 1, world.getMaxBuildHeight(), chunk.getMaxBlockZ() + 1);
            for (net.minecraft.world.entity.LivingEntity mob : world.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                    box, entity -> !(entity instanceof net.minecraft.world.entity.player.Player) && entity.isAlive())) {
                boolean earlierRun = false;
                for (String tag : mob.getTags()) {
                    if (tag.startsWith(instance) && !tag.equals(own)) {
                        earlierRun = true;
                        break;
                    }
                }
                if (earlierRun) {
                    ArenasLdMod.LOGGER.info("Dungeon run at {}: discarding a {} an earlier run left at {}",
                        dbsPos, BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()), mob.blockPosition().toShortString());
                    ArenasLdMod.DUNGEON_MANAGER.unregisterMob(mob.getUUID());
                    mob.discard();
                    discarded++;
                }
            }
        }
        return discarded;
    }

    private static void releaseChunksForRun(ServerLevel world, DungeonRun run) {
        RunChunkTickets.release(world.getServer(), RunChunkTickets.owner(run.dbsDimension(), run.dbsPos()));
    }

    /**
     * The entrance may live in a different dimension than the DBS and its rooms, so
     * {@link #collectRunChunks} can't cover it — it is held separately in its own level.
     * Keeps run starts and reconnects from dropping players into an unloaded chunk.
     */
    private static @Nullable RunChunkTickets.HeldChunk entranceChunk(ServerLevel world, BlockPos dbsPos) {
        if (!(world.getBlockEntity(dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return null;
        }
        BlockPos entrance = dbs.getAbsoluteEntrancePos();
        if (entrance == null) {
            return null;
        }
        ServerLevel entranceLevel = world.getServer().getLevel(dbs.getEntranceDimension());
        if (entranceLevel == null) {
            entranceLevel = world;
        }
        return new RunChunkTickets.HeldChunk(entranceLevel.dimension(), new ChunkPos(entrance));
    }

    private static Set<ChunkPos> collectRunChunks(ServerLevel world, BlockPos dbsPos) {
        Set<ChunkPos> chunks = new HashSet<>();
        chunks.add(new ChunkPos(dbsPos));

        BlockEntity dbsBe = world.getBlockEntity(dbsPos);
        if (!(dbsBe instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return chunks;
        }
        if (dbs.getDungeonFileId() != null) {
            // A file dungeon: its rooms' boxes, doors, respawns and mob positions.
            net.ledok.arenas_ld.dungeon.file.FileDungeon file = dbs.fileDungeon();
            if (file != null) {
                chunks.addAll(file.chunks());
            }
            return chunks;
        }

        for (BlockPos roomPos : dbs.getRooms()) {
            chunks.add(new ChunkPos(roomPos));
            BlockEntity roomBe = world.getBlockEntity(roomPos);
            if (roomBe instanceof net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity roomController) {
                for (BlockPos spawnerPos : roomController.getSpawnerPositions()) {
                    chunks.add(new ChunkPos(spawnerPos));
                    // Where the mobs stand, which can be chunks away from the spawner block: a held
                    // chunk keeps run mobs loaded (an unloaded one reads as a dead mob, clearing the
                    // room) and is the only chunk of its 5x5 area where entities tick.
                    BlockEntity spawnerBe = world.getBlockEntity(spawnerPos);
                    List<BlockPos> spawnOffsets = spawnerBe instanceof net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity mobSpawner
                        ? mobSpawner.getEntityDefinition().spawnOffsets()
                        : spawnerBe instanceof DungeonBossSpawnerBlockEntity bossSpawner
                            ? bossSpawner.getEntityDefinition().spawnOffsets()
                            : List.of();
                    for (BlockPos offset : spawnOffsets) {
                        chunks.add(new ChunkPos(spawnerPos.offset(offset)));
                    }
                }
                for (BlockPos respawnPos : roomController.getRespawnPositions()) {
                    chunks.add(new ChunkPos(respawnPos));
                }
                for (BlockPos doorPos : roomController.getDoorPositions()) {
                    chunks.add(new ChunkPos(doorPos));
                }
                BlockPos protectPos = roomController.getProtectPos();
                if (protectPos != null) {
                    chunks.add(new ChunkPos(protectPos));
                }
            }
        }
        return chunks;
    }
}
