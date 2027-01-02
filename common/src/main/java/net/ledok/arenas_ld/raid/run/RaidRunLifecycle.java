package net.ledok.arenas_ld.raid.run;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.compat.PuffishSkillsCompat;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.run.DownedPlayer;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity.ControllerKey;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.ledok.arenas_ld.util.RunPartyTeams;
import net.ledok.arenas_ld.util.PlayerStatsStore;
import net.ledok.arenas_ld.util.RunChunkTickets;
import net.ledok.arenas_ld.util.RunHudSync;
import net.ledok.arenas_ld.util.RunMinions;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.ledok.arenas_ld.platform.ArenasPlatform;

/**
 * Static lifecycle helpers for {@link RaidRun}. Mirrors {@link net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle}.
 *
 * <p>This class lives in {@code raid.run} so it has package-private access to the
 * mutators on {@link RaidRun}. Controllers and spawners in other packages call into
 * the public surface here; they must never touch run mutators directly.
 *
 * <p>Methods are added as responsibilities migrate from
 * {@link net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity} into the lifecycle.
 */
public final class RaidRunLifecycle {

    public static final String BUSY_REASON = "arenas_ld:raid";

    private RaidRunLifecycle() {}

    /**
     * Locate the {@link RaidControllerBlockEntity} that owns the run in the given instance (spawner
     * dimension and position). Walks the registered controller set and returns the first one whose
     * {@code activeRuns} map contains the instance.
     */
    @Nullable
    public static RaidControllerBlockEntity findOwningController(MinecraftServer server, net.ledok.arenas_ld.activity.InstanceKey instance) {
        // Fast path: the hurt, lethal and block-break hooks ask this for every hit while a raid runs,
        // and the full walk costs one getBlockEntity per registered controller. The last owner found
        // is re-checked with the same containsKey test, so a stale entry only falls through to the walk.
        ControllerKey cached = OWNER_CACHE.get(instance);
        if (cached != null) {
            RaidControllerBlockEntity controller = ownerAt(server, cached, instance);
            if (controller != null) return controller;
        }
        for (ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            RaidControllerBlockEntity controller = ownerAt(server, key, instance);
            if (controller != null) {
                OWNER_CACHE.put(instance, key);
                return controller;
            }
        }
        // No owner: drop the entry so the cache only ever holds instances with a run.
        OWNER_CACHE.remove(instance);
        return null;
    }

    /**
     * Last controller seen owning each instance's run. Transient, never saved: an entry is only a
     * hint, validated on every read, so it needs no add/remove bookkeeping in the run lifecycle.
     * Concurrent because a few callers (API queries from other mods) may not be on the server thread.
     */
    private static final Map<net.ledok.arenas_ld.activity.InstanceKey, ControllerKey> OWNER_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** The controller at {@code key} if it is loaded and owns the run in {@code instance}, else null. */
    @Nullable
    private static RaidControllerBlockEntity ownerAt(MinecraftServer server, ControllerKey key,
                                                     net.ledok.arenas_ld.activity.InstanceKey instance) {
        ServerLevel level = server.getLevel(key.dimension());
        if (level == null) return null;
        BlockEntity be = level.getBlockEntity(key.pos());
        if (be instanceof RaidControllerBlockEntity controller
            && controller.getActiveRuns().containsKey(instance)) {
            return controller;
        }
        return null;
    }

    /** Convenience overload: the spawner at {@code spawnerPos} in {@code level}. */
    @Nullable
    public static RaidControllerBlockEntity findOwningController(ServerLevel level, BlockPos spawnerPos) {
        return findOwningController(level.getServer(), new net.ledok.arenas_ld.activity.InstanceKey(level.dimension(), spawnerPos));
    }

    /** Look up the live run in an instance across all loaded controllers. */
    @Nullable
    public static RaidRun findRun(MinecraftServer server, net.ledok.arenas_ld.activity.InstanceKey instance) {
        RaidControllerBlockEntity controller = findOwningController(server, instance);
        return controller == null ? null : controller.getActiveRuns().get(instance);
    }

    /** Resolve the dimension stored on the run, returning null if the server hasn't loaded it. */
    @Nullable
    public static ServerLevel resolveSpawnerLevel(MinecraftServer server, RaidRun run) {
        ResourceKey<Level> dim = run.spawnerDimension();
        return dim == null ? null : server.getLevel(dim);
    }


    // ─────────────────────────────────────────────────────────────────────────
    //  Raid timer boss bar (transient, lazily created)
    // ─────────────────────────────────────────────────────────────────────────

