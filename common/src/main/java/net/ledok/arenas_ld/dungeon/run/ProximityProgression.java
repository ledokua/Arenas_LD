package net.ledok.arenas_ld.dungeon.run;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.ledok.arenas_ld.dungeon.file.FileDungeon;
import net.ledok.arenas_ld.dungeon.file.FileRoom;
import net.ledok.arenas_ld.dungeon.file.ProximitySpawner;
import net.ledok.arenas_ld.dungeon.proximity.ProximityDeaths;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine;
import net.ledok.arenas_ld.util.RunChunkTickets;
import net.ledok.arenas_ld.util.RunHudSync;
import net.ledok.arenas_ld.util.ServerTexts;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 4.63.0: proximity progression of a dungeon file run (docs/DUNGEON-FILES.md "Proximity progression"). No doors, no
 * lock-in, no room-entry teleport: the encounters are fought in the file's order, and the current one spawns when an
 * eligible party member stands in one of its trigger boxes long enough ({@link ProximityMachine}). The pack spawns all
 * at once ({@link ProximitySpawner}), is owned by the run like any room's mobs, and is never refilled. The run is won
 * only by the recorded death of the final encounter's boss ({@link ProximityDeaths}).
 *
 * <p>Every state change logs one {@code [proximity]} line (run, anchor, tick, encounter, transition, reason, eligible
 * players inside, spawn outcome, live mobs, summons).
 */
final class ProximityProgression {
    private ProximityProgression() {
    }

    // ── start ────────────────────────────────────────────────────────────────

    /** The proximity file a new (not practice) run of this source plays, or null. */
    static @Nullable FileDungeon proximityFile(RoomSource source) {
        return source instanceof RoomSource.File file && file.dungeon().file().isProximity() ? file.dungeon() : null;
    }