    /** RUN-kind HUD payload for the raid timer: countdown + boss HP row. */
    private static net.ledok.arenas_ld.packet.RunHudPayload raidHudPayload(RaidRun run, int bossHpPercent) {
        int raidTimeTicks = Math.max(0, run.resolvedTierConfig().raidTimeSeconds() * 20);
        return new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.RUN,
            Component.translatable("hud.arenas_ld.raid.objective"),
            Math.max(0, run.timerTicks()), raidTimeTicks, run.hardcoreEnabled(),
            Math.min(100, Math.max(0, bossHpPercent)));
    }

    /** CLOSE-kind HUD payload for the post-battle "returning home" countdown. */
    private static net.ledok.arenas_ld.packet.RunHudPayload closeHudPayload(RaidRun run) {
        return new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.CLOSE,
            Component.translatable("hud.arenas_ld.close"),
            Math.max(0, run.closeTimerTicks()), run.initialCloseTimerTicks(),
            run.hardcoreEnabled(), net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
    }

    /** Online, non-removed participants — the audience for the run HUD bar. */
    private static List<UUID> hudTargets(RaidRun run) {
        List<UUID> targets = new ArrayList<>();
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() != ParticipantStatus.REMOVED) {
                targets.add(entry.getKey());
            }
        }
        return targets;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Run lifecycle (driven by RaidControllerBlockEntity's tick loop).
    //  Mirrors DungeonRunLifecycle: the controller owns the tick + the run map;
    //  the RaidBossSpawnerBlockEntity is a passive arena/config holder.
    // ─────────────────────────────────────────────────────────────────────────

    private static final int DOWNED_RESPAWN_TICKS = 60;
    private static final int REGEN_INTERVAL_TICKS = 100;
    private static final int DEATH_TIME_PENALTY_TICKS = 10 * 20;

    /**
     * Per-tick entry point, called from the controller for each active run.
     * {@code world} is the SPAWNER's level (resolved from {@link RaidRun#spawnerDimension()}),
     * not the controller's.
     */
    public static void tick(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        if (run.phase() != RaidPhase.DONE && !RunChunkTickets.isHeld(chunkOwner(run))) {
            // A run restored after a restart: tickets aren't saved, so take them again.
            holdChunks(world, run);
            RunChunkTickets.markRestored(world.getServer(), chunkOwner(run));
        }
        net.ledok.arenas_ld.util.HomeChunks.tick(world.getServer(), run.returnPoints());
        switch (run.phase()) {
            case STARTING -> run.setPhase(RaidPhase.RUNNING);
            case RUNNING -> {
                if (!undecided(run)) {
                    // Won or lost, but its end failed on the way (a save from before 4.63.8): close it, without paying again.
                    enterClosing(world, controller, run);
                    return;
                }
                if (sourceFor(world, run) == null) {
                    // Audit L9: the Raid Boss Spawner was broken mid-run. With it went the entrance and the respawn
                    // points, so downed players could never come back (they stayed free spectators): end the raid, as
                    // arenas do when their spawner goes.
                    handleLoss(world, controller, run, "Raid spawner missing.");
                    return;
                }
                if (run.startButton() != RaidRun.START_NONE) {
                    tickBeforeBoss(world, controller, run); // 4.60.0: the boss waits for START
                } else {
                    tickRunning(world, controller, run);
                }
            }
            case CLOSING -> tickClosing(world, controller, run);
            case DONE -> {
                // Should already be removed from the controller.
            }
        }
    }

    /**
     * Where this run's boss and positions come from: the anchoring spawner's own setup or its linked raid file
     * (4.56.0, see RaidSource); null when the spawner block is gone.
     */
    @Nullable
    private static RaidSource sourceFor(ServerLevel world, RaidRun run) {
        return RaidSource.of(world, run.spawnerPos());
    }

    /**
     * Spawn the boss, scale it, teleport the party in, and wire the run's boss reference.
     * Reads arena geometry + mob definition from the (passive) spawner. Called by the
     * controller right after it creates and stores the run. A raid file with the START button
     * (4.60.0) brings the party in without the boss: the run waits for a press ({@link #pressStart}).
     */
    public static void startBattle(
            ServerLevel world,
            RaidRun run,
            List<ServerPlayer> players,
            RaidDifficulty difficulty,
            boolean hardcoreEnabled
    ) {
        if (players == null || players.isEmpty()) return;
        RaidSource spawner = sourceFor(world, run);
        if (spawner == null) return;
        if (spawner.unavailable() != null) {
            // launchRaidOnInstance refuses this; a file unloaded in between still spawns nothing.
            ArenasLdMod.LOGGER.error("Raid at {}: {}", run.spawnerPos(), spawner.unavailable().getString());
            return;
        }

        EntityDefinition entityDefinition = spawner.entity();
        Optional<EntityType<?>> entityTypeOpt = EntityType.byString(entityDefinition.mobId());
        if (entityTypeOpt.isEmpty()) {
            ArenasLdMod.LOGGER.error("Invalid mob ID in spawner at {}: {}", run.spawnerPos(), entityDefinition.mobId());
            return;
        }

        RaidDifficulty diff = difficulty != null ? difficulty : RaidDifficulty.NORMAL;
        long now = world.getGameTime();
        int raidTimeTicks = Math.max(0, run.resolvedTierConfig().raidTimeSeconds() * 20);
        boolean button = spawner.startButton();
        Entity boss = null;
        if (!button) {
            boss = spawnBoss(world, run, spawner, players.size(), players.get(0).getDisplayName());
            if (boss == null) {
                return;
            }
        }

        net.ledok.arenas_ld.util.RunLeftovers.RunKey leftoversKey = net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run);
        RaidControllerBlockEntity owningController = findOwningController(world.getServer(), run.instanceKey());
        for (ServerPlayer p : players) {
            run.addParticipant(new RunParticipant(
                p.getUUID(), p.getGameProfile().getName(), ParticipantStatus.ACTIVE, now));
            net.ledok.arenas_ld.util.RunIndex.index(net.ledok.arenas_ld.util.RunIndex.Mode.RAID, owningController, run.instanceKey(), p.getUUID());
            net.ledok.arenas_ld.util.RunLeftovers.enter(owningController, leftoversKey, p.getUUID());
            run.setReturnPoint(p.getUUID(), PlayerReturnPoint.capture(p, false));
            // Everyone is online now; the snapshot pays an offline winner their perks later.
            net.ledok.arenas_ld.util.EndRewardPerks.snapshot(run.perkSnapshots(), p.getUUID(), net.ledok.arenas_ld.util.EndRewardPerks.Mode.RAID);
            PlayerStatsStore.get(world.getServer()).recordRunStart(p.getUUID(), PlayerStatsStore.Mode.RAID);
        }
        if (raidTimeTicks > 0 && !button) {
            RunHudSync.send(world, hudTargets(run), raidHudPayload(run, 100));
        }

        ServerLevel entranceWorld = world.getServer().getLevel(spawner.entranceDimension());
        BlockPos absoluteEntrance = spawner.entrance();
        for (ServerPlayer player : players) {
            try {
                net.ledok.arenas_ld.util.RunPlayerSafety.secure(player);
                player.setGameMode(GameType.ADVENTURE);
                player.setHealth(player.getMaxHealth());
                if (entranceWorld != null) {
                    player.teleportTo(entranceWorld,
                        absoluteEntrance.getX() + 0.5, absoluteEntrance.getY(), absoluteEntrance.getZ() + 0.5,
                        player.getYRot(), player.getXRot());
                }
            } catch (RuntimeException | LinkageError e) {
                // As dungeons do: one failed teleport must not stop the start half-way for the others.
                ArenasLdMod.LOGGER.error("Failed to teleport {} into the raid at {}; relogging will pull them back into the run",
                    player.getGameProfile().getName(), run.spawnerPos(), e);
            }
            addToPartyTeam(world, run, player);
        }
        net.ledok.arenas_ld.util.HomeChunks.keep(world.getServer(), run.returnPoints());
        // Their spell summons left here by an earlier run go; this run's own and real pets stay.
        net.ledok.arenas_ld.util.RunLeftovers.startSweep(leftoversKey, players);
        // First runs only: the details key, /exit forfeits, the death penalty, hardcore.
        int briefingPenalty = raidTimeTicks > 0 ? resolveDeathTimePenaltyTicks(owningController) : 0;
        for (ServerPlayer player : players) {
            net.ledok.arenas_ld.util.RunBriefing.maybeSend(player, PlayerStatsStore.Mode.RAID, briefingPenalty,
                run.hardcoreEnabled(), net.ledok.arenas_ld.stats.RunDetails.runOf(player.getUUID()) != null);
        }

        if (button) {
            run.setStartButton(RaidRun.START_WAITING);
            holdChunks(world, run);
            ArenasLdMod.LOGGER.info("Raid at {} waits for START (boss {}, tier={}, players={})",
                run.spawnerPos(), entityDefinition.mobId(), diff, players.size());
            return;
        }
        bossArrives(world, run, boss);
        holdChunks(world, run);
        ArenasLdMod.LOGGER.info("Raid battle started at {} with boss {}, tier={}, players={}",
                run.spawnerPos(), entityDefinition.mobId(), diff, players.size());
    }

    /**
     * Creates, scales and places the run's boss and wires the run's boss reference; null (nothing spawned) when it
     * can't. {@code partySize} drives the per-player HP scale; {@code starter} is named in the server announcement.
     */
    private static @Nullable Entity spawnBoss(ServerLevel world, RaidRun run, RaidSource spawner, int partySize,
                                              Component starter) {
        EntityDefinition entityDefinition = spawner.entity();
        Optional<EntityType<?>> entityTypeOpt = EntityType.byString(entityDefinition.mobId());
        if (entityTypeOpt.isEmpty()) {
            ArenasLdMod.LOGGER.error("Invalid mob ID in spawner at {}: {}", run.spawnerPos(), entityDefinition.mobId());
            return null;
        }
        Component mobDisplayName = entityTypeOpt.get().getDescription();
        Entity boss = entityTypeOpt.get().create(world);
        if (!(boss instanceof LivingEntity livingBoss)) {
            ArenasLdMod.LOGGER.error("Failed to create entity from ID: {}", entityDefinition.mobId());
            return null;
        }
        net.ledok.arenas_ld.util.RunSplits.applyNbt(boss, entityDefinition.nbt());

        RaidTierConfig runTier = run.resolvedTierConfig();
        double healthMult = runTier.healthMultiplier();
        // Linear per-player HP scaling: each player beyond the first adds hpScalePerPlayer of base HP.
        double perPlayerMult = 1.0 + Math.max(0, partySize - 1) * runTier.hpScalePerPlayer();

        // Attack damage stays as configured: every hit on a raid player is already × the tier's damageMultiplier
        // (LivingEntityHooks.modifyPlayerHurtAmount). Scaling it here too made raids hit × tier² (4.36.3 fix).
        EntityEquipmentHelper.applyScaledAttributes(
            livingBoss, entityDefinition.attributes(), world.registryAccess(), healthMult, 1.0, perPlayerMult);
        EntityEquipmentHelper.applyAllEquipment(livingBoss, entityDefinition.equipment());

        livingBoss.heal(livingBoss.getMaxHealth());
        // Owned by the run: never let vanilla despawn or convert the boss.
        EntityEquipmentHelper.markRunMob(livingBoss);
        markRaidBoss(livingBoss, world, run.spawnerPos());
        net.ledok.arenas_ld.stats.RunStats.markBoss(livingBoss);
        net.ledok.arenas_ld.util.RunSplits.markRoot(livingBoss, entityDefinition.splitStrength());
        // Its minions get its health scaling. Damage to raid players is already multiplied by the tier for every
        // source, so minions get no attack-damage factor.
        net.ledok.arenas_ld.util.RunMinions.recordScale(livingBoss,
            spawner.scaleMinions() ? healthMult * perPlayerMult : 1.0, 1.0);
        String groupId = spawner.groupId();
        String teamName = groupId == null || groupId.isBlank() ? "arenas_ld" : groupId;
        Scoreboard scoreboard = world.getScoreboard();
        PlayerTeam team = scoreboard.getPlayerTeam(teamName);
        if (team == null) {
            team = scoreboard.addPlayerTeam(teamName);
            team.setAllowFriendlyFire(false);
        }
        scoreboard.addPlayerToTeam(livingBoss.getScoreboardName(), team);

        // A boss left behind by an earlier run (its chunk was unloaded when that run ended) must not
        // fight alongside this one.
        sweepStrayBosses(world, run.spawnerPos(), entityTypeOpt.get());

        Vec3 bossSpawnPos = EntityEquipmentHelper.resolveBossSpawnPos(run.spawnerPos(), entityDefinition.spawnOffsets());
        boss.moveTo(bossSpawnPos.x, bossSpawnPos.y, bossSpawnPos.z, 0, 0);
        if (!world.addFreshEntity(boss)) {
            var playersTeam = world.getScoreboard().getPlayersTeam(boss.getScoreboardName());
            if (playersTeam != null) world.getScoreboard().removePlayerFromTeam(boss.getScoreboardName(), playersTeam);
            return null;
        }
        world.getServer().getPlayerList().broadcastSystemMessage(Component.translatable(
            "message.arenas_ld.raid_start", starter, mobDisplayName).withStyle(ChatFormatting.GOLD), false);
        run.setBossRef(boss.getUUID(), world.dimension());
        run.setBossLastPos(boss.blockPosition());
        run.setRegenerationTickTimer(0);
        return boss;
    }

    /** Spawn drama: smoke burst at the boss and a title/sting for the party (those online). */
    private static void bossArrives(ServerLevel world, RaidRun run, Entity boss) {
        world.sendParticles(net.minecraft.core.particles.ParticleTypes.LARGE_SMOKE,
            boss.getX(), boss.getY() + 1.0, boss.getZ(), 40, 0.8, 1.0, 0.8, 0.02);
        for (UUID uuid : run.participants().keySet()) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null) continue;
            net.ledok.arenas_ld.util.RunFeedback.title(player,
                Component.translatable("title.arenas_ld.raid_start").withStyle(ChatFormatting.GOLD),
                boss.getType().getDescription().copy());
            net.ledok.arenas_ld.util.RunFeedback.sound(player,
                net.minecraft.sounds.SoundEvents.WITHER_SPAWN, 0.7f, 1.0f);
        }
    }

    // ---- START button (4.60.0, LeDok 2026-12-05) ----

    private static final String START_PREFIX = "raid_start/";
    private static final int START_COUNTDOWN_TICKS = 60;
    /** Who was sent the chat fallback for which raid (no click layer on their client); not saved. */
    private static final Map<UUID, BlockPos> START_CHAT_SENT = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean startHandlerRegistered;

    private static net.minecraft.resources.ResourceLocation startPromptId(RaidRun run) {
        return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID,
            START_PREFIX + Long.toUnsignedString(run.spawnerPos().asLong(), 36));
    }

    /** Registers the press handler of raid START prompts (once). */
    private static void registerStartHandler() {
        if (!startHandlerRegistered) {
            startHandlerRegistered = true;
            net.ledok.arenas_ld.util.RunPrompts.handle(START_PREFIX, (player, id) -> pressStart(player));
        }
    }

    /** With one life each: nobody still in the raid stands, and nobody down will respawn. */
    private static boolean partyOut(ServerLevel world, RaidRun run) {
        // Only participants still in the run count: a hardcore-dead player is REMOVED but may still be online (and alive,
        // back in survival), so they must not keep the run alive.
        boolean anyFighting = run.participants().values().stream().anyMatch(participant -> {
            if (participant.status() == ParticipantStatus.REMOVED) return false;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(participant.playerUuid());
            return player != null && player.isAlive() && !player.isSpectator();
        });
        return !anyFighting && run.downedPlayers().values().stream().allMatch(DownedPlayer::isOut);
    }

    /**
     * Before the boss: the party is in, the raid timer doesn't run. Waiting: once a second every active member sees START
     * (or one chat line) and the time left to press it ({@link #tickStartWait}); counting down: titles 3, 2, 1, then the
     * boss spawns. Downed and disconnected players are handled as
     * in the fight, and a run everyone left ends.
     */
    private static void tickBeforeBoss(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        registerStartHandler();
        tickDownedPlayers(world, controller, run);
        tickDisconnectedPlayers(world, controller, run);
        if (run.participants().values().stream().allMatch(p -> p.status() == ParticipantStatus.REMOVED)) {
            handleLoss(world, controller, run, "All players left before the boss.");
            return;
        }
        if (run.oneLife() && !run.downedPlayers().isEmpty() && partyOut(world, run)) {
            handleLoss(world, controller, run, "All players eliminated before the boss."); // nobody left to press START
            return;
        }
        if (run.startButton() == RaidRun.START_COUNTDOWN) {
            int left = run.startCountdown() - 1;
            run.setStartCountdown(left);
            if (left > 0) {
                if (left % 20 == 0) {
                    net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
                        Component.literal(String.valueOf(left / 20)).withStyle(ChatFormatting.YELLOW), null,
                        net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(), 0.8f, 1.2f);
                }
                return;
            }
            RaidSource spawner = sourceFor(world, run);
            Entity boss = spawner == null ? null : spawnBoss(world, run, spawner, run.finishPartySize(),
                Component.literal(run.ownerName()));
            if (boss == null) {
                handleLoss(world, controller, run, "The boss could not spawn after START.");
                return;
            }
            run.setStartButton(RaidRun.START_NONE);
            run.setBossSpawnTick(world.getGameTime()); // 4.61.0 (audit M7): the board's time starts here
            int raidTimeTicks = Math.max(0, run.resolvedTierConfig().raidTimeSeconds() * 20);
            run.setTimerTicks(raidTimeTicks); // in full: a death while waiting for START took time off it
            if (raidTimeTicks > 0) {
                RunHudSync.send(world, hudTargets(run), raidHudPayload(run, 100));
            } else {
                RunHudSync.hide(world, hudTargets(run)); // the START wait's countdown; a raid without a time limit has none
            }
            bossArrives(world, run, boss);
            holdChunks(world, run);
            ArenasLdMod.LOGGER.info("Raid at {}: START pressed, boss {} spawned", run.spawnerPos(), boss.getUUID());
            return;
        }
        if (!tickStartWait(world, controller, run) || !RunHudSync.isSendTick(world)) {
            return;
        }
        var prompt = net.ledok.arenas_ld.api.ArenasApi.Prompt.of(startPromptId(run),
            Component.translatable("prompt.arenas_ld.start.title"))
            .withSubtitle(Component.translatable("prompt.arenas_ld.raid_start.subtitle"));
        for (UUID uuid : run.participants().keySet()) {
            RunParticipant participant = run.participants().get(uuid);
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null || participant == null || participant.status() != ParticipantStatus.ACTIVE) {
                continue;
            }
            if (!net.ledok.arenas_ld.util.RunPrompts.show(player, prompt)
                    && !run.spawnerPos().equals(START_CHAT_SENT.put(uuid, run.spawnerPos()))) {
                // Audit L20: with fallbacks, for a client older than the START keys (4.60.0).
                player.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.raid.start_chat",
                    Component.translatable("message.arenas_ld.dungeon.start_chat.button").withStyle(style -> style
                        .withColor(ChatFormatting.GREEN).withBold(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                            net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, "/arenasld start"))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent(
                            net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                            Component.translatable("prompt.arenas_ld.raid_start.subtitle")))))));
            }
        }
    }

    /** Seconds before the end of the START wait at which the party is told in chat. */
    private static final List<Integer> START_WAIT_WARNINGS = List.of(60, 10);

    /**
     * Audit M11: an idle party can't hold the instance for ever. The time left to press START is on the HUD, chat tells
     * them at {@link #START_WAIT_WARNINGS}, and then the raid is lost. Offline players are waited for too: the clock
     * runs on. Without a limit ({@code raid_start_wait_seconds} 0) nothing is shown.
     *
     * @return false when the raid ended
     */
    private static boolean tickStartWait(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        int seconds = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().raid_start_wait_seconds;
        if (seconds <= 0) {
            return true;
        }
        run.setStartWaitTicks(run.startWaitTicks() + 1);
        int left = (int) Math.min(Integer.MAX_VALUE, seconds * 20L) - run.startWaitTicks();
        if (left <= 0) {
            broadcastToParty(world, run, net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable(
                "message.arenas_ld.raid.start_wait_over").withStyle(ChatFormatting.RED)), null);
            handleLoss(world, controller, run, "Nobody pressed START within " + seconds + " s.");
            return false;
        }
        if (left % 20 == 0 && START_WAIT_WARNINGS.contains(left / 20)) {
            broadcastToParty(world, run, net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable(
                "message.arenas_ld.raid.start_wait_warning", left / 20).withStyle(ChatFormatting.GOLD)), null);
            net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(), null, null,
                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
        }
        if (RunHudSync.isSendTick(world)) {
            RunHudSync.send(world, hudTargets(run), new net.ledok.arenas_ld.packet.RunHudPayload(
                net.ledok.arenas_ld.packet.RunHudPayload.Kind.RUN,
                net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("hud.arenas_ld.dungeon.press_start")),
                left, (int) Math.min(Integer.MAX_VALUE, seconds * 20L), run.hardcoreEnabled(),
                net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP));
        }
        return true;
    }

    /**
     * A party member pressed START (the button, or {@code /arenasld start}): a 3 s countdown, then the boss spawns and
     * the raid timer starts. Returns false when the player's raid isn't waiting for START.
     */
    public static boolean pressStart(ServerPlayer player) {
        var ref = net.ledok.arenas_ld.util.RunIndex.raid(player.server, player.getUUID(), false);
        RaidRun run = ref == null ? null : ref.run();
        RunParticipant participant = run == null ? null : run.participants().get(player.getUUID());
        // Audit L4: only while the fight is still to come (a run lost while waiting keeps its START state).
        if (run == null || run.phase() != RaidPhase.RUNNING || run.startButton() != RaidRun.START_WAITING
                || participant == null || participant.status() != ParticipantStatus.ACTIVE) {
            return false;
        }
        run.setStartButton(RaidRun.START_COUNTDOWN);
        run.setStartCountdown(START_COUNTDOWN_TICKS);
        var id = startPromptId(run);
        for (UUID uuid : run.participants().keySet()) {
            START_CHAT_SENT.remove(uuid);
            ServerPlayer member = player.server.getPlayerList().getPlayer(uuid);
            if (member != null) {
                net.ledok.arenas_ld.util.RunPrompts.hide(member, id);
                member.sendSystemMessage(net.ledok.arenas_ld.util.ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.dungeon.start_pressed",
                    player.getDisplayName()).withStyle(ChatFormatting.GOLD)));
            }
        }
        net.ledok.arenas_ld.util.RunFeedback.toAll(ref.runLevel(), run.participants().keySet(),
            Component.translatable("title.arenas_ld.dungeon.get_ready").withStyle(ChatFormatting.YELLOW), null,
            net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.8f, 0.9f);
        return true;
    }

    /**
     * Audit L4: one player is done with this run's START button (they left the run, disconnected, or the run ended):
     * the prompt is hidden on their client while the run still waits, and their chat-line mark goes, so a later wait
     * (this instance's next run, or this one after they reconnect) sends them the chat line again.
     *
     * @param player the player if online (null: only the mark goes)
     */
    private static void forgetStartPrompt(RaidRun run, UUID uuid, @Nullable ServerPlayer player) {
        START_CHAT_SENT.remove(uuid, run.spawnerPos());
        if (player != null && run.startButton() == RaidRun.START_WAITING) {
            net.ledok.arenas_ld.util.RunPrompts.hide(player, startPromptId(run));
        }
    }

    /** {@link #forgetStartPrompt} for every participant: the run ended. */
    private static void forgetStartPrompts(MinecraftServer server, RaidRun run) {
        for (UUID uuid : run.participants().keySet()) {
            forgetStartPrompt(run, uuid, server.getPlayerList().getPlayer(uuid));
        }
    }

    private static void tickRunning(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        // (The spawner used to be re-registered with the boss manager here, so a restart found the
        // raid again on its first tick; RunIndex indexes a saved run's players when it loads.)
        UUID bossUuid = run.bossUuid();
        ResourceKey<Level> bossDim = run.bossDimension();
        if (bossUuid == null || bossDim == null) {
            handleLoss(world, controller, run, "Boss reference was null.");
            return;
        }

        ServerLevel bossWorld = world.getServer().getLevel(bossDim);
        if (bossWorld == null) {
            handleLoss(world, controller, run, "Boss world was null.");
            return;
        }

        Entity bossEntity = bossWorld.getEntity(bossUuid);
        if (bossEntity != null && bossEntity.isRemoved() && !bossEntity.getRemovalReason().shouldDestroy()) {
            bossEntity = null; // unloaded to its chunk (or moved away), not dead
        }
        // Parts seen dying are dropped every tick (a dead part stays in the world for its death
        // animation), so a part that is not found later can be told apart from one that died.
        pruneDeadParts(bossWorld, run);
        if (bossEntity == null && !run.bossParts().isEmpty()
                && bossWorld.areEntitiesLoaded(bossChunk(run).chunk().toLong())) {
            // A split boss whose current part is really gone (its chunk's entities are loaded and it
            // is not there: it split, or died): a loaded part takes over. When no part is loaded
            // (after a restart, or parts in an unloaded chunk) the fight waits below instead of
            // dropping the unloaded parts, which would let the party win by killing one of them.
            if (promotePart(bossWorld, run, false)) {
                return;
            }
        }
        if (bossEntity == null) {
            if (waitForMissingBoss(world, bossWorld, controller, run)) {
                // The fight is paused (no timer, no regeneration) until the boss is back.
                tickDownedPlayers(world, controller, run);
                tickDisconnectedPlayers(world, controller, run);
            }
            return;
        }
        if (run.bossMissingSince() >= 0) {
            ArenasLdMod.LOGGER.info("Raid at {}: boss {} is loaded again after {} ticks, the fight goes on.",
                run.spawnerPos(), bossUuid, world.getGameTime() - run.bossMissingSince());
            run.setBossMissingSince(-1L);
            run.setBossMissingLoadedSince(-1L);
        }
        trackBoss(world, controller, run, bossEntity);

        if (!bossEntity.isAlive()) {
            if (net.ledok.arenas_ld.util.RunSplits.pendingSplit(bossEntity)) {
                return; // a dying split boss: its parts come when its death ends
            }
            // The current part is seen dead, so it can go even when the next part is not loaded yet
            // (that part is then waited for like a missing boss).
            if (run.bossParts().isEmpty() || !promotePart(bossWorld, run, true)) {
                handleWin(world, controller, run);
            }
            return;
        }

        // Everyone has left the run for good (hardcore deaths / forfeits past grace). End it now
        // instead of running the raid timer down with nobody inside.
        boolean anyRemaining = run.participants().values().stream()
            .anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (!anyRemaining) {
            bossEntity.discard();
            handleLoss(world, controller, run, "All players eliminated.");
            return;
        }

        RaidTierConfig runTier = run.resolvedTierConfig();
        int raidTimeTicks = Math.max(0, runTier.raidTimeSeconds() * 20);
        if (raidTimeTicks > 0) {
            int remaining = run.timerTicks() - 1;
            run.setTimerTicks(Math.max(0, remaining));
            updateRaidTimerBossBar(world, run, bossEntity);
            if (remaining <= 0) {
                bossEntity.discard();
                handleLoss(world, controller, run, "Time ran out.");
                return;
            }
        }

        Set<UUID> participantIds = run.participants().keySet();
        Map<UUID, DownedPlayer> downed = run.downedPlayers();
        boolean oneLife = run.oneLife();

        // Downs are detected through the lethal-damage hook in LivingEntityMixin; no health polling here.
        tickDownedPlayers(world, controller, run);
        tickDisconnectedPlayers(world, controller, run);

        // Out for good counts also when one life was switched off since (Prisms_LD failing in the middle of a run).
        if (oneLife || downed.values().stream().anyMatch(DownedPlayer::isOut)) {
            if (partyOut(world, run)) {
                bossEntity.discard();
                handleLoss(world, controller, run, "All players eliminated.");
                return;
            }
        }

        double regenPerPlayer = runTier.regenerationPerPlayer();
        if (regenPerPlayer > 0 && bossEntity instanceof LivingEntity livingBoss) {
            int nextRegen = run.regenerationTickTimer() + 1;
            if (nextRegen >= REGEN_INTERVAL_TICKS) {
                // HP per second for each player still in the run (downed ones too), healed every 5 s in one go.
                long players = run.participants().values().stream()
                    .filter(p -> p.status() != net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus.REMOVED).count();
                livingBoss.heal((float) (regenPerPlayer * Math.max(1, players) * REGEN_INTERVAL_TICKS / 20.0));
                run.setRegenerationTickTimer(0);
            } else {
                run.setRegenerationTickTimer(nextRegen);
            }
        }
    }

    /**
     * Whether the run's result is still open. A run is won or lost once: a second win or loss
     * (a run listener ending it again from inside the first) would pay, report and close twice.
     */
    private static boolean undecided(RaidRun run) {
        return run.outcome() == RaidOutcome.IN_PROGRESS
            && (run.phase() == RaidPhase.STARTING || run.phase() == RaidPhase.RUNNING);
    }

    static void handleWin(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        if (!undecided(run)) return;
        ArenasLdMod.LOGGER.info("Raid battle won at spawner {}", run.spawnerPos());
        run.setOutcome(RaidOutcome.WIN);
        run.setWinTick(world.getGameTime()); // 4.61.0 (audit M7): the board's time stops here, not at finalize
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.victory").withStyle(ChatFormatting.GREEN), null,
            net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);

        // The shared completion payout (also the dungeon's): wins counted, rolled, delivered, shown and recorded,
        // then the tier's reward commands (offline winners get their per-player commands on their next join).
        Set<UUID> rewardIds = run.lootEligibleUuids();
        net.ledok.arenas_ld.rewards.CompletionPayout.Win win = completionWin(world, controller, run);
        // Every step on its own (audit 2027-01-02, H1): whatever fails, the raid reaches its exit timer below.
        net.ledok.arenas_ld.util.Payouts.step("The raid's completion reward", () ->
            net.ledok.arenas_ld.rewards.CompletionPayout.payWinners(win, rewardIds, null));
        net.ledok.arenas_ld.util.Payouts.step("The raid's reward commands", () ->
            net.ledok.arenas_ld.rewards.CompletionPayout.runCommands(win, rewardIds));

        // Before enterClosing: with no close timer it finalizes and releases the run right away.
        fireRunResult(world, controller, run, ArenasApi.Outcome.WIN);
        enterClosing(world, controller, run);
    }

    /** This run's win, as the shared completion payout reads it. Raids have no practice mode. */
    static net.ledok.arenas_ld.rewards.CompletionPayout.Win completionWin(ServerLevel world,
                                                                        RaidControllerBlockEntity controller,
                                                                        RaidRun run) {
        // The controller's own base rolls when it has them, else the global completion_loot_rolls.
        return new net.ledok.arenas_ld.rewards.CompletionPayout.Win(world,
            net.ledok.arenas_ld.rewards.CompletionPayout.Mode.RAID, controller.activityId(), run.tier(),
            run.hardcoreEnabled(), run.runModifiers(), net.ledok.arenas_ld.util.RunSettings.of(controller).lootRolls(),
            run.resolvedTierConfig().rewards(), run.perkSnapshots(), run.runStatsOrNull(),
            Vec3.atCenterOf(run.spawnerPos()), false, run.rewardTable().get(controller.activityId()), run.startPartySize(),
            run.finishPartySize());
    }

    /**
     * Reports the finished run to {@code ArenasApi} run listeners. Unlike dungeons and arenas there is no practice
     * guard here because raids have no practice (test) run: every raid run is a real one.
     */
    private static void fireRunResult(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run,
                                      ArenasApi.Outcome outcome) {
        net.ledok.arenas_ld.activity.RunEvents.fire(controller, run.tier(), outcome,
            run.startTick(), world.getGameTime(), 0,
            run.participants());
    }

    static void handleLoss(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, String reason) {
        handleLoss(world, controller, run, reason, false);
    }

    /**
     * Ends the fight as a loss: no rewards, the boss discarded, then the exit timer.
     *
     * @param byStaff ended by staff ({@link #forceEnd}): players are told so, and it is reported as
     *                {@code Outcome.FORCED} instead of a loss
     */
    private static void handleLoss(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, String reason,
                                   boolean byStaff) {
        if (!undecided(run)) return;
        ArenasLdMod.LOGGER.info("Raid battle lost at spawner {}: {}", run.spawnerPos(), reason);
        run.setOutcome(byStaff ? RaidOutcome.LOSS_STAFF : RaidOutcome.LOSS_FORCED);
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.defeat").withStyle(ChatFormatting.RED), null,
            net.minecraft.sounds.SoundEvents.ANVIL_LAND, 0.6f, 0.7f);
        if (byStaff) {
            broadcastToParty(world, run, Component.translatable("message.arenas_ld.raid.ended_by_admin")
                .withStyle(ChatFormatting.RED), null);
        }

        discardBoss(world, run);

        fireRunResult(world, controller, run, byStaff ? ArenasApi.Outcome.FORCED : ArenasApi.Outcome.LOSS);
        enterClosing(world, controller, run);
    }

    /**
     * Staff ends one run ({@code ArenasApi.forceEnd}). A run still being fought is lost as
     * {@link #handleLoss} would (no rewards, boss discarded, the usual exit timer) but reported as
     * {@code Outcome.FORCED}; a run on its exit timer is closed now, keeping its result; a finished
     * run that was never released (an unreadable saved phase reads as DONE) is released without
     * being reported. Safe outside the controller's tick, on the server thread.
     *
     * @return whether the run was ended or closed
     */
    public static boolean forceEnd(MinecraftServer server, RaidControllerBlockEntity controller, RaidRun run) {
        if (controller.getActiveRuns().get(run.instanceKey()) != run) {
            return false; // already released
        }
        ServerLevel world = resolveSpawnerLevel(server, run);
        if (world == null) {
            // Its dimension is gone (a removed dimension mod): the controller never ticks it, so
            // release it now from the controller's level. Its boss can't be reached any more.
            if (!(controller.getLevel() instanceof ServerLevel home)) {
                return false;
            }
            if (undecided(run)) {
                run.setOutcome(RaidOutcome.LOSS_STAFF);
                fireRunResult(home, controller, run, ArenasApi.Outcome.FORCED);
            }
            finalizeRun(home, controller, run);
            return true;
        }
        switch (run.phase()) {
            case STARTING, RUNNING -> {
                if (!undecided(run)) {
                    return false; // being won or lost right now (a run listener calling back in)
                }
                handleLoss(world, controller, run, "Ended by an admin.", true);
            }
            case CLOSING -> finalizeRun(world, controller, run);
            case DONE -> finalizeRun(world, controller, run); // discards the boss too
        }
        return true;
    }

    /**
     * Discards the run's boss if it is loaded and alive (its minions go with it). A split boss part that is dying goes
     * too, without splitting (audit L13): its parts would come after the raid ended, with no run to own them.
     */
    private static void discardBoss(ServerLevel world, RaidRun run) {
        Entity bossEntity = loadedBoss(world.getServer(), run);
        if (bossEntity != null && (bossEntity.isAlive() || net.ledok.arenas_ld.util.RunSplits.pendingSplit(bossEntity))) {
            net.ledok.arenas_ld.util.RunSplits.discardWithoutSplit(bossEntity);
            ArenasLdMod.LOGGER.info("Despawned boss of the ended raid at {}.", run.spawnerPos());
        }
        ServerLevel bossWorld = run.bossDimension() != null ? world.getServer().getLevel(run.bossDimension()) : null;
        for (UUID part : List.copyOf(run.bossParts())) {
            Entity entity = bossWorld != null ? bossWorld.getEntity(part) : null;
            if (entity != null && (entity.isAlive() || net.ledok.arenas_ld.util.RunSplits.pendingSplit(entity))) {
                net.ledok.arenas_ld.util.RunSplits.discardWithoutSplit(entity);
            }
            run.removeBossPart(part);
        }
    }

    /**
     * A split boss's current part is gone: the next part (a loaded one first) becomes the boss. Dead parts are
     * dropped. False when no part can take over: none is left (the whole boss is dead), or, with
     * {@code allowUnloaded} false, none is loaded. A part that is not loaded is never treated as dead: it may be
     * saved to its chunk (after a restart, or a chunk unload) and come back.
     *
     * @param allowUnloaded whether a part that is not loaded may take over (only when the current part was seen
     *                      dead, so nothing is lost by dropping it; the new one is then waited for)
     */
    private static boolean promotePart(ServerLevel bossWorld, RaidRun run, boolean allowUnloaded) {
        UUID next = null;
        Entity nextEntity = null;
        for (UUID uuid : List.copyOf(run.bossParts())) {
            Entity entity = bossWorld.getEntity(uuid);
            if (entity != null && !entity.isAlive() && !net.ledok.arenas_ld.util.RunSplits.pendingSplit(entity)) {
                run.removeBossPart(uuid);
                continue;
            }
            if (next == null || (nextEntity == null && entity != null)) {
                next = uuid;
                nextEntity = entity;
            }
        }
        if (next == null || (nextEntity == null && !allowUnloaded)) {
            return false;
        }
        UUID previous = run.bossUuid();
        run.removeBossPart(next);
        if (!allowUnloaded && previous != null && !previous.equals(run.splitRef())) {
            // The current part is not found but wasn't seen dying (it split, or died, in view):
            // it may be unloaded with its chunk, so it stays one of the parts.
            run.addBossPart(previous);
        }
        run.setBossRef(next, bossWorld.dimension());
        if (nextEntity != null) {
            // Its chunk is where it is waited for if it unloads before the next tracking pass.
            run.setBossLastPos(nextEntity.blockPosition());
        }
        // An unloaded part keeps the dead part's last position, which says nothing about where it is:
        // waitForMissingBoss must not take that chunk being loaded as this part being gone.
        run.setBossPosUnseen(nextEntity == null);
        net.ledok.arenas_ld.util.DebugLog.log("raid at {}: split boss part {} takes over ({} more, loaded: {})",
            run.spawnerPos(), next, run.bossParts().size(), nextEntity != null);
        return true;
    }

    /**
     * Drops the parts of a split boss that are loaded and dead. Run every tick: a dead part stays in the
     * world for its death animation, so this sees every part killed while loaded, and a part that is not
     * found later is one that is unloaded, not one that died.
     */
    private static void pruneDeadParts(ServerLevel bossWorld, RaidRun run) {
        if (run.bossParts().isEmpty()) {
            return;
        }
        for (UUID uuid : List.copyOf(run.bossParts())) {
            Entity entity = bossWorld.getEntity(uuid);
            if (entity != null && !entity.isAlive() && !net.ledok.arenas_ld.util.RunSplits.pendingSplit(entity)) {
                run.removeBossPart(uuid);
            }
        }
    }

    /** A run slime split ({@link net.ledok.arenas_ld.util.RunSplits}): a part of a raid's boss joins its parts. */
    public static void onSplitPart(ServerLevel level, UUID parent, LivingEntity part) {
        for (ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            ServerLevel controllerLevel = level.getServer().getLevel(key.dimension());
            if (controllerLevel == null || !(controllerLevel.getBlockEntity(key.pos()) instanceof RaidControllerBlockEntity controller)) {
                continue;
            }
            for (RaidRun run : controller.getActiveRuns().values()) {
                if (parent.equals(run.bossUuid()) || run.bossParts().contains(parent)) {
                    run.removeBossPart(parent);
                    run.markBossSplit();
                    if (parent.equals(run.bossUuid())) {
                        run.setSplitRef(parent); // the current part died splitting: it is not kept as a part
                    }
                    run.addBossPart(part.getUUID());
                    markRaidBoss(part, level, run.spawnerPos());
                    controller.setChanged();
                    return;
                }
            }
        }
    }

    /** The run's boss when it is loaded; an in-memory lookup that never loads a chunk. */
    private static @Nullable Entity loadedBoss(MinecraftServer server, RaidRun run) {
        UUID bossUuid = run.bossUuid();
        ResourceKey<Level> bossDim = run.bossDimension();
        if (bossUuid == null || bossDim == null) {
            return null;
        }
        ServerLevel bossWorld = server.getLevel(bossDim);
        return bossWorld == null ? null : bossWorld.getEntity(bossUuid);
    }

    /**
     * Transition a finished battle into the CLOSING grace phase. Players linger for
     * {@code controller.getCloseTimerSeconds()} before being teleported out by
     * {@link #finalizeRun}. The raid-timer bar is swapped for a close-timer bar.
     */
    private static void enterClosing(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        forgetStartPrompts(world.getServer(), run); // audit L4: a run lost while waiting for START
        run.setPhase(RaidPhase.CLOSING);
        net.ledok.arenas_ld.util.RescueCompat.standUp(world.getServer(), run.participants().keySet());
        int closeTicks = Math.max(0, controller.getCloseTimerSeconds() * 20);
        run.setInitialCloseTimerTicks(closeTicks);
        run.setCloseTimerTicks(closeTicks);
        if (closeTicks > 0) {
            // Swap the raid timer for the close countdown right away, not on the next second tick.
            RunHudSync.send(world, hudTargets(run), closeHudPayload(run));
        }
        // No grace configured, or nobody left to wait for (e.g. a hardcore wipe) — finalize now
        // instead of ticking through an empty close timer.
        boolean anyRemaining = run.participants().values().stream()
            .anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (closeTicks <= 0 || !anyRemaining) {
            finalizeRun(world, controller, run);
            return;
        }
        sendExitPrompt(world, run);
    }

    /** Offers each remaining participant a clickable "[Exit Now]" to skip the close timer. */
    private static void sendExitPrompt(ServerLevel world, RaidRun run) {
        net.minecraft.network.chat.MutableComponent button = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.run.exit_button"),
            0x55FF55,
            "/exit",
            Component.translatable("message.arenas_ld.run.exit_hover"));
        Component line = Component.translatable("message.arenas_ld.run.exit_prompt").append(button);
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() == ParticipantStatus.REMOVED) continue;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null) {
                player.sendSystemMessage(line);
            }
        }
    }

    /**
     * Pulls a single player out of their raid before its shared timers elapse. Mirrors
     * {@code DungeonRunLifecycle#exitEarly}:
     * <ul>
     *   <li>CLOSING — the battle already ended; they skip the close-timer wait.</li>
     *   <li>STARTING/RUNNING — a voluntary mid-run forfeit: they're sent home and removed (no
     *       rewards), and the raid goes on for the rest of the party, or is lost next tick if
     *       nobody is left in it.</li>
     * </ul>
     *
     * @return true if the player was in a raid and was removed; false otherwise.
     */
    public static boolean exitEarly(net.minecraft.server.MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        for (RaidControllerBlockEntity.ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            ServerLevel world = server.getLevel(key.dimension());
            if (world == null) continue;
            if (!(world.getBlockEntity(key.pos()) instanceof RaidControllerBlockEntity controller)) continue;
            for (RaidRun run : controller.getActiveRuns().values()) {
                if (run.phase() == RaidPhase.DONE) continue;
                RunParticipant participant = run.participants().get(uuid);
                if (participant == null || participant.status() == ParticipantStatus.REMOVED) continue;
                // The run lives in its spawner's dimension, which needn't be the controller's: using
                // the controller's level here looked the spawner up (loading a chunk) at the right
                // coordinates in the wrong dimension, and finalize then missed it.
                ServerLevel runWorld = server.getLevel(run.spawnerDimension());
                if (runWorld == null) runWorld = world;
                return net.ledok.arenas_ld.util.RunExit.leave(server, player, exitAdapter(runWorld, controller, run));
            }
        }
        return false;
    }

    /**
     * This raid seen by {@link net.ledok.arenas_ld.util.RunExit}, the shared one-player way out. The
     * raid's own part: its lobby lives on during the run, so a player out for good leaves it there.
     *
     * @param world the run's spawner level (the controller's if that dimension is gone)
     */
    private static net.ledok.arenas_ld.util.RunExit.Adapter exitAdapter(ServerLevel world, RaidControllerBlockEntity controller,
                                                                       RaidRun run) {
        return new net.ledok.arenas_ld.util.RunExit.Adapter() {
            @Override public String mode() { return "raid"; }
            @Override public Map<UUID, RunParticipant> participants() { return run.participants(); }
            @Override public boolean ended() { return run.phase() == RaidPhase.CLOSING; }
            @Override public long now() { return world.getGameTime(); }
            @Override public PlayerReturnPoint returnPoint(UUID player) { return run.returnPoints().get(player); }
            @Override public void forgetReturnPoint(UUID player) { run.removeReturnPoint(player); }
            @Override public void markRemoved(UUID player, long now) {
                RunParticipant participant = run.participants().get(player);
                if (participant != null) {
                    run.updateParticipant(participant.withStatus(ParticipantStatus.REMOVED, now));
                }
                run.clearDowned(player);
                run.clearDisconnected(player);
                forgetStartPrompt(run, player, world.getServer().getPlayerList().getPlayer(player)); // audit L4
            }
            @Override public String busyReason() { return BUSY_REASON; }
            @Override public void leavePartyTeam(String playerName) { removeFromPartyTeam(world, run, playerName); }
            @Override public net.ledok.arenas_ld.util.RunLeftovers.RunKey leftoversKey() {
                return net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run);
            }
            // Out of the run for good: out of its lobby too, so they can join or make another one now.
            @Override public void leftForGood(UUID player) { controller.dropFromRunningLobby(run, player); }
            @Override public void finishRun() { finalizeRun(world, controller, run); }
        };
    }

    private static void tickClosing(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        run.setCloseTimerTicks(run.closeTimerTicks() - 1);
        updateCloseTimerBossBar(world, run);
        if (run.closeTimerTicks() <= 0) {
            finalizeRun(world, controller, run);
        }
    }

    private static void updateCloseTimerBossBar(ServerLevel world, RaidRun run) {
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        RunHudSync.tickSend(world, hudTargets(run), closeHudPayload(run));
    }

    /** Teleport players back to their captured return points and tear down the run's transient state. */
    static void finalizeRun(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        // Whatever ended the run, its boss must not outlive it (a loss already discarded it; a won
        // boss is dead). One not loaded now is swept by the next battle here.
        discardBoss(world, run);
        forgetStartPrompts(world.getServer(), run); // audit L4 (a run closed without enterClosing, e.g. by staff)
        for (UUID uuid : run.participants().keySet()) {
            // Players return to where they were when the run started (captured on entry).
            restoreToReturnPoint(world, run, uuid);
        }
        teardownPartyTeam(world, run);

        RunHudSync.hide(world, hudTargets(run));
        run.setPhase(RaidPhase.DONE);
        RunChunkTickets.release(world.getServer(), chunkOwner(run));
        run.setHeldBossChunk(null);
        // Notify the controller LAST: onRaidEnded removes the run from activeRuns and
        // releases the instance, so everything above must have run first.
        notifyController(world, controller, run, run.outcome() == RaidOutcome.WIN);
    }

    /**
     * Send a single participant back to their captured return point, restoring their previous
     * game mode. If the player is offline, queue a pending restore so they're moved on next login.
     */
    private static void restoreToReturnPoint(ServerLevel world, RaidRun run, UUID uuid) {
        sendHome(world, run, uuid);
        // Then what they leave behind: summons go, pets and thrown items follow them home.
        net.ledok.arenas_ld.util.RunLeftovers.left(world.getServer(), uuid, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run));
    }

    private static void sendHome(ServerLevel world, RaidRun run, UUID uuid) {
        // No captured entry point means there's nothing to restore — e.g. a player already sent
        // out on hardcore death (whose return point was consumed). Don't touch their game mode.
        PlayerReturnPoint rp = run.returnPoints().get(uuid);
        if (rp == null) return;
        // Offline at run end / forfeit: persisted, and they're sent home on next login.
        net.ledok.arenas_ld.util.ReturnPoints.sendHome(world.getServer(), uuid, rp);
    }

    /** Tell the controller the run ended so it records the leaderboard and releases the instance. */
    private static void notifyController(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, boolean wasWin) {
        // 4.61.0 (audit M8): only players who were still in the run when it was won, as arenas and dungeons do
        // (forfeited, timed-out or removed players get no rewards, so no board entry or place line either).
        List<String> names = run.participants().values().stream()
            .filter(p -> onBoard(run, p)).map(RunParticipant::playerName).toList();
        // 4.61.0 (audit M7): from the boss's arrival to the win, not to the end of the close timer.
        int elapsed = (int) Math.min(Integer.MAX_VALUE, run.fightTicks(world.getGameTime()) / 20L);
        RaidDifficulty diff = RaidDifficulty.from(run.tier());
        java.util.Map<String, net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement> placements =
            controller.onRaidEnded(run.instanceKey(), wasWin, diff, new ArrayList<>(names), elapsed);
        // The raid has no win chat line of its own: each winner on the board gets their place as one line (4.47.0).
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (!onBoard(run, entry.getValue())) continue;
            net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement placement = placements.get(entry.getValue().playerName());
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(entry.getKey());
            Component line = placement == null ? null : placement.describe(run.tier());
            if (player != null && line != null) {
                player.sendSystemMessage(line);
            }
        }
    }

    /**
     * 4.61.0 (audit M8): whether a participant goes on the leaderboard: still in the run, or out of it only after the
     * win (an Exit during the close timer marks them REMOVED, but they won and were paid).
     */
    private static boolean onBoard(RaidRun run, RunParticipant participant) {
        return participant.isEligibleForLoot()
            || run.winTick() >= 0 && participant.lastSeenTick() >= run.winTick();
    }

    // ── Per-player handlers (called from mixins/manager via spawner shims) ──────

    public static void handlePlayerDown(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;
        if (player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) return;
        if (run.downedPlayers().containsKey(player.getUUID())) return;

        if (run.downedPlayers().isEmpty()) {
            // Audit L12: the first one down can't take a shared respawn mark that passed before they fell (one the
            // fight's tick skipped while nobody was down).
            run.setRespawnWaveCheckedAt(world.getGameTime() - run.startTick());
        }
        run.updateParticipant(participant.downed(world.getGameTime()));
        run.setRespawnWaveTicks(net.ledok.arenas_ld.util.RespawnDelays.raidWave(resolveRespawnTimeTicks(controller)));
        player.setHealth(1.0F);
        player.setGameMode(GameType.SPECTATOR);
        int timerBefore = run.timerTicks();
        run.setTimerTicks(Math.max(0, run.timerTicks() - resolveDeathTimePenaltyTicks(controller)));
        run.setDowned(new DownedPlayer(player.getUUID(), ownRespawnWait(controller, participant.deaths())));
        // Watching a teammate, or held near where they fell (not a free spectator).
        net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
        // Who took them down, what it cost the timer, when they are back (the shared respawn clock included).
        player.sendSystemMessage(net.ledok.arenas_ld.util.DownedRecap.line(player,
            Component.translatable("message.arenas_ld.raid.you_are_downed"), timerBefore - run.timerTicks(),
            Math.max(0, respawnTicksLeft(world.getGameTime(), run, player.getUUID())), run.runStatsOrNull() != null));
    }

    /**
     * Audit L11: whether a lethal hit on this run's player comes after the fight (the close timer). Nobody is downed then
     * (no respawn countdown runs any more, so they'd stay a spectator to the end): {@link #standUpAfterFight} instead.
     */
    public static boolean fightOver(RaidRun run) {
        return run.phase() == RaidPhase.CLOSING || run.phase() == RaidPhase.DONE;
    }

    /**
     * Audit L11: a lethal hit, or a reconnect, after the fight: the player is back on their feet at the nearest respawn
     * point (full health, as from downed) and waits out the close timer with the others. With the spawner gone there is
     * no respawn point: they go home now, as by Exit Now (no forfeit; the result and its rewards stand).
     */
    public static void standUpAfterFight(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run,
                                         ServerPlayer player) {
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant != null && participant.status() != ParticipantStatus.REMOVED) {
            if (respawnAtEntrance(world, run, player)) {
                run.clearDowned(player.getUUID());
            } else {
                net.ledok.arenas_ld.util.RunExit.leave(world.getServer(), player, exitAdapter(world, controller, run));
            }
        }
        if (player.getHealth() <= 0.0F) {
            player.setHealth(player.getMaxHealth()); // the death is cancelled: never left at 0 health
        }
    }

    public static void handlePlayerDisconnect(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        // Not a participant, or already removed past the grace window: nothing to track.
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;
        forgetStartPrompt(run, player.getUUID(), player); // audit L4: shown again (or the chat line) on their return

        // Every player is disconnected when the server stops: that is no rage-quit, so it neither
        // counts towards a hardcore death (wiping every hardcore raid on restart) nor costs time.
        boolean serverStopping = !world.getServer().isRunning();
        run.markDisconnected(player.getUUID(), world.getGameTime());
        // One life each (4.62.2): held like anyone who drops, costs no time, and they return with the health they left with.
        boolean hardcoreAway = run.oneLife() && !serverStopping && !run.downedPlayers().containsKey(player.getUUID());
        if (hardcoreAway) {
            run.markHardcoreAway(player.getUUID());
        }
        controller.setChanged(); // after the last tick at shutdown, so it reaches the save
        if (!run.downedPlayers().containsKey(player.getUUID())) {
            run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, world.getGameTime()));
            if (run.resolvedTierConfig().raidTimeSeconds() > 0 && !serverStopping && !hardcoreAway) {
                run.setTimerTicks(Math.max(0, run.timerTicks() - resolveDeathTimePenaltyTicks(controller)));
            }
            run.setDowned(new DownedPlayer(player.getUUID(), ownRespawnWait(controller, participant.deaths())));
        }
        int graceSeconds = Math.max(0, controller.getDisconnectGraceTicks() / 20);
        broadcastToParty(world, run, Component.translatable(
            "message.arenas_ld.raid.party_disconnected", participant.playerName(), graceSeconds)
            .withStyle(ChatFormatting.YELLOW), player.getUUID());
    }

    public static void handlePlayerReconnect(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null) return;

        boolean hardcoreAway = run.isHardcoreAway(player.getUUID());
        run.clearDisconnected(player.getUUID());

        // Stayed offline past the disconnect-grace window: tickDisconnectedPlayers already
        // dropped them from the run. Don't revive them as a participant — send them back to
        // their entry point (restoring their previous game mode) so they aren't stranded as a
        // spectator inside the arena.
        if (participant.status() == ParticipantStatus.REMOVED) {
            run.clearDowned(player.getUUID());
            restoreToReturnPoint(world, run, player.getUUID());
            return;
        }
        // 4.60.4 (audit H3): BusyLib keeps busy marks in memory only; after a restart they're gone. Still in the run:
        // busy again, so other activities (Duels, lobbies) can't pull them out mid-fight. Dungeons always did this.
        BusyStateCompat.setBusy(player.getUUID(), BUSY_REASON);
        if (run.phase() == RaidPhase.CLOSING) {
            // Audit L11: back after the fight: no respawn countdown runs any more, so not downed again.
            standUpAfterFight(world, controller, run, player);
            broadcastToParty(world, run, Component.translatable(
                "message.arenas_ld.raid.party_reconnected", participant.playerName())
                .withStyle(ChatFormatting.GREEN), player.getUUID());
            return;
        }

        DownedPlayer downed = run.downedPlayers().get(player.getUUID());
        if (hardcoreAway && downed != null && !downed.isOut()) {
            // One life each, back in time: into the fight at once, with the health they left with (as in dungeons), so a
            // relog at low health can't replace a death by a respawn.
            float health = player.getHealth();
            if (respawnAtEntrance(world, run, player)) {
                run.clearDowned(player.getUUID());
                player.setHealth(Math.clamp(health, 1.0F, player.getMaxHealth()));
                broadcastToParty(world, run, Component.translatable(
                    "message.arenas_ld.raid.party_reconnected", participant.playerName())
                    .withStyle(ChatFormatting.GREEN), player.getUUID());
                return;
            }
        }
        if (downed == null) {
            downed = new DownedPlayer(player.getUUID(), ownRespawnWait(controller, participant.deaths()));
            run.setDowned(downed);
        }
        player.setGameMode(GameType.SPECTATOR);
        player.setHealth(player.getMaxHealth());
        if (downed.isReadyToRespawn() && respawnClockFires(world, controller, run, false)
                && respawnAtEntrance(world, run, player)) {
            run.clearDowned(player.getUUID());
        } else {
            net.ledok.arenas_ld.util.DownedSpectators.rejoined(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
        }
        broadcastToParty(world, run, Component.translatable(
            "message.arenas_ld.raid.party_reconnected", participant.playerName())
            .withStyle(ChatFormatting.GREEN), player.getUUID());
    }

    public static void handlePlayerHardcoreDeath(ServerLevel world, RaidRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;

        if (run.downedPlayers().get(player.getUUID()) instanceof DownedPlayer downed && downed.isOut()) return;

        // One life each: out of the fight for good, but still in the raid. They watch the party and, if it wins,
        // are revived at the end (return point: game mode, full health) and get the rewards like everyone.
        run.updateParticipant(participant.downed(world.getGameTime()));
        run.setDowned(DownedPlayer.out(player.getUUID()));
        player.setHealth(1.0F);
        player.setGameMode(GameType.SPECTATOR);
        net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
        player.sendSystemMessage(net.ledok.arenas_ld.util.RescueCompat.outMessage(run.hardcoreEnabled()));
        broadcastToParty(world, run, net.ledok.arenas_ld.util.RescueCompat.outPartyMessage(run.hardcoreEnabled(),
            participant.playerName()), player.getUUID());
    }

    private static void tickDownedPlayers(ServerLevel world, @Nullable RaidControllerBlockEntity controller, RaidRun run) {
        if (run.downedPlayers().isEmpty()) {
            run.setRespawnWaveCheckedAt(world.getGameTime() - run.startTick()); // audit L12: nobody waits on a mark
            return;
        }
        run.setRespawnWaveTicks(net.ledok.arenas_ld.util.RespawnDelays.raidWave(resolveRespawnTimeTicks(controller)));
        boolean clockFires = respawnClockFires(world, controller, run, true);

        for (UUID uuid : new ArrayList<>(run.downedPlayers().keySet())) {
            DownedPlayer downed = run.downedPlayers().get(uuid);
            if (downed == null) continue;
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null) {
                run.setDowned(downed.tick());
                continue;
            }
            player.setDeltaMovement(0, 0, 0);
            DownedPlayer ticked = downed.tick();
            // Just back (their mark goes when they are put back into the raid, this tick or the next): not before that.
            boolean back = !run.disconnectedAt().containsKey(uuid);
            if (ticked.isReadyToRespawn() && clockFires && back && respawnAtEntrance(world, run, player)) {
                run.clearDowned(uuid);
            } else {
                run.setDowned(ticked);
            }
        }
    }

    /**
     * Removes participants who have stayed offline past the controller's disconnect grace
     * window. Mirrors {@code DungeonRunLifecycle#tickDisconnectedPlayers}: the participant is
     * marked {@link ParticipantStatus#REMOVED}, its disconnect/downed bookkeeping is dropped,
     * and its busy-state is released so the player isn't stuck busy after rage-quitting a raid.
     */
    private static void tickDisconnectedPlayers(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        recordUnrecordedDisconnects(world, controller, run);
        if (run.disconnectedAt().isEmpty()) return;

        long now = world.getGameTime();
        int grace = controller.getDisconnectGraceTicks();
        for (Map.Entry<UUID, Long> entry : new HashMap<>(run.disconnectedAt()).entrySet()) {
            if (now - entry.getValue() <= grace) continue;
            net.ledok.arenas_ld.util.RunExit.expire(world.getServer(), entry.getKey(), exitAdapter(world, controller, run));
        }
    }

    /**
     * 4.61.0 (audit M6): participants still in the run but offline with no disconnect on record (a crash fires no
     * disconnect event): handled as if they had just disconnected (downed, no time penalty), so the normal grace
     * removes them and an absent player can't keep the raid alive for ever. Mirrors DungeonRunLifecycle's
     * anyParticipantPresent.
     */
    private static void recordUnrecordedDisconnects(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run) {
        long now = world.getGameTime();
        for (RunParticipant participant : new ArrayList<>(run.participants().values())) {
            UUID uuid = participant.playerUuid();
            if (participant.status() == ParticipantStatus.REMOVED || run.disconnectedAt().containsKey(uuid)
                    || world.getServer().getPlayerList().getPlayer(uuid) != null) {
                continue;
            }
            ArenasLdMod.LOGGER.info("Raid at {}: {} is offline with no disconnect on record; grace starts now",
                run.spawnerPos(), participant.playerName());
            run.markDisconnected(uuid, now);
            if (!run.downedPlayers().containsKey(uuid)) {
                run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, now));
                run.setDowned(new DownedPlayer(uuid, ownRespawnWait(controller, participant.deaths())));
            }
            controller.setChanged();
        }
    }

    /** Brings a downed player back at the entrance (or the nearest respawn point); false when there is no spawner. */
    private static boolean respawnAtEntrance(ServerLevel world, RaidRun run, ServerPlayer player) {
        if (player == null) return false;
        RaidSource spawner = sourceFor(world, run);
        if (spawner == null) return false; // audit L9: not cleared from the downed then, or they'd be a free spectator

        BlockPos target = spawner.entrance();
        List<BlockPos> respawnPoints = spawner.respawns();
        if (!respawnPoints.isEmpty()) {
            Vec3 playerPos = player.position();
            target = respawnPoints.stream()
                    .min(Comparator.comparingDouble(p ->
                            playerPos.distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)))
                    .orElse(target);
        }

        ServerLevel entranceWorld = world.getServer().getLevel(spawner.entranceDimension());
        net.ledok.arenas_ld.util.DownedSpectators.release(player);
        player.setGameMode(GameType.ADVENTURE);
        // Back from downed with a clean slate: every status effect goes, buffs too, as on leaving the run. The
        // run modifiers' own effects aren't status effects (an attribute, the client's ice, damage hooks) and stay.
        player.removeAllEffects();
        player.setHealth(player.getMaxHealth());
        // Full hunger bar on the way back in; saturation stays as it is (LeDok 2026-11-09).
        player.getFoodData().setFoodLevel(20);
        if (entranceWorld != null) {
            player.teleportTo(entranceWorld,
                target.getX() + 0.5, target.getY(), target.getZ() + 0.5,
                player.getYRot(), player.getXRot());
        }
        net.ledok.arenas_ld.util.RespawnShield.grant(player);
        net.ledok.arenas_ld.util.RunRentals.reequip(player);

        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant != null) {
            run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, world.getGameTime()));
        }
        return true;
    }

    // ── Party team (temporary no-PvP team for the duration of the raid) ─────────

    private static String partyTeamNameFor(RaidRun run) {
        return RunPartyTeams.teamName("ald_r_", run.spawnerDimension(), run.spawnerPos());
    }

    /** Moves the player onto the run's no-PvP party team, remembering their prior team. */
    private static void addToPartyTeam(ServerLevel world, RaidRun run, ServerPlayer player) {
        RunPartyTeams.add(world, partyTeamNameFor(run), player);
    }

    /** Takes one member off the run team and gives back their prior team (works offline). */
    private static void removeFromPartyTeam(ServerLevel world, RaidRun run, String playerName) {
        RunPartyTeams.remove(world, partyTeamNameFor(run), playerName);
    }

    /** Gives every member back their prior team and deletes the temporary party team. */
    private static void teardownPartyTeam(ServerLevel world, RaidRun run) {
        RunPartyTeams.teardown(world, partyTeamNameFor(run), RunPartyTeams.legacyTeamName("ald_r_", run.spawnerPos()),
            run.participants().values().stream().map(RunParticipant::playerName).toList());
    }

    /** Sends a message to every online, non-removed participant except {@code except} (nullable). */
    private static void broadcastToParty(ServerLevel world, RaidRun run, Component message, @Nullable UUID except) {
        net.ledok.arenas_ld.util.ReturnPoints.broadcast(world.getServer(), run.participants(), message, except);
    }

    private static void updateRaidTimerBossBar(ServerLevel world, RaidRun run, @Nullable Entity boss) {
        // The boss-HP lookup reads entities in the boss world; skip it on ticks nothing is sent.
        // lastHud refreshes once a second, as often as the run details screen reads it.
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        int raidTimeTicks = Math.max(0, run.resolvedTierConfig().raidTimeSeconds() * 20);
        var payload = raidHudPayload(run, bossHealthPercent(world.getServer(), run, boss));
        if (run.runStatsOrNull() != null) {
            run.runStatsOrNull().lastHud = payload; // the run details screen (boss HP even when untimed)
        }
        if (raidTimeTicks <= 0) {
            return; // untimed raid: no clock to show (matches the old hidden bar)
        }
        RunHudSync.tickSend(world, hudTargets(run), payload);
    }

    /** Death-time penalty from the controller, falling back to the legacy constant. */
    private static int resolveDeathTimePenaltyTicks(@Nullable RaidControllerBlockEntity controller) {
        return controller != null ? controller.getDeathTimePenaltyTicks() : DEATH_TIME_PENALTY_TICKS;
    }

    private static int resolveRespawnTimeTicks(@Nullable RaidControllerBlockEntity controller) {
        return controller != null ? controller.getRespawnTimeTicks() : DOWNED_RESPAWN_TICKS;
    }

    /**
     * A downed player's own wait, before {@link #respawnClockFires} lets them back: with the shared
     * clock ({@code raid_respawn_together}) none, so everyone downed comes back together at the next
     * mark (the per-death extra only with {@code raid_per_death_extra}); else the controller's respawn
     * time plus the per-death extra.
     */
    private static int ownRespawnWait(@Nullable RaidControllerBlockEntity controller, int priorDeaths) {
        int extra = net.ledok.arenas_ld.util.RespawnDelays.perDeathExtra(priorDeaths);
        if (net.ledok.arenas_ld.util.RespawnDelays.raidTogether()) {
            return net.ledok.arenas_ld.util.RespawnDelays.raidPerDeathExtra() ? extra : 0;
        }
        return resolveRespawnTimeTicks(controller) + extra;
    }

    /**
     * Whether downed players whose own wait is over may come back now: always, or when the shared clock fired. Audit
     * L12: the clock counts as fired when a mark passed since the last downed-player pass, not only on the mark's exact
     * tick, which the fight's tick can skip (a split boss dying, a part taking over).
     *
     * @param consume whether this is the downed-player pass (it moves the last-checked point); a reconnect only looks
     */
    private static boolean respawnClockFires(ServerLevel world, @Nullable RaidControllerBlockEntity controller, RaidRun run,
                                             boolean consume) {
        long elapsed = world.getGameTime() - run.startTick();
        if (!net.ledok.arenas_ld.util.RespawnDelays.raidTogether()) {
            if (consume) run.setRespawnWaveCheckedAt(elapsed);
            return true;
        }
        int wave = net.ledok.arenas_ld.util.RespawnDelays.raidWave(resolveRespawnTimeTicks(controller));
        boolean due = net.ledok.arenas_ld.util.RespawnDelays.togetherWaveDue(run.respawnWaveCheckedAt(), elapsed, wave);
        if (consume) run.setRespawnWaveCheckedAt(elapsed);
        return due;
    }

    /** Ticks until a downed player is back (for the countdown); -1 when not downed. */
    public static long respawnTicksLeft(long gameTime, RaidRun run, UUID uuid) {
        DownedPlayer downed = run.downedPlayers().get(uuid);
        if (downed == null || downed.isOut()) {
            return -1;
        }
        if (!net.ledok.arenas_ld.util.RespawnDelays.raidTogether()) {
            return downed.ticksRemaining();
        }
        return net.ledok.arenas_ld.util.RespawnDelays.ticksToTogetherRespawn(gameTime - run.startTick(),
            downed.ticksRemaining(), run.respawnWaveTicks());
    }

    // ── Chunk tickets and the boss's whereabouts ────────────────────────────────

    /** How often (ticks) the boss's position is noted and its chunk ticket moved after it. */
    private static final int BOSS_TRACK_INTERVAL = 20;
    /** How often (ticks) a running raid sweeps its arena for bosses left by earlier runs. */
    private static final int STRAY_SWEEP_INTERVAL = 100;
    /** The stray-boss sweep box around a spawner without an arena box: blocks each way horizontally / vertically. */
    public static final int SWEEP_HORIZONTAL = RaidSource.SWEEP_HORIZONTAL;
    public static final int SWEEP_VERTICAL = RaidSource.SWEEP_VERTICAL;

    /** Who holds this run's chunk tickets: its instance (spawner dimension + position). */
    public static RunChunkTickets.Owner chunkOwner(RaidRun run) {
        return RunChunkTickets.owner(run.spawnerDimension(), run.spawnerPos());
    }

    /**
     * Keeps the run's chunks loaded with tickets owned by its instance: the spawner, the entrance
     * (in its own dimension) and the chunk the boss was last seen in (in the boss's dimension). A
     * raid can't rely on its players for this: downed players are spectators, which may not load
     * chunks, and the boss may stand far from the spawner.
     */
    static void holdChunks(ServerLevel world, RaidRun run) {
        Set<RunChunkTickets.HeldChunk> chunks = new HashSet<>();
        chunks.add(new RunChunkTickets.HeldChunk(run.spawnerDimension(), new ChunkPos(run.spawnerPos())));
        RaidSource spawner = sourceFor(world, run);
        if (spawner != null) {
            chunks.add(new RunChunkTickets.HeldChunk(spawner.entranceDimension(), new ChunkPos(spawner.entrance())));
        }
        RunChunkTickets.HeldChunk bossChunk = bossChunk(run);
        chunks.add(bossChunk);
        run.setHeldBossChunk(bossChunk);
        RunChunkTickets.hold(world.getServer(), chunkOwner(run), chunks);
    }

    /** Most chunks each way from its center that a file's arena box preloads (a mistyped box can't load thousands). */
    static final int MAX_ARENA_PRELOAD_RADIUS = 16;

    /**
     * What a run on this instance loads while its party waits to start ({@link net.ledok.arenas_ld.util.RunPreparation}):
     * the arena (a raid file's box, 4.56.0; else a square of {@code radius} chunks around the spawner) and a square of
     * {@code radius} chunks around the entrance.
     */
    public static Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> preloadChunks(ServerLevel spawnerLevel, BlockPos spawnerPos, int radius) {
        Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> chunks = new HashSet<>();
        RaidSource spawner = RaidSource.of(spawnerLevel, spawnerPos);
        var arena = spawner != null ? spawner.arena() : java.util.Optional.<net.minecraft.world.phys.AABB>empty();
        if (arena.isPresent()) {
            arenaChunks(chunks, spawnerLevel.dimension(), arena.get());
        } else {
            net.ledok.arenas_ld.util.RunPreparation.square(chunks, spawnerLevel.dimension(), spawnerPos, radius);
        }
        if (spawner != null) {
            net.ledok.arenas_ld.util.RunPreparation.square(chunks, spawner.entranceDimension(), spawner.entrance(), radius);
        }
        return chunks;
    }

    /** Where the party of a raid on this instance arrives ({@link net.ledok.arenas_ld.util.RunPreparation.Hooks#arrival}). */
    public static Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrivalChunks(ServerLevel spawnerLevel, BlockPos spawnerPos) {
        RaidSource spawner = RaidSource.of(spawnerLevel, spawnerPos);
        return spawner == null ? Set.of()
            : net.ledok.arenas_ld.util.RunPreparation.arrivalAt(spawner.entranceDimension(), spawner.entrance());
    }

    /** Every chunk the box touches, at most {@link #MAX_ARENA_PRELOAD_RADIUS} chunks each way from its center. */
    static void arenaChunks(Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> into, ResourceKey<Level> dimension,
                            net.minecraft.world.phys.AABB box) {
        ChunkPos center = new ChunkPos(BlockPos.containing(box.getCenter()));
        int minX = Math.max(center.x - MAX_ARENA_PRELOAD_RADIUS, SectionPos.blockToSectionCoord(box.minX));
        int maxX = Math.min(center.x + MAX_ARENA_PRELOAD_RADIUS, SectionPos.blockToSectionCoord(box.maxX - 1));
        int minZ = Math.max(center.z - MAX_ARENA_PRELOAD_RADIUS, SectionPos.blockToSectionCoord(box.minZ));
        int maxZ = Math.min(center.z + MAX_ARENA_PRELOAD_RADIUS, SectionPos.blockToSectionCoord(box.maxZ - 1));
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                into.add(new net.ledok.arenas_ld.util.RunPreparation.HeldChunk(dimension, new ChunkPos(x, z)));
            }
        }
    }

    /** The chunk the boss was last seen in, in its dimension (the spawner's when not known yet). */
    private static RunChunkTickets.HeldChunk bossChunk(RaidRun run) {
        ResourceKey<Level> dim = run.bossDimension() != null ? run.bossDimension() : run.spawnerDimension();
        BlockPos pos = run.bossLastPos() != null ? run.bossLastPos() : run.spawnerPos();
        return new RunChunkTickets.HeldChunk(dim, new ChunkPos(pos));
    }

    /** Moves the boss-chunk ticket when the boss's last-known chunk is not the one held. */
    private static void followBossChunk(ServerLevel world, RaidRun run) {
        if (!Objects.equals(bossChunk(run), run.heldBossChunk()) || !RunChunkTickets.isHeld(chunkOwner(run))) {
            holdChunks(world, run);
        }
    }

    /** Once a second: notes where the boss is (saved with the run) and keeps its chunk held. */
    private static void trackBoss(ServerLevel world, RaidControllerBlockEntity controller, RaidRun run, Entity boss) {
        long now = world.getGameTime();
        if (run.bossLastPos() != null && !run.bossPosUnseen() && now % BOSS_TRACK_INTERVAL != 0) {
            return;
        }
        BlockPos pos = boss.blockPosition();
        if (!pos.equals(run.bossLastPos()) || run.bossPosUnseen()) {
            run.setBossLastPos(pos);
            run.setBossPosUnseen(false);
            // Audit L22: no setChanged() per step (it saved the chunk every ~10 s while the boss moved); the
            // controller's RunSaveCadence marks it when the boss enters another chunk, and once a minute.
        }
        followBossChunk(world, run);
        markRaidBoss(boss, world, run.spawnerPos());
        if ((now - run.startTick()) % STRAY_SWEEP_INTERVAL < BOSS_TRACK_INTERVAL
                && world.dimension().equals(boss.level().dimension())) {
            // A boss left by an earlier run whose chunk only loaded now (players walked near it).
            sweepStrayBosses(world, run.spawnerPos(), boss.getType());
        }
    }

    /**
     * The boss isn't found. It is usually not gone but unloaded with its chunk (saved to disk):
     * take a ticket on its last-known chunk and wait for the entities there to load, which takes a
     * few ticks. Lost only as {@link BossPresence#decide} says.
     *
     * @return true while waiting; false when the raid was lost
     */
    private static boolean waitForMissingBoss(ServerLevel world, ServerLevel bossWorld,
                                              RaidControllerBlockEntity controller, RaidRun run) {
        long now = world.getGameTime();
        BlockPos last = run.bossLastPos() != null ? run.bossLastPos() : run.spawnerPos();
        ChunkPos chunk = new ChunkPos(last);
        boolean entitiesLoaded = bossWorld.areEntitiesLoaded(chunk.toLong());
        if (run.bossMissingSince() < 0) {
            run.setBossMissingSince(now);
            run.setBossMissingLoadedSince(-1L);
            ArenasLdMod.LOGGER.info("Raid at {}: boss {} is not loaded (last seen at {} in {}, entities there loaded: {});"
                    + " waiting for it to load.", run.spawnerPos(), run.bossUuid(),
                run.bossLastPos() != null ? run.bossLastPos().toShortString() : "unknown",
                bossWorld.dimension().location(), entitiesLoaded);
        }
        if (entitiesLoaded) {
            if (run.bossMissingLoadedSince() < 0) {
                run.setBossMissingLoadedSince(now);
            }
        } else {
            run.setBossMissingLoadedSince(-1L);
            followBossChunk(world, run);
        }
        long missingFor = now - run.bossMissingSince();
        long loadedFor = entitiesLoaded ? now - run.bossMissingLoadedSince() : -1L;
        if (BossPresence.decide(missingFor, loadedFor) == BossPresence.Verdict.LOSE) {
            if (run.bossSplit() && entitiesLoaded && !run.bossPosUnseen()) {
                // A split boss whose remaining parts are not found although the fight's entities have
                // been loaded for the whole grace: they died where they weren't seen (killed in a
                // chunk that unloaded during their death, or removed outright), as a part that is
                // gone always counted before. Only after this wait, so unloaded parts can't be skipped,
                // and only when the current part's position is its own (a part that took over unloaded
                // was never seen there, so that chunk being loaded proves nothing: lost as before).
                ArenasLdMod.LOGGER.info("Raid at {}: split boss part {} and {} more not found for {} ticks with their"
                    + " chunk loaded; counted as dead.", run.spawnerPos(), run.bossUuid(), run.bossParts().size(), missingFor);
                for (UUID part : List.copyOf(run.bossParts())) {
                    run.removeBossPart(part);
                }
                handleWin(world, controller, run);
                return false;
            }
            handleLoss(world, controller, run, "Boss entity disappeared (not found for " + missingFor
                + " ticks; last seen at " + (run.bossLastPos() != null ? run.bossLastPos().toShortString() : "unknown")
                + ", entities there loaded: " + entitiesLoaded + ").");
            return false;
        }
        return true;
    }

    /** The bosses of every raid run going on now, on every loaded raid controller. */
    private static Set<UUID> activeRaidBosses(MinecraftServer server) {
        Set<UUID> bosses = new HashSet<>();
        for (ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            ServerLevel level = server.getLevel(key.dimension());
            if (level == null) continue;
            if (level.getBlockEntity(key.pos()) instanceof RaidControllerBlockEntity controller) {
                for (RaidRun run : controller.getActiveRuns().values()) {
                    if (run.bossUuid() != null) {
                        bosses.add(run.bossUuid());
                    }
                    bosses.addAll(run.bossParts());
                }
            }
        }
        return bosses;
    }

    /**
     * Discards loaded mobs of the boss's type around a raid spawner that were spawned by a run
     * (they carry the run-mob tag) but are the boss of no raid going on now: bosses left behind
     * by runs that ended while their chunk was unloaded. Minions are left to {@code RunMinions}
     * (they vanish with their discarded summoner). The box is a raid file's arena box plus
     * {@link RaidSource#SWEEP_BOX_MARGIN} blocks (4.56.0), else {@link #SWEEP_HORIZONTAL} blocks each way
     * horizontally and {@link #SWEEP_VERTICAL} up and down, within the build height.
     *
     * @return how many were discarded
     */
    public static int sweepStrayBosses(ServerLevel level, BlockPos spawnerPos, EntityType<?> bossType) {
        String ownership = raidBossTag(level, spawnerPos);
        Set<UUID> active = activeRaidBosses(level.getServer());
        // A raid file's arena box (plus a margin) when it has one (4.56.0), else the fixed box around the spawner.
        RaidSource source = RaidSource.of(level, spawnerPos);
        AABB box = source != null ? source.sweepBox(level) : new AABB(
            spawnerPos.getX() - SWEEP_HORIZONTAL, Math.max(level.getMinBuildHeight(), spawnerPos.getY() - SWEEP_VERTICAL),
            spawnerPos.getZ() - SWEEP_HORIZONTAL,
            spawnerPos.getX() + SWEEP_HORIZONTAL + 1, Math.min(level.getMaxBuildHeight(), spawnerPos.getY() + SWEEP_VERTICAL + 1),
            spawnerPos.getZ() + SWEEP_HORIZONTAL + 1);
        List<? extends Entity> strays = level.getEntities(bossType, box, entity -> entity.isAlive()
            && (entity.getTags().contains(ownership) || legacyRaidBoss(entity))
            && !RunMinions.isMinion(entity)
            && !active.contains(entity.getUUID()));
        for (Entity stray : strays) {
            ArenasLdMod.LOGGER.info("Raid at {}: discarding a stray {} left by an earlier run at {}.",
                spawnerPos, BuiltInRegistries.ENTITY_TYPE.getKey(bossType), stray.blockPosition().toShortString());
            stray.discard();
        }
        if (!strays.isEmpty()) {
            ArenasLdMod.LOGGER.info("Raid at {}: discarded {} stray boss(es).", spawnerPos, strays.size());
        }
        return strays.size();
    }

    /**
     * A boss left by a run from before the ownership tag (4.44.0 and older): a run mob marked as a boss, with no raid
     * ownership tag at all, that no running dungeon claims. Swept so an upgrade can't leave one fighting a new run.
     */
    private static boolean legacyRaidBoss(Entity entity) {
        var tags = entity.getTags();
        return tags.contains(EntityEquipmentHelper.RUN_MOB_TAG)
            && tags.contains(net.ledok.arenas_ld.stats.RunStats.BOSS_TAG)
            && tags.stream().noneMatch(tag -> tag.startsWith("arenas_ld_raid_boss:"))
            && ArenasLdMod.DUNGEON_MANAGER.getRunForEntity(entity.getUUID()) == null;
    }

    private static String raidBossTag(ServerLevel level, BlockPos spawnerPos) {
        return "arenas_ld_raid_boss:" + level.dimension().location() + "@" + spawnerPos.asLong();
    }

    public static void markRaidBoss(Entity entity, ServerLevel level, BlockPos spawnerPos) {
        entity.addTag(raidBossTag(level, spawnerPos));
    }

    // ── Status (ArenasApi.status) ───────────────────────────────────────────────

    /**
     * The run as {@code ArenasApi.status} reports it. Reads memory only (the boss through
     * {@code ServerLevel.getEntity}), so it is cheap and never loads a chunk.
     */
    public static ArenasApi.RunStatus status(MinecraftServer server, RaidRun run, long gameTime) {
        List<UUID> players = new ArrayList<>();
        for (RunParticipant participant : run.participants().values()) {
            if (participant.status() != ParticipantStatus.REMOVED) {
                players.add(participant.playerUuid());
            }
        }
        boolean closing = run.phase() == RaidPhase.CLOSING;
        Component phase;
        long ticksLeft;
        if (closing) {
            phase = Component.translatable(switch (run.outcome()) {
                case WIN -> "status.arenas_ld.raid.closing_won";
                case LOSS_STAFF -> "status.arenas_ld.raid.closing_forced";
                default -> "status.arenas_ld.raid.closing_lost";
            });
            ticksLeft = Math.max(0, run.closeTimerTicks());
        } else {
            if (run.phase() == RaidPhase.STARTING) {
                phase = Component.translatable("status.arenas_ld.raid.starting");
            } else {
                Entity boss = loadedBoss(server, run);
                phase = boss instanceof LivingEntity && boss.isAlive()
                    ? Component.translatable("status.arenas_ld.raid.boss_health", bossHealthPercent(server, run, boss))
                    : Component.translatable("status.arenas_ld.raid.boss");
            }
            // Untimed raids have no clock (see updateRaidTimerBossBar).
            ticksLeft = run.resolvedTierConfig().raidTimeSeconds() > 0 ? Math.max(0, run.timerTicks()) : -1;
        }
        return new ArenasApi.RunStatus(new ArenasApi.InstanceRef(run.spawnerDimension(), run.spawnerPos()),
            ActivityHost.difficultyId(run.tier()), List.copyOf(players), phase,
            Math.max(0L, gameTime - run.startTick()), ticksLeft, closing);
    }

    /** Whole-percent remaining boss health, ceil'd so the bar never reads 0% while the boss lives. */
    /** The boss's health in percent; a split boss (slime) counts all its parts over its whole tree. */
    private static int bossHealthPercent(MinecraftServer server, RaidRun run, @Nullable Entity boss) {
        List<Entity> group = new ArrayList<>();
        if (boss != null) {
            group.add(boss);
        }
        ServerLevel bossWorld = run.bossDimension() != null ? server.getLevel(run.bossDimension()) : null;
        if (bossWorld != null) {
            for (UUID part : run.bossParts()) {
                Entity entity = bossWorld.getEntity(part);
                if (entity != null) {
                    group.add(entity);
                }
            }
        }
        double[] health = net.ledok.arenas_ld.util.RunSplits.health(group);
        if (health[1] > 0) {
            return Mth.ceil(health[0] * 100.0 / health[1]);
        }
        return 100;
    }

}