    /**
     * Why a proximity file can't start (its file check's first error, and the count), or null when it can. The same
     * check as {@code /arenasld dungeon check}, without the world part.
     */
    static @Nullable Component startError(MinecraftServer server, FileDungeon dungeon) {
        DungeonFileCheck.Report report = new DungeonFileCheck.Report();
        DungeonFileCheck.checkFile(dungeon.file(), mob -> {
            ResourceLocation key = ResourceLocation.tryParse(mob == null ? "" : mob.trim());
            return key != null && BuiltInRegistries.ENTITY_TYPE.containsKey(key);
        }, table -> true, report);
        List<DungeonFileCheck.Issue> errors = report.issues().stream()
            .filter(issue -> issue.severity() == DungeonFileCheck.Severity.ERROR).toList();
        if (errors.isEmpty()) {
            return null;
        }
        DungeonFileCheck.Issue first = errors.getFirst();
        ArenasLdMod.LOGGER.warn("[proximity] dungeon file {} can't start: {} error(s), first {}: {}", dungeon.id(),
            errors.size(), first.code(), first.english());
        return Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.invalid",
            "This dungeon's file %s has %s error(s) and can't start: %s (/arenasld dungeon check %s)",
            dungeon.id().toString(), errors.size(),
            Component.translatableWithFallback("message.arenas_ld.dungeon_file." + first.code(), first.english(),
                first.args().toArray()),
            dungeon.id().toString());
    }

    /** A new run's progress: the first encounter current, DORMANT. */
    static ProximityRun begin(DungeonRun run, FileDungeon dungeon) {
        ProximityRun progress = ProximityRun.start(dungeon.file().encounters().getFirst());
        log(run, dungeon.anchor(), run.startTick(), progress.current(), "-", "dormant", "run_start", 0, "-", 0, 0);
        return progress;
    }

    // ── tick ─────────────────────────────────────────────────────────────────

    static void tick(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                     DungeonBossSpawnerBlockEntity dbs) {
        ProximityRun progress = run.proximity();
        if (progress == null) {
            return;
        }
        FileDungeon dungeon = proximityFile(RoomSource.of(world, dbs));
        if (dungeon == null) {
            // The file went (unlinked, broken) or no longer says proximity: it can't be played on, and is no win.
            log(run, run.dbsPos(), world.getGameTime(), progress.current(), state(progress), "failed", "file_changed",
                0, "-", 0, 0);
            DungeonRunLifecycle.handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED,
                Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.file_changed",
                    "This dungeon's file no longer uses proximity progression; the run ends without a win."));
            return;
        }
        DungeonFile file = dungeon.file();
        ProximityMachine.Settings settings = file.proximity().settings();
        ProximityMachine machine = progress.machine();

        if (run.startButton() == DungeonRun.START_WAITING) {
            DungeonRunLifecycle.tickStartButton(world, run);
            return;
        }
        String key = progress.current();
        FileRoom room = key.isEmpty() ? null : dungeon.room(key);
        if (room == null || !file.encounters().contains(key)) {
            log(run, dungeon.anchor(), world.getGameTime(), key, state(progress), "failed", "encounter_missing", 0, "-",
                0, 0);
            DungeonRunLifecycle.handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED,
                Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.encounter_missing",
                    "The encounter %s is gone from this dungeon's file; the run ends without a win.", key));
            return;
        }
        boolean isFinal = key.equals(file.finalRoom());
        if (progress.takeRestore()) {
            log(run, dungeon.anchor(), world.getGameTime(), key, "saved", state(progress), "restored", 0, "-",
                progress.spawned().size(), 0);
        }
        if (!reconcile(world, controller, run, dungeon, room, progress, isFinal)) {
            return;
        }

        switch (machine.state()) {
            case DORMANT, WARNING, BLOCKED -> tickWaiting(world, controller, run, dungeon, room, progress, settings, isFinal);
            case ACTIVE -> tickActive(world, controller, run, dungeon, room, progress, isFinal);
            case FAILED -> fail(world, controller, run, dungeon, room, progress, "restored_failed");
            case CLEARED -> {
                // Only between a clear and the advance on the same tick; a save never holds it for long.
            }
        }
        if (DungeonRunLifecycle.stillPlaying(run) && run.proximity() == progress && RunHudSync.isSendTick(world)) {
            sendHud(world, run, dungeon, progress);
        }
    }

    /**
     * Keeps the run's state and its room's wave machine in step (both are saved, by different blocks, maybe at
     * different moments): a pack the room holds is the run's, and a pack the run spawned is put back in an idle room.
     *
     * @return false when the run ended
     */
    private static boolean reconcile(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                     FileDungeon dungeon, FileRoom room, ProximityRun progress, boolean isFinal) {
        ProximityMachine machine = progress.machine();
        if (machine.state() != ProximityMachine.State.ACTIVE && room.isActivated() && !room.isCleared()) {
            // The room has a live pack the run doesn't know about (saved after its spawn, the run before): adopt it,
            // never spawn a second one.
            List<UUID> mobs = List.copyOf(room.getAliveMobs());
            UUID boss = isFinal && !room.getBossMobs().isEmpty() ? room.getBossMobs().iterator().next() : null;
            for (UUID uuid : mobs) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
            String before = state(progress);
            progress.packSpawned(mobs, boss);
            machine.committed();
            log(run, dungeon.anchor(), world.getGameTime(), room.key(), before, "active", "adopted_room_pack", 0,
                "adopted", mobs.size(), 0);
            return true;
        }
        if (machine.state() == ProximityMachine.State.ACTIVE && !room.isActivated() && !room.isCleared()) {
            List<UUID> saved = progress.spawned();
            if (saved.isEmpty()) {
                fail(world, controller, run, dungeon, room, progress, "pack_lost");
                return false;
            }
            // The room went idle under the run (its block saved before the spawn): the saved pack is its wave again.
            // Its mobs that are really gone drop out once the entities have loaded.
            UUID boss = progress.boss();
            room.adoptPack(saved, boss != null && saved.contains(boss) ? List.of(boss) : List.of());
            for (UUID uuid : saved) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
            log(run, dungeon.anchor(), world.getGameTime(), room.key(), "active", "active", "readopted_saved_pack", 0,
                "adopted", saved.size(), 0);
        }
        return true;
    }

    private static void tickWaiting(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                    FileDungeon dungeon, FileRoom room, ProximityRun progress,
                                    ProximityMachine.Settings settings, boolean isFinal) {
        ProximityMachine machine = progress.machine();
        String before = state(progress);
        List<ServerPlayer> inside = new ArrayList<>();
        ProximityMachine.Settings asked = settings.minPlayers() > 1 ? settings.forStanding(standing(world, run).size()) : settings;
        ProximityMachine.Action action = machine.tick(asked, () -> {
            inside.clear();
            inside.addAll(eligibleInside(world, run, dungeon.anchor(), room.fileRoom()));
            return inside.size();
        });
        switch (action) {
            case NONE -> {
            }
            case WARN -> {
                log(run, dungeon.anchor(), world.getGameTime(), room.key(), before, state(progress), "presence",
                    inside.size(), "-", 0, 0);
                DungeonRunLifecycle.sendTelegraph(world, run, ProximitySpawner.markers(dungeon, room), settings.warningTicks());
                // The warning is local: those who walked in see "Get ready"; the rest of the party sees it on the HUD.
                List<UUID> uuids = inside.stream().map(Entity::getUUID).toList();
                net.ledok.arenas_ld.util.RunFeedback.toAll(world, uuids,
                    Component.translatable("title.arenas_ld.dungeon.get_ready").withStyle(ChatFormatting.YELLOW),
                    name(room).copy().withStyle(ChatFormatting.GOLD),
                    net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
            }
            case CANCEL -> {
                log(run, dungeon.anchor(), world.getGameTime(), room.key(), before, state(progress), "nobody_inside",
                    inside.size(), "-", 0, 0);
                DungeonRunLifecycle.sendTelegraph(world, run, ProximitySpawner.markers(dungeon, room), 0);
            }
            case RETRY -> log(run, dungeon.anchor(), world.getGameTime(), room.key(), before, state(progress),
                "retry_wait_over", 0, "-", 0, 0);
            case COMMIT -> commit(world, controller, run, dungeon, room, progress, settings, isFinal, inside.size());
        }
    }

    /** The spawn tick: the pack spawns all at once, or nothing does. */
    private static void commit(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                               FileDungeon dungeon, FileRoom room, ProximityRun progress,
                               ProximityMachine.Settings settings, boolean isFinal, int eligible) {
        ProximityMachine machine = progress.machine();
        double health = run.resolvedTierConfig().healthMultiplier() * run.partyHealthMultiplier();
        ProximitySpawner.Result result = ProximitySpawner.commit(world, dungeon, room, health, isFinal, run.testNoPayout());
        DungeonRunLifecycle.sendTelegraph(world, run, ProximitySpawner.markers(dungeon, room), 0);
        if (result.ok()) {
            List<UUID> mobs = result.uuids();
            for (UUID uuid : mobs) {
                ArenasLdMod.DUNGEON_MANAGER.registerMob(uuid, run);
            }
            room.adoptPack(mobs, result.bosses());
            UUID boss = isFinal ? result.bosses().getFirst() : null;
            progress.packSpawned(mobs, boss);
            machine.committed();
            if (isFinal) DungeonRunLifecycle.bossRoomReached(world, run); // once: a blocked spawn tries again first
            if (boss != null) {
                ProximityDeaths.watch(boss);
            }
            log(run, dungeon.anchor(), world.getGameTime(), room.key(), "warning", "active", "spawn_tick", eligible,
                result.outcome() + " " + mobs.size() + "/" + result.planned(), mobs.size(), 0);
            net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
                Component.translatable("title.arenas_ld.dungeon.go").withStyle(ChatFormatting.RED), null,
                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.6f);
            return;
        }
        boolean failed = machine.blocked(settings);
        log(run, dungeon.anchor(), world.getGameTime(), room.key(), "warning", state(progress), "spawn_tick", eligible,
            result.outcome() + " blocked=" + result.blocked().size() + " try=" + machine.blockedCount(), 0, 0);
        if (failed) {
            fail(world, controller, run, dungeon, room, progress, "spawn_" + result.outcome());
            return;
        }
        BlockPos example = result.blocked().isEmpty() ? room.getBlockPos() : result.blocked().getFirst();
        Component line = ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.dungeon.proximity.blocked",
            name(room), Math.max(1, result.blocked().size()), example.getX() + " " + example.getY() + " " + example.getZ(),
            (settings.retryTicks() + 19) / 20).withStyle(ChatFormatting.GOLD));
        DungeonRunLifecycle.broadcastToParty(world, run, line, null);
    }

    private static void tickActive(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                                   FileDungeon dungeon, FileRoom room, ProximityRun progress, boolean isFinal) {
        UUID boss = progress.boss();
        if (isFinal && boss != null && !progress.bossDied()) {
            ProximityDeaths.watch(boss);
            confirmBossDeath(world, run, dungeon, room, progress, boss);
        }
        room.refreshAliveMobs(world, () -> RunChunkTickets.entitiesLoaded(world,
            RunChunkTickets.owner(run.dbsDimension(), run.dbsPos())));
        // One wave: this only adds the straggler glow; nothing is ever refilled.
        room.tickWaveProgression(world, run.resolvedTierConfig(), run.partyHealthMultiplier());
        int summons = summons(room);
        progress.notePeakSummons(summons);
        if (!room.isCleared()) {
            return;
        }
        if (isFinal) {
            if (boss != null) {
                ProximityDeaths.unwatch(boss);
            }
            if (!progress.bossDied()) {
                // Gone without a recorded death (discarded, unloaded, moved away): never a win.
                log(run, dungeon.anchor(), world.getGameTime(), room.key(), "active", "failed", "boss_missing", 0, "-",
                    0, summons);
                DungeonRunLifecycle.handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED,
                    Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.boss_lost",
                        "The boss disappeared without dying; the run ends without a win."));
                return;
            }
            log(run, dungeon.anchor(), world.getGameTime(), room.key(), "active", "cleared", "boss_died", 0, "-", 0,
                progress.peakSummons());
            progress.machine().cleared();
            progress.advance("");
            if (!run.testNoPayout()) {
                DungeonRunLifecycle.payRoom(world, controller, run, room); // after the encounter counts as done
            }
            if (run.testNoPayout()) {
                ArenasLdMod.LOGGER.info("[proximity] WIN (testNoPayout, nothing paid) run={} anchor={} tick={} "
                    + "encounters={} players={}", runId(run), short3(dungeon.anchor()), world.getGameTime(),
                    progress.cleared(), run.participants().size());
                DungeonRunLifecycle.broadcastToParty(world, run, ServerTexts.withFallbacks(Component.translatable(
                    "message.arenas_ld.dungeon.proximity.test_win").withStyle(ChatFormatting.AQUA)), null);
            }
            DungeonRunLifecycle.handleWin(world, controller, run);
            return;
        }
        progress.machine().cleared();
        String next = next(dungeon.file(), progress, room.key());
        log(run, dungeon.anchor(), world.getGameTime(), room.key(), "active", "cleared",
            next.isEmpty() ? "pack_cleared_no_next" : "pack_cleared next=" + next, 0, "-", 0, progress.peakSummons());
        progress.advance(next);
        if (!run.testNoPayout()) {
            DungeonRunLifecycle.payRoom(world, controller, run, room); // after the encounter counts as done
        }
        if (next.isEmpty()) {
            // The final encounter is last in a checked file; a file changed mid-run could leave none.
            fail(world, controller, run, dungeon, room, progress, "no_next_encounter");
            return;
        }
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            null, null, net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 0.6f, 1.4f);
    }

    /**
     * Records the boss's death once it is certain: reported by the death hooks and the boss is no longer alive (a
     * death another mod cancels, a revive, does not count), or the boss is in the world at zero health.
     */
    private static void confirmBossDeath(ServerLevel world, DungeonRun run, FileDungeon dungeon, FileRoom room,
                                         ProximityRun progress, UUID boss) {
        Entity entity = world.getEntity(boss);
        boolean dead;
        if (ProximityDeaths.died(boss)) {
            dead = entity == null || !entity.isAlive();
            if (!dead) {
                ProximityDeaths.revoke(boss); // alive again: the reported death didn't happen
            }
        } else {
            // A boss whose own death code skips the vanilla hook still lies here at zero health for a moment.
            dead = entity instanceof LivingEntity living && !living.isRemoved() && living.isDeadOrDying();
        }
        if (dead) {
            progress.recordBossDeath();
            log(run, dungeon.anchor(), world.getGameTime(), room.key(), "active", "active", "boss_death_recorded", 0,
                "-", room.getAliveMobs().size(), summons(room));
        }
    }

    /** The encounter after {@code current}: the first one in the file's order that isn't cleared ("" when none). */
    static String next(DungeonFile file, ProximityRun progress, String current) {
        List<String> cleared = progress.cleared();
        for (String key : file.encounters()) {
            if (!key.equals(current) && !cleared.contains(key)) {
                return key;
            }
        }
        return "";
    }

    /** The encounter can't go on: the run ends without a win. */
    private static void fail(ServerLevel world, DungeonControllerBlockEntity controller, DungeonRun run,
                             FileDungeon dungeon, FileRoom room, ProximityRun progress, String reason) {
        String before = state(progress);
        progress.machine().fail();
        log(run, dungeon.anchor(), world.getGameTime(), room.key(), before, "failed", reason, 0, "-",
            room.getAliveMobs().size(), summons(room));
        DungeonRunLifecycle.handleLoss(world, controller, run, DungeonOutcome.LOSS_FORCED,
            Component.translatableWithFallback("message.arenas_ld.dungeon.proximity.failed",
                "%s could not start (%s); the run ends without a win.", name(room), reason));
    }

    // ── who counts ───────────────────────────────────────────────────────────

    /**
     * The run's eligible players whose feet are in one of the encounter's triggers: active participants (not downed,
     * disconnected or removed), online, alive, not on the ground ({@code RescueCompat}), not spectators, in the dungeon's
     * world.
     */
    static List<ServerPlayer> eligibleInside(ServerLevel world, DungeonRun run, BlockPos anchor, DungeonFile.Room room) {
        List<ServerPlayer> inside = standing(world, run);
        inside.removeIf(player -> !room.triggered(player.blockPosition().subtract(anchor)));
        return inside;
    }

    /** The run's players who can fight now, wherever in the dungeon's world they stand. */
    private static List<ServerPlayer> standing(ServerLevel world, DungeonRun run) {
        List<ServerPlayer> standing = new ArrayList<>();
        for (UUID uuid : run.activeParticipantUuids()) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null || player.level() != world || !player.isAlive() || run.isDowned(uuid)
                    || player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR
                    || net.ledok.arenas_ld.util.RescueCompat.isDown(player)) {
                continue;
            }
            standing.add(player);
        }
        return standing;
    }

    /** The pack's known summons (by their top summoner). */
    private static int summons(FileRoom room) {
        int summons = 0;
        for (UUID uuid : room.getAliveMobs()) {
            summons += net.ledok.arenas_ld.util.RunMinions.minionCount(uuid);
        }
        return summons;
    }

    // ── what players see ─────────────────────────────────────────────────────

    static Component name(FileRoom room) {
        String name = room.fileRoom().name();
        return Component.literal(name == null || name.isBlank() ? room.key() : name);
    }

    private static void sendHud(ServerLevel world, DungeonRun run, FileDungeon dungeon, ProximityRun progress) {
        FileRoom room = dungeon.room(progress.current());
        if (room == null) {
            return;
        }
        ProximityMachine machine = progress.machine();
        int total = dungeon.file().encounters().size();
        int cleared = progress.cleared().size();
        int bossHp = net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP;
        Component label = switch (machine.state()) {
            case WARNING -> Component.translatable("hud.arenas_ld.dungeon.proximity.warning", name(room),
                (machine.warningLeft() + 19) / 20);
            case BLOCKED -> Component.translatable("hud.arenas_ld.dungeon.proximity.blocked", name(room));
            case ACTIVE -> {
                bossHp = DungeonRunLifecycle.roomBossHpPercent(world, room);
                yield Component.translatable("hud.arenas_ld.dungeon.proximity.fight", name(room),
                    room.getAliveMobs().size());
            }
            default -> Component.translatable("hud.arenas_ld.dungeon.proximity.find", name(room), cleared, total);
        };
        DungeonRunLifecycle.sendRunHud(world, run, ServerTexts.withFallbacks(label), bossHp);
    }

    /** The staff status line: the encounter, its number and state. */
    static Component status(DungeonRun run, ProximityRun progress) {
        return Component.translatableWithFallback("status.arenas_ld.dungeon.proximity",
            "Encounter %s (%s cleared): %s", progress.current().isEmpty() ? "-" : progress.current(),
            progress.cleared().size(), state(progress));
    }

    /** Where a downed player comes back: the last cleared encounter with respawns, else the start room. */
    static @Nullable BlockPos respawn(RoomSource source, ProximityRun progress, BlockPos near) {
        if (!(source instanceof RoomSource.File file)) {
            return null;
        }
        List<String> cleared = progress.cleared();
        for (int i = cleared.size() - 1; i >= 0; i--) {
            FileRoom room = file.dungeon().room(cleared.get(i));
            if (room != null && !room.getRespawnPositions().isEmpty()) {
                return room.closestRespawnPos(near);
            }
        }
        FileRoom start = file.dungeon().room(file.dungeon().file().startRoom());
        return start != null && !start.getRespawnPositions().isEmpty() ? start.closestRespawnPos(near) : null;
    }

    /** The current encounter's room (for the loss path and the staff screens), or null. */
    static @Nullable FileRoom currentRoom(RoomSource source, ProximityRun progress) {
        return source instanceof RoomSource.File file && !progress.current().isEmpty()
            ? file.dungeon().room(progress.current()) : null;
    }

    // ── logs ─────────────────────────────────────────────────────────────────

    static String state(ProximityRun progress) {
        return progress.machine().state().id();
    }

    static String runId(DungeonRun run) {
        return run.dbsDimension().location() + "@" + short3(run.dbsPos()) + "#" + run.startTick();
    }

    private static String short3(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** One line per transition, for the server log. */
    static void log(DungeonRun run, BlockPos anchor, long tick, String encounter, String from, String to, String reason,
                    int eligible, String outcome, int roots, int summons) {
        ArenasLdMod.LOGGER.info("[proximity] run={} anchor={} tick={} encounter={} transition={}->{} reason={} "
                + "eligible={} outcome={} roots={} summons={}", runId(run), short3(anchor), tick,
            encounter.isEmpty() ? "-" : encounter, from, to, reason, eligible, outcome, roots, summons);
    }

    /** Server stop / run end: the run's boss is no longer watched. */
    static void forget(DungeonRun run) {
        ProximityRun progress = run.proximity();
        if (progress != null && progress.boss() != null) {
            ProximityDeaths.unwatch(progress.boss());
        }
    }

    /** For the debug command: the players inside the current encounter's triggers. */
    static List<String> insideNames(ServerLevel world, DungeonRun run, FileDungeon dungeon, ProximityRun progress) {
        FileRoom room = dungeon.room(progress.current());
        if (room == null) {
            return List.of();
        }
        return eligibleInside(world, run, dungeon.anchor(), room.fileRoom()).stream()
            .map(player -> player.getGameProfile().getName()).toList();
    }
}
