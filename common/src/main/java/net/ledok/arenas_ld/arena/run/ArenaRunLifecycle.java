package net.ledok.arenas_ld.arena.run;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.compat.PuffishSkillsCompat;
import net.ledok.arenas_ld.dungeon.run.DownedPlayer;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.ledok.arenas_ld.util.MobArenaMobData;
import net.ledok.arenas_ld.util.MobArenaRewardData;
import net.ledok.arenas_ld.util.RewardDelivery;
import net.ledok.arenas_ld.util.RunHudSync;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.core.registries.Registries;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.ledok.arenas_ld.platform.ArenasPlatform;

/**
 * Controller-driven lifecycle for a wave-survival arena run. Mirrors the structure of
 * {@link net.ledok.arenas_ld.raid.run.RaidRunLifecycle} (STARTING/RUNNING/CLOSING/DONE, downed /
 * disconnect-grace / return-point plumbing) but the RUNNING phase drives an escalating wave loop
 * with archetypes and objectives instead of a single boss.
 */
public final class ArenaRunLifecycle {

    public static final String BUSY_REASON = "arenas_ld:arena";
    private static final int DOWNED_RESPAWN_TICKS_FALLBACK = 60;
    private static final int DEATH_TIME_PENALTY_FALLBACK = 200;
    private static final double ELITE_SCALE = 1.6;
    private static final int MAX_WAVE_MOBS = 64;

    private ArenaRunLifecycle() {}

    // ── Entry points ──────────────────────────────────────────────────────────

    public static void beginRun(ServerLevel world, ArenaControllerBlockEntity controller,
                                ArenaRun run, List<ServerPlayer> players) {
        ArenaSpawnerBlockEntity spawner = spawnerFor(world, run);
        long now = world.getGameTime();
        ServerLevel entranceWorld = spawner != null ? world.getServer().getLevel(spawner.getEntranceDimension()) : world;
        BlockPos entrance = spawner != null ? spawner.getAbsoluteEntrancePos() : run.spawnerPos();

        run.setSurvivalMode(spawner != null && spawner.survivalMode());
        for (ServerPlayer player : players) {
            run.setReturnPoint(player.getUUID(), PlayerReturnPoint.capture(player, true));
            run.addParticipant(new RunParticipant(player.getUUID(), player.getGameProfile().getName(),
                ParticipantStatus.ACTIVE, now));
            // Before the teleport: from here on a lethal hit must be routed to this run.
            net.ledok.arenas_ld.util.RunIndex.index(net.ledok.arenas_ld.util.RunIndex.Mode.ARENA, controller, run.instanceKey(), player.getUUID());
            net.ledok.arenas_ld.util.RunLeftovers.enter(controller, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run), player.getUUID());
            // Everyone is online now; the snapshot pays an offline player their summary perks later.
            net.ledok.arenas_ld.util.EndRewardPerks.snapshot(run.perkSnapshots(), player.getUUID(), net.ledok.arenas_ld.util.EndRewardPerks.Mode.ARENA);
            if (!run.practice()) {
                net.ledok.arenas_ld.util.PlayerStatsStore.get(world.getServer())
                    .recordRunStart(player.getUUID(), net.ledok.arenas_ld.util.PlayerStatsStore.Mode.ARENA);
            }
            net.ledok.arenas_ld.util.RunPlayerSafety.secure(player);
            player.setGameMode(run.survivalMode() ? GameType.SURVIVAL : GameType.ADVENTURE);
            player.setHealth(player.getMaxHealth());
            // Run mates share a no-friendly-fire team, so AOE and sweeps never hit each other (the
            // lobby may be PUBLIC: they need not be partied or guilded). Mobs keep their own team.
            net.ledok.arenas_ld.util.RunPartyTeams.add(world, partyTeamNameFor(run), player);
            try {
                if (entranceWorld != null) {
                    player.teleportTo(entranceWorld, entrance.getX() + 0.5, entrance.getY(), entrance.getZ() + 0.5,
                        player.getYRot(), player.getXRot());
                }
            } catch (RuntimeException | LinkageError e) {
                // As dungeons do: one failed teleport must not stop the start half-way for the others.
                ArenasLdMod.LOGGER.error("Failed to teleport {} into the arena at {}; relogging will pull them back into the run",
                    player.getGameProfile().getName(), run.spawnerPos(), e);
            }
        }

        net.ledok.arenas_ld.util.HomeChunks.keep(world.getServer(), run.returnPoints());
        // Their spell summons left here by an earlier run go; this run's own and real pets stay.
        net.ledok.arenas_ld.util.RunLeftovers.startSweep(net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run), players);
        if (!run.practice()) {
            // First runs only: /exit forfeits, the death penalty, hardcore. Arenas keep no run details (no key part).
            for (ServerPlayer player : players) {
                net.ledok.arenas_ld.util.RunBriefing.maybeSend(player, net.ledok.arenas_ld.util.PlayerStatsStore.Mode.ARENA,
                    resolveDeathPenaltyTicks(controller), run.hardcoreEnabled(),
                    net.ledok.arenas_ld.stats.RunDetails.runOf(player.getUUID()) != null);
            }
        }

        run.clearAliveMobs();
        // Freeze the per-player HP multiplier at run start — players leaving mid-run don't weaken it.
        run.setPartyHealthMultiplier(controller.resolvePartyHealthMultiplier(players.size()));
        run.setPrepareTicksRemaining(spawner != null ? spawner.getPrepareTime() * 20 : 60);
        run.setPhase(ArenaPhase.RUNNING);
        holdChunks(world, run, spawner);
        ArenasLdMod.LOGGER.info("Arena run started at {} with {} players", run.spawnerPos(), players.size());
    }

    // ── Chunks ───────────────────────────────────────────────────────────────

    /** Bound on the held battle area, so a mistyped radius can't keep thousands of chunks loaded. */
    private static final int MAX_HELD_BATTLE_RADIUS = 128;

    public static net.ledok.arenas_ld.util.RunChunkTickets.Owner chunkOwner(ArenaRun run) {
        return net.ledok.arenas_ld.util.RunChunkTickets.owner(run.spawnerDimension(), run.spawnerPos());
    }

    /**
     * Keeps the battle area (every chunk within the battle radius of the spawner) and the entrance
     * loaded for the whole run, like dungeon and raid runs. Without it the arena unloaded whenever
     * its players left, disconnected or the server restarted: its wave mobs unloaded with it, read
     * as killed, and the wave counted as cleared (and paid out) with the mobs still there.
     */
    private static void holdChunks(ServerLevel world, ArenaRun run, @Nullable ArenaSpawnerBlockEntity spawner) {
        java.util.Set<net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk> chunks = new java.util.HashSet<>();
        BlockPos center = run.spawnerPos();
        int radius = spawner != null ? Math.max(0, Math.min(spawner.getBattleRadius(), MAX_HELD_BATTLE_RADIUS)) : 0;
        for (int cx = (center.getX() - radius) >> 4; cx <= (center.getX() + radius) >> 4; cx++) {
            for (int cz = (center.getZ() - radius) >> 4; cz <= (center.getZ() + radius) >> 4; cz++) {
                chunks.add(new net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk(
                    world.dimension(), new net.minecraft.world.level.ChunkPos(cx, cz)));
            }
        }
        if (spawner != null) {
            chunks.add(new net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk(spawner.getEntranceDimension(),
                new net.minecraft.world.level.ChunkPos(spawner.getAbsoluteEntrancePos())));
        }
        net.ledok.arenas_ld.util.RunChunkTickets.hold(world.getServer(), chunkOwner(run), chunks);
    }

    /**
     * What a run on this instance loads while its party waits to start ({@link net.ledok.arenas_ld.util.RunPreparation}):
     * the battle area and a square of {@code radius} chunks around the entrance.
     */
    public static java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> preloadChunks(ServerLevel spawnerLevel, BlockPos spawnerPos, int radius) {
        java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> chunks = new java.util.HashSet<>();
        if (!(spawnerLevel.getBlockEntity(spawnerPos) instanceof ArenaSpawnerBlockEntity spawner)) {
            net.ledok.arenas_ld.util.RunPreparation.square(chunks, spawnerLevel.dimension(), spawnerPos, radius);
            return chunks;
        }
        int battle = Math.max(0, Math.min(spawner.getBattleRadius(), MAX_HELD_BATTLE_RADIUS));
        for (int cx = (spawnerPos.getX() - battle) >> 4; cx <= (spawnerPos.getX() + battle) >> 4; cx++) {
            for (int cz = (spawnerPos.getZ() - battle) >> 4; cz <= (spawnerPos.getZ() + battle) >> 4; cz++) {
                chunks.add(new net.ledok.arenas_ld.util.RunPreparation.HeldChunk(
                    spawnerLevel.dimension(), new net.minecraft.world.level.ChunkPos(cx, cz)));
            }
        }
        ResourceKey<Level> entranceDim = spawner.getEntranceDimension() != null ? spawner.getEntranceDimension() : spawnerLevel.dimension();
        net.ledok.arenas_ld.util.RunPreparation.square(chunks, entranceDim, spawner.getAbsoluteEntrancePos(), radius);
        return chunks;
    }

    /** Where the party of an arena on this instance arrives ({@link net.ledok.arenas_ld.util.RunPreparation.Hooks#arrival}). */
    public static java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrivalChunks(ServerLevel spawnerLevel, BlockPos spawnerPos) {
        if (!(spawnerLevel.getBlockEntity(spawnerPos) instanceof ArenaSpawnerBlockEntity spawner)) {
            return java.util.Set.of();
        }
        return net.ledok.arenas_ld.util.RunPreparation.arrivalAt(
            spawner.getEntranceDimension() != null ? spawner.getEntranceDimension() : spawnerLevel.dimension(),
            spawner.getAbsoluteEntrancePos());
    }

    public static void tick(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        if (run.phase() != ArenaPhase.DONE && !net.ledok.arenas_ld.util.RunChunkTickets.isHeld(chunkOwner(run))) {
            // A run restored after a restart (or started before this version): tickets aren't saved.
            holdChunks(world, run, spawnerFor(world, run));
            net.ledok.arenas_ld.util.RunChunkTickets.markRestored(world.getServer(), chunkOwner(run));
        }
        net.ledok.arenas_ld.util.HomeChunks.tick(world.getServer(), run.returnPoints());
        switch (run.phase()) {
            case STARTING -> run.setPhase(ArenaPhase.RUNNING);
            case RUNNING -> tickRunning(world, controller, run);
            case CLOSING -> tickClosing(world, controller, run);
            case DONE -> { /* already removed from controller */ }
        }
    }

    @Nullable
    private static ArenaSpawnerBlockEntity spawnerFor(ServerLevel world, ArenaRun run) {
        BlockEntity be = world.getBlockEntity(run.spawnerPos());
        return be instanceof ArenaSpawnerBlockEntity s ? s : null;
    }

    // ── RUNNING ──────────────────────────────────────────────────────────────

    private static void tickRunning(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        if (run.outcome() != ArenaOutcome.IN_PROGRESS) {
            // Over, but its end failed on the way (a save from before 4.63.8): close it, without paying again.
            startClosing(world, controller, run);
            return;
        }
        ArenaSpawnerBlockEntity spawner = spawnerFor(world, run);
        if (spawner == null) {
            handleLoss(world, controller, run, ArenaOutcome.FORCED, "Arena spawner missing.");
            return;
        }

        // 4.61.0 (audit M6): every tick, not only while nobody is online, so a player a crash left absent is
        // downed and timed out by the normal grace (and a party wipe is seen while the others are online).
        recordUnrecordedDisconnects(world, controller, run);
        tickDisconnectedPlayers(world, controller, run);
        pruneDeadMobs(world, run, spawner);
        updateWaveBossBar(world, run, spawner);

        // Abandoned: nobody from the party is still in it (left with /exit, timed out past grace).
        boolean anyRemaining = run.participants().values().stream()
            .anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (!anyRemaining) {
            handleLoss(world, controller, run, ArenaOutcome.ABANDONED, "All players left.");
            return;
        }
        boolean anyOnline = run.participants().values().stream()
            .filter(p -> p.status() != ParticipantStatus.REMOVED)
            // Not one who just logged in and still has the disconnect mark: they are put back in at the end of this tick
            // (handlePlayerReconnect). Counting them now found nobody standing and lost the run on their return.
            .anyMatch(p -> !run.disconnectedAt().containsKey(p.playerUuid())
                && world.getServer().getPlayerList().getPlayer(p.playerUuid()) != null);
        if (!anyOnline) {
            // Everyone still in the run is away within disconnect grace (a dropped connection, a
            // server restart): the run holds still — no wave timer, no wipe, no next wave — until
            // someone is back or grace runs out for all of them. It used to be lost on the spot.
            if (run.holdAway()) controller.setChanged();
            return;
        }

        // Wipe: at least one participant, but none are ACTIVE (all downed / removed).
        if (!run.participants().isEmpty() && run.activeParticipantUuids().isEmpty()) {
            // 4.63.8: not while someone who stood when they dropped can still come back in time (who is here is down).
            // The wave goes on, with its clock; the next one waits for them.
            if (!run.someoneComesBackStanding()) {
                handleLoss(world, controller, run, ArenaOutcome.WIPED, "Party wiped.");
                return;
            }
            if (run.currentWave() == 0 || run.betweenWaves()) return;
        }

        if (run.currentWave() == 0 || run.betweenWaves()) {
            int remaining = run.prepareTicksRemaining();
            if (remaining > 0) {
                run.setPrepareTicksRemaining(remaining - 1);
            } else if (run.betweenWaveTicksRemaining() > 0 && !allStandingPlayersReady(world, run)) {
                remaining = run.betweenWaveTicksRemaining();
                run.setBetweenWaveTicksRemaining(remaining - 1);
            }
            if (remaining <= 1) startWave(world, controller, run, spawner);
            return;
        }

        // Objective: KILL_MARKED clears the wave the instant the marked mob dies.
        boolean cleared;
        if (run.currentObjective() == ObjectiveType.KILL_MARKED && run.markedMob() != null) {
            Entity marked = world.getEntity(run.markedMob());
            cleared = marked == null ? !run.aliveMobs().contains(run.markedMob()) : !marked.isAlive();
        } else {
            cleared = run.aliveMobs().isEmpty();
        }

        if (cleared && run.currentWave() > 0) {
            completeWave(world, controller, run, spawner);
            return;
        }

        // Objective: DEFEND_ZONE fails the moment no standing party member is inside the zone.
        if (run.currentWave() > 0 && run.currentObjective() == ObjectiveType.DEFEND_ZONE
            && run.objectiveProgress() == 0) {
            double radius = defendZoneRadius(spawner);
            Vec3 center = Vec3.atCenterOf(run.spawnerPos());
            boolean anyInside = false;
            for (UUID uuid : run.activeParticipantUuids()) {
                ServerPlayer p = world.getServer().getPlayerList().getPlayer(uuid);
                if (p != null && p.level() == world && p.position().distanceTo(center) <= radius) {
                    anyInside = true;
                    break;
                }
            }
            if (!anyInside) failObjective(world, run);

            // Once a second, mark the zone edge with a particle ring so players can see it.
            if (world.getGameTime() % 20 == 0) {
                for (int i = 0; i < 24; i++) {
                    double angle = (Math.PI * 2 * i) / 24;
                    world.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                        center.x + Math.cos(angle) * radius, center.y + 0.3, center.z + Math.sin(angle) * radius,
                        1, 0.0, 0.05, 0.0, 0.0);
                }
            }
        }

        if (run.waveTicksRemaining() > 0) {
            run.setWaveTicksRemaining(run.waveTicksRemaining() - 1);
            if (run.waveTicksRemaining() == 0) {
                handleLoss(world, controller, run, ArenaOutcome.TIMEOUT, "Time ran out on wave " + run.currentWave());
            }
        }
    }

    /** 4.61.0 (audit M9): how far past the battle radius a wave mob may stray before it is pulled back. */
    private static final int LEASH_MARGIN = 4;
    /** 4.61.0 (audit M9): how often (ticks) wave mobs are checked against the leash. */
    private static final int LEASH_INTERVAL = 20;

    private static void pruneDeadMobs(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        // A mob that isn't found counts as gone only once the held area's entities are loaded;
        // before that it is most likely still on disk (run start, server restart). Asked only on a
        // miss, so a tick where every mob is found doesn't walk the held chunks.
        Boolean settled = null;
        boolean leashTick = world.getGameTime() % LEASH_INTERVAL == 0;
        for (UUID uuid : new ArrayList<>(run.aliveMobs())) {
            Entity entity = world.getEntity(uuid);
            if (entity == null && settled == null) {
                settled = net.ledok.arenas_ld.util.RunChunkTickets.entitiesLoaded(world, chunkOwner(run));
            }
            // A run slime that died but hasn't split yet still holds the wave: its parts come when it's removed.
            if (entity == null ? settled : !entity.isAlive() && !net.ledok.arenas_ld.util.RunSplits.pendingSplit(entity)) {
                run.removeAliveMob(uuid);
            } else if (leashTick && entity != null && entity.isAlive()) {
                leash(world, run, spawner, entity);
            }
        }
    }

    /**
     * 4.61.0 (audit M9): a wave mob found farther than the battle radius (plus {@link #LEASH_MARGIN}) from the spawner
     * is put back inside, on a clear spot of the wave ring (the arena center when there is none). Before this a mob
     * that wandered out of the held area unloaded with its chunk, counted as killed (the wave cleared and paid) and
     * stayed on disk as a scaled, persistent run mob.
     */
    private static void leash(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner, Entity entity) {
        BlockPos origin = run.spawnerPos();
        double limit = spawner.getBattleRadius() + LEASH_MARGIN;
        double dx = entity.getX() - (origin.getX() + 0.5);
        double dz = entity.getZ() - (origin.getZ() + 0.5);
        if (dx * dx + dz * dz <= limit * limit) {
            return;
        }
        // A rider goes back with its mount (teleportTo brings the passengers along).
        Entity moved = entity.getRootVehicle();
        if (!placeInArena(world, spawner, origin, moved, false)) {
            moved.moveTo(origin.getX() + 0.5, origin.getY() + 1, origin.getZ() + 0.5, moved.getYRot(), 0.0F);
        }
        moved.teleportTo(moved.getX(), moved.getY(), moved.getZ());
        moved.setDeltaMovement(Vec3.ZERO);
        moved.resetFallDistance();
        if (moved instanceof net.minecraft.world.entity.Mob mob) {
            mob.getNavigation().stop();
        }
        net.ledok.arenas_ld.util.DebugLog.log("arena {}: wave mob {} strayed past the battle radius; pulled back", origin, entity.getUUID());
    }

    /**
     * Moves {@code entity} to a clear standing spot in the arena: the center for a boss, else a random point of the
     * ring between the spawn distance and the battle radius. False (the entity is left at the last spot tried) when
     * ten tries found none.
     */
    private static boolean placeInArena(ServerLevel world, ArenaSpawnerBlockEntity spawner, BlockPos origin,
                                        Entity entity, boolean isBoss) {
        int radius = spawner.getBattleRadius();
        int spawnDistance = Math.min(spawner.getSpawnDistance(), Math.max(0, radius - 3));
        for (int attempt = 0; attempt < 10; attempt++) {
            double x, z;
            if (isBoss) {
                x = origin.getX() + 0.5;
                z = origin.getZ() + 0.5;
            } else {
                double min = spawnDistance;
                double max = Math.max(spawnDistance + 1, radius - 2);
                double r = min + world.random.nextDouble() * (max - min);
                double angle = world.random.nextDouble() * 2 * Math.PI;
                x = origin.getX() + 0.5 + r * Math.cos(angle);
                z = origin.getZ() + 0.5 + r * Math.sin(angle);
            }
            for (int yOff = 0; yOff <= 5; yOff++) {
                BlockPos pos = BlockPos.containing(x, origin.getY() + yOff, z);
                if (world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()
                    && !world.getBlockState(pos.below()).getCollisionShape(world, pos.below()).isEmpty()) {
                    entity.moveTo(x, origin.getY() + yOff, z, world.random.nextFloat() * 360.0F, 0.0F);
                    if (world.noCollision(entity) && !world.containsAnyLiquid(entity.getBoundingBox())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A run slime split ({@link net.ledok.arenas_ld.util.RunSplits}): its part joins the parent's wave. */
    public static void onSplitPart(ServerLevel level, UUID parent, LivingEntity part) {
        for (ArenaControllerBlockEntity.ControllerKey key : ArenaControllerBlockEntity.getControllers()) {
            ServerLevel controllerLevel = level.getServer().getLevel(key.dimension());
            if (controllerLevel == null || !(controllerLevel.getBlockEntity(key.pos()) instanceof ArenaControllerBlockEntity controller)) {
                continue;
            }
            for (ArenaRun run : controller.getActiveRuns().values()) {
                if (run.aliveMobs().contains(parent)) {
                    if (run.aliveMobs().size() >= MAX_WAVE_MOBS) {
                        part.discard();
                    } else {
                        run.addAliveMob(part.getUUID());
                    }
                    controller.setChanged();
                    return;
                }
            }
        }
    }

    private static void startWave(ServerLevel world, ArenaControllerBlockEntity controller,
                                  ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        int wave = run.currentWave() + 1;
        if (wave <= 0) {
            handleLoss(world, controller, run, ArenaOutcome.FORCED, "Wave limit reached");
            return;
        }
        run.setCurrentWave(wave);
        run.setBetweenWaveTicksRemaining(0);
        run.setMarkedMob(null);
        run.setObjectiveProgress(0);

        WaveArchetype archetype = chooseArchetype(wave, spawner);
        run.setCurrentArchetype(archetype);
        run.setCurrentObjective(archetype == WaveArchetype.OBJECTIVE ? pickObjective(world, spawner) : ObjectiveType.NONE);
        announceObjective(world, run, spawner);

        boolean bossSpawned = spawnWaveMobs(world, controller, run, spawner, archetype);
        if (run.aliveMobs().isEmpty()) {
            run.setCurrentWave(wave - 1);
            broadcast(world, run, Component.translatableWithFallback("message.arenas_ld.arena.empty_wave",
                "Arena wave %s could not spawn any enemies.", wave));
            handleLoss(world, controller, run, ArenaOutcome.FORCED, "No enemies could spawn for wave " + wave);
            return;
        }

        long waveSeconds = spawner.getWaveTimer() + (wave - 1L) * spawner.getAdditionalTime();
        if (bossSpawned) waveSeconds += spawner.getBossWaveAdditionalTime();
        run.setWaveTicksRemaining((int) Math.min(Integer.MAX_VALUE, waveSeconds * 20));

        Component subtitle = switch (archetype) {
            case BOSS -> Component.translatable("subtitle.arenas_ld.wave.boss").withStyle(net.minecraft.ChatFormatting.DARK_RED);
            case ELITE -> Component.translatable("subtitle.arenas_ld.wave.elite").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE);
            case OBJECTIVE -> Component.translatable("subtitle.arenas_ld.wave.objective").withStyle(net.minecraft.ChatFormatting.GOLD);
            case HORDE -> null;
        };
        net.minecraft.sounds.SoundEvent waveSound = archetype == WaveArchetype.BOSS
            ? net.minecraft.sounds.SoundEvents.WITHER_SPAWN
            : net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP;
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.wave", wave), subtitle,
            waveSound, archetype == WaveArchetype.BOSS ? 0.7f : 0.8f, archetype == WaveArchetype.BOSS ? 1.0f : 0.7f);

        controller.markDirtyAndSync();
    }

    private static boolean inWave(MobArenaMobData mob, int wave) {
        return wave >= mob.minWave && wave <= mob.maxWave;
    }

    public static boolean isValidMob(ServerLevel world, MobArenaMobData mob) {
        return EntityType.byString(mob.mobId).map(type -> type.create(world) instanceof LivingEntity).orElse(false);
    }

    /** Used by the checker and staff's single-wave test. */
    public static boolean hasValidWave(ServerLevel world, ArenaSpawnerBlockEntity spawner, int wave) {
        int every = spawner.getBossEveryNWaves();
        boolean bossWave = every > 0 && wave % every == 0;
        return spawner.getMobs().stream().anyMatch(mob -> inWave(mob, wave)
            && (!mob.isBoss || bossWave) && isValidMob(world, mob));
    }

    private static WaveArchetype chooseArchetype(int wave, ArenaSpawnerBlockEntity spawner) {
        boolean hasBoss = spawner.getMobs().stream().anyMatch(m -> m.isBoss && inWave(m, wave));
        int bossN = spawner.getBossEveryNWaves();
        int objN = spawner.getObjectiveEveryNWaves();
        int eliteN = spawner.getEliteEveryNWaves();
        if (bossN > 0 && wave % bossN == 0 && hasBoss) return WaveArchetype.BOSS;
        if (objN > 0 && wave % objN == 0 && !spawner.getEnabledObjectives().isEmpty()) return WaveArchetype.OBJECTIVE;
        if (eliteN > 0 && wave % eliteN == 0) return WaveArchetype.ELITE;
        return WaveArchetype.HORDE;
    }

    private static ObjectiveType pickObjective(ServerLevel world, ArenaSpawnerBlockEntity spawner) {
        List<ObjectiveType> enabled = spawner.getEnabledObjectives();
        if (enabled.isEmpty()) return ObjectiveType.NONE;
        return enabled.get(world.random.nextInt(enabled.size()));
    }

    /** DEFEND_ZONE keep-out radius: half the mob spawn ring, so kiting to the edge fails it. */
    private static double defendZoneRadius(ArenaSpawnerBlockEntity spawner) {
        return Math.max(3, spawner.getSpawnDistance() / 2.0);
    }

    private static void announceObjective(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        Component message = switch (run.currentObjective()) {
            case DEFEND_ZONE -> Component.translatable("message.arenas_ld.arena.objective.defend_zone",
                (int) defendZoneRadius(spawner));
            case SURVIVE_UNTOUCHED -> Component.translatable("message.arenas_ld.arena.objective.survive_untouched");
            case KILL_MARKED -> Component.translatable("message.arenas_ld.arena.objective.kill_marked");
            case NONE -> null;
        };
        if (message != null) {
            broadcast(world, run, message.copy().withStyle(net.minecraft.ChatFormatting.GOLD));
        }
    }

    /** Marks the current wave's objective failed (idempotent) and tells the party the bonus is gone. */
    private static void failObjective(ServerLevel world, ArenaRun run) {
        if (run.objectiveProgress() != 0) return;
        run.setObjectiveProgress(1);
        broadcast(world, run, Component.translatable("message.arenas_ld.arena.objective_failed")
            .withStyle(net.minecraft.ChatFormatting.RED));
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            null, null, net.minecraft.sounds.SoundEvents.VILLAGER_NO, 0.8f, 0.8f);
    }

    /** @return true if a boss was spawned this wave. */
    private static boolean spawnWaveMobs(ServerLevel world, ArenaControllerBlockEntity controller,
                                         ArenaRun run, ArenaSpawnerBlockEntity spawner, WaveArchetype archetype) {
        int wave = run.currentWave();
        List<MobArenaMobData> bosses = new ArrayList<>();
        List<MobArenaMobData> regulars = new ArrayList<>();
        for (MobArenaMobData mob : spawner.getMobs()) {
            if (!inWave(mob, wave) || EntityType.byString(mob.mobId).isEmpty()) continue;
            (mob.isBoss ? bosses : regulars).add(mob);
        }

        int partySize = Math.max(1, run.activeParticipantUuids().size());
        // Party-scaled base HP, further grown per wave — a bigger party's base compounds into a
        // much bigger number at high waves than a solo player's.
        double partyHp = run.partyHealthMultiplier() * controller.resolveWaveHealthMultiplier(wave);
        double waveScale = Math.min(1_000_000, Math.pow(1.0 + spawner.getAttributeScale(), wave - 1));

        boolean bossSpawned = false;
        if (archetype == WaveArchetype.BOSS && !bosses.isEmpty()) {
            MobArenaMobData bossData = bosses.get(world.random.nextInt(bosses.size()));
            bossSpawned = spawnMob(world, run, spawner, bossData, true, partyHp) != null;
        }

        if (!regulars.isEmpty() && !bossSpawned) {
            int base = 5 + wave / 2 + 2 * (partySize - 1);
            int count = switch (archetype) {
                case HORDE -> (int) Math.round(base * 1.5);
                case ELITE -> Math.max(1, base / 3);
                default -> base; // OBJECTIVE
            };
            double scale = Math.min(1_000_000, waveScale * partyHp) * (archetype == WaveArchetype.ELITE ? ELITE_SCALE : 1.0);
            UUID firstSpawned = null;
            long[] weights = cumulativeWeights(regulars);
            for (int i = 0; i < Math.min(MAX_WAVE_MOBS, count); i++) {
                MobArenaMobData mobData = selectRandomMob(world, regulars, weights);
                if (mobData == null) continue;
                UUID spawned = spawnMob(world, run, spawner, mobData, false, scale);
                if (firstSpawned == null) firstSpawned = spawned;
            }
            // KILL_MARKED: flag the first spawned regular as the target.
            if (run.currentObjective() == ObjectiveType.KILL_MARKED && firstSpawned != null) {
                run.setMarkedMob(firstSpawned);
                Entity marked = world.getEntity(firstSpawned);
                if (marked != null) marked.setGlowingTag(true);
            }
        }
        return bossSpawned;
    }

    private static long[] cumulativeWeights(List<MobArenaMobData> mobs) {
        long[] weights = new long[mobs.size()];
        long total = 0;
        for (int i = 0; i < mobs.size(); i++) {
            total += Math.max(0, mobs.get(i).weight);
            weights[i] = total;
        }
        return weights;
    }

    private static MobArenaMobData selectRandomMob(ServerLevel world, List<MobArenaMobData> mobs, long[] weights) {
        long total = weights[weights.length - 1];
        if (total == 0) return mobs.getFirst();
        long roll = (long) (world.random.nextDouble() * total);
        int low = 0;
        int high = weights.length - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (weights[middle] <= roll) low = middle + 1;
            else high = middle;
        }
        return mobs.get(low);
    }

    @Nullable
    private static UUID spawnMob(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner,
                                 MobArenaMobData mobData, boolean isBoss, double scaleFactor) {
        var typeOpt = EntityType.byString(mobData.mobId);
        if (typeOpt.isEmpty()) return null;
        Entity entity = typeOpt.get().create(world);
        if (!(entity instanceof LivingEntity living)) return null;

        net.ledok.arenas_ld.util.RunSplits.applyNbt(living, mobData.nbt);
        applyScaledAttributes(world, living, mobData, scaleFactor);
        EntityEquipmentHelper.applyAllEquipment(living, mobData.equipment);
        living.heal(living.getMaxHealth());
        // Owned by the run: never let vanilla despawn or convert arena mobs.
        EntityEquipmentHelper.markRunMob(living);
        net.ledok.arenas_ld.util.RunSplits.markRoot(living, mobData.splitStrength);
        // For its minions: the wave scaling that reached its own health and attack damage (arenas
        // don't scale damage to players separately).
        net.ledok.arenas_ld.util.RunMinions.recordScale(living, spawner, scaleFactor,
            EntityEquipmentHelper.setsAttackDamage(mobData.attributes) ? scaleFactor : 1.0);
        BlockPos origin = run.spawnerPos();
        boolean placed = placeInArena(world, spawner, origin, living, isBoss);
        if (placed) {
            if (!world.addFreshEntity(living)) return null;
        } else {
            // No clear spot found: the arena center, as before (a cramped or wet center still gets its wave; only
            // a mob the world refuses outright is dropped).
            living.moveTo(origin.getX() + 0.5, origin.getY() + 1, origin.getZ() + 0.5, world.random.nextFloat() * 360.0F, 0.0F);
            if (!world.addFreshEntity(living)) return null;
        }
        run.addAliveMob(living.getUUID());
        assignTeam(world, spawner, living);
        return living.getUUID();
    }

    private static void applyScaledAttributes(ServerLevel world, LivingEntity living, MobArenaMobData mobData, double scaleFactor) {
        var attributeRegistry = world.registryAccess().registryOrThrow(Registries.ATTRIBUTE);
        for (var attr : mobData.attributes) {
            ResourceLocation loc = ResourceLocation.tryParse(attr.id());
            if (loc == null) continue;
            ResourceKey<Attribute> key = ResourceKey.create(Registries.ATTRIBUTE, loc);
            attributeRegistry.getHolder(key).ifPresent(holder -> {
                AttributeInstance instance = living.getAttribute(holder);
                if (instance == null) return;
                double value = Math.min(attr.value() * scaleFactor, attr.maxValue());
                instance.setBaseValue(value);
            });
        }
        // Without a max-health row the mob's own health grows the same way (4.62.5).
        if (!EntityEquipmentHelper.setsMaxHealth(mobData.attributes)) {
            EntityEquipmentHelper.scaleMaxHealth(living, scaleFactor);
        }
    }

    private static void assignTeam(ServerLevel world, ArenaSpawnerBlockEntity spawner, LivingEntity living) {
        String teamName = spawner.getGroupId() == null || spawner.getGroupId().isBlank() ? "arenas_ld" : spawner.getGroupId();
        Scoreboard scoreboard = world.getScoreboard();
        PlayerTeam team = scoreboard.getPlayerTeam(teamName);
        if (team == null) {
            team = scoreboard.addPlayerTeam(teamName);
            team.setAllowFriendlyFire(false);
        }
        scoreboard.addPlayerToTeam(living.getScoreboardName(), team);
    }

    private static void completeWave(ServerLevel world, ArenaControllerBlockEntity controller,
                                     ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        if (!run.markWaveCleared()) return;
        // KILL_MARKED clears the wave by killing the target — discard the leftover mobs.
        if (run.currentObjective() == ObjectiveType.KILL_MARKED) {
            for (UUID uuid : new ArrayList<>(run.aliveMobs())) {
                Entity e = world.getEntity(uuid);
                // Audit L10: a dying split slime would split on the discard, its parts left untracked.
                if (e != null) net.ledok.arenas_ld.util.RunSplits.discardWithoutSplit(e);
                run.removeAliveMob(uuid);
            }
        }

        broadcast(world, run, Component.translatable("message.arenas_ld.arena.wave_cleared", run.currentWave()));
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            null, null, net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 0.6f, 1.4f);
        // A failed objective forfeits the wave bonus (loot + heal/repair); downed players still revive.
        if (run.objectiveProgress() == 0) {
            if (!run.practice()) {
                net.ledok.arenas_ld.util.Payouts.step("The loot of wave " + run.currentWave(),
                    () -> distributeWaveLoot(world, controller, run, spawner));
            }
            net.ledok.arenas_ld.util.Payouts.step("The heal and repair after wave " + run.currentWave(),
                () -> applyWaveCompletionBonus(world, run));
        }
        reviveDowned(world, run, spawner);

        // Win when the configured ceiling is reached.
        if (run.maxWave() > 0 && run.currentWave() >= run.maxWave()) {
            handleWin(world, controller, run);
            return;
        }
        run.setBetweenWaveTicksRemaining(spawner.getTimeBetweenWaves() * 20);
        if (run.betweenWaveTicksRemaining() > 0) {
            broadcast(world, run, net.ledok.arenas_ld.util.LobbyChatActions.button(
                Component.translatableWithFallback("message.arenas_ld.arena.ready_for_wave", "[Ready for next wave]"),
                0x86D36C, "/arenasld nextwave",
                Component.translatableWithFallback("message.arenas_ld.arena.ready_for_wave.hover",
                    "Start the next wave when every standing player is ready.")));
        }
        controller.markDirtyAndSync();
    }

    public static boolean readyForNextWave(ServerPlayer player) {
        UUID uuid = player.getUUID();
        for (var host : net.ledok.arenas_ld.activity.LobbyMembership.liveHosts(player.server)) {
            if (!(host instanceof ArenaControllerBlockEntity controller)) continue;
            for (ArenaRun run : controller.getActiveRuns().values()) {
                RunParticipant participant = run.participants().get(uuid);
                if (run.phase() != ArenaPhase.RUNNING || !run.betweenWaves()
                    || participant == null || participant.status() != ParticipantStatus.ACTIVE) continue;
                if (run.readyForNextWave(uuid)) {
                    player.sendSystemMessage(Component.translatableWithFallback(
                        "message.arenas_ld.arena.wave_ready", "Ready for the next wave"));
                }
                return true;
            }
        }
        return false;
    }

    private static boolean allStandingPlayersReady(ServerLevel world, ArenaRun run) {
        for (UUID uuid : run.activeParticipantUuids()) {
            if (world.getServer().getPlayerList().getPlayer(uuid) != null && !run.isReadyForNextWave(uuid)) return false;
        }
        return true;
    }

    private static void distributeWaveLoot(ServerLevel world, ArenaControllerBlockEntity controller,
                                           ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        int wave = run.currentWave();
        List<MobArenaRewardData> valid = new ArrayList<>();
        for (MobArenaRewardData reward : spawner.getRewards()) {
            if (wave >= reward.minWave && wave <= reward.maxWave
                && reward.waveFrequency > 0 && (wave - reward.minWave) % reward.waveFrequency == 0) {
                valid.add(reward);
            }
        }
        if (valid.isEmpty()) return;

        List<ServerPlayer> players = onlineParticipants(world, run);
        if (players.isEmpty()) return;
        // One formula for every reward: a row's rolls × the loot modifiers (hardcore ×2, run modifiers,
        // events, and on per-player rows each player's LuckPerms bonus); the fraction is the chance of
        // one more roll.
        net.ledok.arenas_ld.rewards.RunRewardContext runContext = net.ledok.arenas_ld.rewards.RunRewardContext.of(
            controller.activityId(), null, net.ledok.arenas_ld.rewards.RewardModifiers.Mode.ARENA,
            run.hardcoreEnabled(), run.runModifiers(), run.startPartySize(), run.finishPartySize());
        List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers =
            net.ledok.arenas_ld.rewards.RewardModifiers.forRun(runContext);

        // Per-player rows roll arena_player_row_rolls times their rolls (live: 3, what the old LuckPerms
        // arena_loot_rolls 3 gave everyone).
        double rowRolls = Math.max(0, net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().arena_player_row_rolls);
        Map<UUID, List<ItemStack>> perPlayerLoot = new HashMap<>();
        for (MobArenaRewardData reward : valid) {
            if (reward.perPlayer) {
                for (ServerPlayer player : players) {
                    var perks = net.ledok.arenas_ld.util.EndRewardPerks.resolve(
                        run.perkSnapshots(), player.getUUID(), true, net.ledok.arenas_ld.util.EndRewardPerks.Mode.ARENA);
                    int rolls = net.ledok.arenas_ld.rewards.RewardPayout.compute(reward.rolls * rowRolls, 0, 0,
                        rowModifiers(net.ledok.arenas_ld.rewards.RewardPayout.join(perks.modifiers(), runModifiers)), false, world.random).rolls();
                    if (rolls > 0) {
                        perPlayerLoot.computeIfAbsent(player.getUUID(), k -> new ArrayList<>())
                            .addAll(RewardDelivery.rollLoot(world, reward.lootTableId, player, player.position(), rolls,
                                runContext));
                    }
                }
            } else {
                // Communal rolls: scattered on the arena floor for anyone. Rolled once for the whole
                // party, so only the run's modifiers apply, not anyone's LuckPerms bonus.
                int communal = net.ledok.arenas_ld.rewards.RewardPayout.compute(reward.rolls, 0, 0, rowModifiers(runModifiers), false, world.random).rolls();
                for (int i = 0; i < communal; i++) {
                    ServerPlayer player = players.get(world.random.nextInt(players.size()));
                    rollLootTableToWorld(world, run, reward.lootTableId, player, runContext);
                }
            }
        }

        for (ServerPlayer player : players) {
            List<ItemStack> stacks = perPlayerLoot.get(player.getUUID());
            if (stacks == null || stacks.isEmpty()) continue;
            net.ledok.arenas_ld.util.Payouts.player(world.getServer(), "The wave loot", player.getUUID(), () -> {
                List<net.ledok.arenas_ld.packet.LootRewardPayload.Entry> delivered =
                    RewardDelivery.giveStacks(player, stacks, "ARENA_LOOT");
                RewardDelivery.notify(player, net.ledok.arenas_ld.packet.LootRewardPayload.Source.ARENA_WAVE,
                    delivered, 0L, 0);
            });
        }
    }

    /** Wave rows have no XP to convert into: items-to-XP leaves them alone. */
    private static List<net.ledok.arenas_ld.rewards.RewardModifier> rowModifiers(List<net.ledok.arenas_ld.rewards.RewardModifier> modifiers) {
        List<net.ledok.arenas_ld.rewards.RewardModifier> out = new ArrayList<>(modifiers);
        out.removeIf(m -> m.kind() == net.ledok.arenas_ld.rewards.RewardModifier.Kind.CONVERT);
        return out;
    }

    private static void rollLootTableToWorld(ServerLevel world, ArenaRun run, String lootTableId, ServerPlayer player,
                                             net.ledok.arenas_ld.rewards.RunRewardContext runContext) {
        // Through RewardDelivery: same GIFT roll, and a failing table is logged instead of thrown.
        RewardDelivery.rollLoot(world, lootTableId, player, Vec3.atCenterOf(run.spawnerPos()), runContext).forEach(stack -> {
            double x = run.spawnerPos().getX() + 0.5 + (world.random.nextDouble() * 8.0) - 4.0;
            double y = run.spawnerPos().getY() + 3.5;
            double z = run.spawnerPos().getZ() + 0.5 + (world.random.nextDouble() * 8.0) - 4.0;
            ItemEntity item = new ItemEntity(world, x, y, z, stack);
            item.setDeltaMovement(world.random.nextDouble() * 0.2 - 0.1, 0.4, world.random.nextDouble() * 0.2 - 0.1);
            world.addFreshEntity(item);
        });
    }

    private static void applyWaveCompletionBonus(ServerLevel world, ArenaRun run) {
        float pct = Math.min(1.0f, run.currentWave() / 100.0f);
        for (ServerPlayer player : onlineParticipants(world, run)) {
            if (player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) continue;
            player.heal(player.getMaxHealth() * pct);
            for (ItemStack stack : player.getArmorSlots()) repair(stack, pct);
            repair(player.getMainHandItem(), pct);
            repair(player.getOffhandItem(), pct);
        }
    }

    private static void repair(ItemStack stack, float pct) {
        if (stack.isDamageableItem()) {
            int amount = (int) (stack.getMaxDamage() * pct);
            stack.setDamageValue(Math.max(0, stack.getDamageValue() - amount));
        }
    }

    /** Revive every downed party member between waves at the nearest respawn point; who lies on the ground stands up there. */
    private static void reviveDowned(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        net.ledok.arenas_ld.util.RescueCompat.standUp(world.getServer(), run.participants().keySet());
        for (UUID uuid : new ArrayList<>(run.downedPlayers().keySet())) {
            ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
            if (player == null || run.disconnectedAt().containsKey(uuid)) {
                // Away (or just logging in, see handlePlayerReconnect): still down, so the next wave isn't sized for them.
                run.waveClearedWhileAway(uuid);
                continue;
            }
            run.clearDowned(uuid);
            RunParticipant participant = run.participants().get(uuid);
            if (participant != null && participant.status() != ParticipantStatus.REMOVED) {
                run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, world.getGameTime()));
            }
            net.ledok.arenas_ld.util.DownedSpectators.release(player);
            player.setGameMode(run.survivalMode() ? GameType.SURVIVAL : GameType.ADVENTURE);
            player.setHealth(player.getMaxHealth());
            teleportToRespawn(world, run, spawner, player);
        }
    }

    private static void teleportToRespawn(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner, ServerPlayer player) {
        BlockPos target = spawner.getAbsoluteEntrancePos();
        List<BlockPos> offsets = spawner.getRespawnPointOffsets();
        if (!offsets.isEmpty()) {
            Vec3 pos = player.position();
            target = offsets.stream().map(run.spawnerPos()::offset)
                .min(Comparator.comparingDouble(p -> pos.distanceToSqr(p.getX() + 0.5, p.getY(), p.getZ() + 0.5)))
                .orElse(target);
        }
        ServerLevel entranceWorld = world.getServer().getLevel(spawner.getEntranceDimension());
        if (entranceWorld != null) {
            player.teleportTo(entranceWorld, target.getX() + 0.5, target.getY(), target.getZ() + 0.5,
                player.getYRot(), player.getXRot());
        }
    }

    // ── Win / loss / closing ───────────────────────────────────────────────────

    private static void handleWin(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        if (run.outcome() != ArenaOutcome.IN_PROGRESS) return; // won or lost once
        run.setOutcome(ArenaOutcome.COMPLETED);
        for (UUID uuid : run.practice() ? java.util.Set.<UUID>of() : run.lootEligibleUuids()) {
            net.ledok.arenas_ld.util.PlayerStatsStore.get(world.getServer())
                .recordWin(uuid, net.ledok.arenas_ld.util.PlayerStatsStore.Mode.ARENA);
        }
        broadcast(world, run, Component.translatable("message.arenas_ld.arena.completed", run.currentWave()));
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.victory").withStyle(net.minecraft.ChatFormatting.GREEN), null,
            net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        enterClosing(world, controller, run);
    }

    /** Reports the finished run (after the payout in enterClosing) to {@code ArenasApi} run listeners. */
    private static void fireRunResult(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run,
                                      ArenasApi.Outcome outcome) {
        net.ledok.arenas_ld.activity.RunEvents.fire(controller, null, outcome,
            run.startTick(), world.getGameTime(),
            run.currentWave(), run.participants());
    }

    /** What the API reports: a missing spawner ({@link ArenaOutcome#FORCED}) is a plain loss, only a staff end is FORCED. */
    private static ArenasApi.Outcome apiOutcome(ArenaOutcome outcome) {
        return switch (outcome) {
            case COMPLETED -> ArenasApi.Outcome.WIN;
            case STAFF_ENDED -> ArenasApi.Outcome.FORCED;
            default -> ArenasApi.Outcome.LOSS;
        };
    }

    private static void handleLoss(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run,
                                   ArenaOutcome outcome, String reason) {
        if (run.outcome() != ArenaOutcome.IN_PROGRESS) return; // won or lost once
        run.setOutcome(outcome);
        ArenasLdMod.LOGGER.info("Arena run ended at {} ({}): {}", run.spawnerPos(), outcome, reason);
        broadcast(world, run, outcome == ArenaOutcome.STAFF_ENDED
            ? Component.translatable("message.arenas_ld.arena.ended_by_admin")
            : Component.translatable("message.arenas_ld.arena.run_over", run.currentWave()));
        net.ledok.arenas_ld.util.RunFeedback.toAll(world, run.participants().keySet(),
            Component.translatable("title.arenas_ld.defeat").withStyle(net.minecraft.ChatFormatting.RED), null,
            net.minecraft.sounds.SoundEvents.ANVIL_LAND, 0.6f, 0.7f);
        enterClosing(world, controller, run);
    }

    private static void enterClosing(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        if (!run.practice()) {
            // Now, not at the end of the exit timer: [Exit Now] takes players out of the run before that.
            net.ledok.arenas_ld.util.Payouts.step("The arena's records", () -> recordWaves(world, controller, run));
            net.ledok.arenas_ld.util.Payouts.step("The arena's reward", () -> payoutSummary(world, controller, run));
            fireRunResult(world, controller, run, apiOutcome(run.outcome()));
        }
        startClosing(world, controller, run);
    }

    /** The wave reached, for everyone still in the run: their own best and the leaderboard. Safe to repeat. */
    private static void recordWaves(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        List<String> names = new ArrayList<>();
        for (UUID uuid : run.lootEligibleUuids()) {
            net.ledok.arenas_ld.util.PlayerStatsStore.get(world.getServer()).recordArenaWave(uuid, run.currentWave());
            names.add(run.participants().get(uuid).playerName());
        }
        controller.recordBoard(run.currentWave(), names);
    }

    private static void startClosing(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        discardAliveMobs(world, run);
        run.setPhase(ArenaPhase.CLOSING);
        net.ledok.arenas_ld.util.RescueCompat.standUp(world.getServer(), run.participants().keySet());
        int closeTicks = run.practice() ? 0 : Math.max(0, controller.getCloseTimerSeconds() * 20);
        run.setInitialCloseTimerTicks(closeTicks);
        run.setCloseTimerTicks(closeTicks);
        boolean anyRemaining = run.participants().values().stream().anyMatch(p -> p.status() != ParticipantStatus.REMOVED);
        if (closeTicks <= 0 || !anyRemaining) { // nobody left to wait for: no empty exit timer (as in raids)
            finalizeRun(world, controller, run);
            return;
        }
        // Swap the wave clock for the close countdown right away, not on the next second tick.
        RunHudSync.send(world, hudTargets(run), closeHudPayload(run));
        sendExitPrompt(world, run);
    }

    /** Offers each remaining participant a clickable "[Exit Now]" to skip the close timer. */
    private static void sendExitPrompt(ServerLevel world, ArenaRun run) {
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
     * Ends one run as staff ({@code ArenasApi.forceEnd}). A run still going takes the loss path
     * as {@link ArenaOutcome#STAFF_ENDED}: the usual payout for the waves reached, mobs discarded,
     * run listeners told {@code Outcome.FORCED} (once), then the normal exit timer. A run already
     * on its exit timer is closed now, keeping its result (no second payout or event); a stuck DONE
     * run (an unknown saved phase) has its mobs discarded and is closed the same way.
     *
     * @param controllerLevel the controller's level, used when the run's dimension is gone
     * @return whether the run was ended or closed
     */
    public static boolean forceEnd(ServerLevel controllerLevel, ArenaControllerBlockEntity controller, ArenaRun run) {
        ServerLevel spawnerLevel = controllerLevel.getServer().getLevel(run.spawnerDimension());
        // Without its dimension the run never ticks; the end itself only needs the server.
        ServerLevel world = spawnerLevel != null ? spawnerLevel : controllerLevel;
        switch (run.phase()) {
            case STARTING, RUNNING -> {
                if (run.outcome() != ArenaOutcome.IN_PROGRESS) {
                    return false; // already ending (a run listener reacting to this run's result)
                }
                handleLoss(world, controller, run, ArenaOutcome.STAFF_ENDED, "Ended by an admin.");
                if (spawnerLevel == null && run.phase() == ArenaPhase.CLOSING) {
                    finalizeRun(world, controller, run); // nothing would count its exit timer down
                }
            }
            case CLOSING -> finalizeRun(world, controller, run);
            case DONE -> {
                // Never went through enterClosing: its wave mobs (persistent) would greet the next party.
                discardAliveMobs(world, run);
                finalizeRun(world, controller, run);
            }
        }
        controller.markDirtyAndSync();
        return true;
    }

    /** Discards the run's mobs that are loaded and forgets them all. */
    private static void discardAliveMobs(ServerLevel world, ArenaRun run) {
        for (UUID uuid : new ArrayList<>(run.aliveMobs())) {
            Entity e = world.getEntity(uuid);
            // Audit L10: a dying split slime would split on the discard, its parts left untracked.
            if (e != null) net.ledok.arenas_ld.util.RunSplits.discardWithoutSplit(e);
        }
        run.clearAliveMobs();
    }

    /** One run as {@code ArenasApi.status} shows it; reads only the run itself. */
    public static ArenasApi.RunStatus runStatus(ArenaRun run, long gameTime) {
        Component phase;
        long ticksLeft;
        if (run.phase() == ArenaPhase.CLOSING) {
            phase = Component.translatable(switch (run.outcome()) {
                case COMPLETED -> "status.arenas_ld.arena.closing_won";
                case STAFF_ENDED -> "status.arenas_ld.arena.closing_forced";
                default -> "status.arenas_ld.arena.closing_lost";
            });
            ticksLeft = Math.max(0, run.closeTimerTicks());
        } else if (run.phase() == ArenaPhase.STARTING || run.prepareTicksRemaining() > 0 || run.currentWave() <= 0) {
            phase = Component.translatable("status.arenas_ld.arena.prepare");
            ticksLeft = run.prepareTicksRemaining() > 0 ? run.prepareTicksRemaining() : -1;
        } else if (run.betweenWaveTicksRemaining() > 0) {
            phase = Component.translatable("status.arenas_ld.arena.next_wave", run.currentWave() + 1);
            ticksLeft = run.betweenWaveTicksRemaining();
        } else {
            phase = run.maxWave() > 0
                ? Component.translatable("status.arenas_ld.arena.wave_of", run.currentWave(), run.maxWave())
                : Component.translatable("status.arenas_ld.arena.wave", run.currentWave());
            // 0 means the wave has no timer (see tickRunning).
            ticksLeft = run.waveTicksRemaining() > 0 ? run.waveTicksRemaining() : -1;
        }
        List<UUID> players = new ArrayList<>();
        for (RunParticipant participant : run.participants().values()) {
            if (participant.status() != ParticipantStatus.REMOVED) players.add(participant.playerUuid());
        }
        return new ArenasApi.RunStatus(new ArenasApi.InstanceRef(run.spawnerDimension(), run.spawnerPos()), null,
            players, phase, Math.max(0L, gameTime - run.startTick()), ticksLeft, run.phase() == ArenaPhase.CLOSING);
    }

    /**
     * Pulls a single player out of their arena run before its shared timers elapse. Mirrors
     * {@code DungeonRunLifecycle#exitEarly}:
     * <ul>
     *   <li>CLOSING — the run already ended; they skip the close-timer wait.</li>
     *   <li>STARTING/RUNNING — a voluntary mid-run forfeit: they're sent home and removed (no
     *       payout), and the run goes on for the rest of the party, or ends as abandoned next tick
     *       if nobody is left in it.</li>
     * </ul>
     *
     * @return true if the player was in an arena run and was removed; false otherwise.
     */
    public static boolean exitEarly(net.minecraft.server.MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        for (ArenaControllerBlockEntity.ControllerKey key : ArenaControllerBlockEntity.getControllers()) {
            ServerLevel world = server.getLevel(key.dimension());
            if (world == null) continue;
            if (!(world.getBlockEntity(key.pos()) instanceof ArenaControllerBlockEntity controller)) continue;
            for (ArenaRun run : controller.getActiveRuns().values()) {
                if (run.phase() == ArenaPhase.DONE) continue;
                RunParticipant participant = run.participants().get(uuid);
                if (participant == null || participant.status() == ParticipantStatus.REMOVED) continue;
                // The run lives in its spawner's dimension, which needn't be the controller's: using
                // the controller's level here looked the spawner up (loading a chunk) at the right
                // coordinates in the wrong dimension, and finalize then missed it.
                ServerLevel runWorld = server.getLevel(run.spawnerDimension());
                if (runWorld == null) runWorld = world;
                // Through RunExit a mid-run leave is flagged as a forfeit here too (4.47.0): the arena's own
                // copy of this sequence never called RunStats.markForfeit.
                return net.ledok.arenas_ld.util.RunExit.leave(server, player, exitAdapter(runWorld, controller, run));
            }
        }
        return false;
    }

    /**
     * This arena run seen by {@link net.ledok.arenas_ld.util.RunExit}, the shared one-player way out.
     *
     * @param world the run's spawner level (the controller's if that dimension is gone)
     */
    private static net.ledok.arenas_ld.util.RunExit.Adapter exitAdapter(ServerLevel world, ArenaControllerBlockEntity controller,
                                                                       ArenaRun run) {
        return new net.ledok.arenas_ld.util.RunExit.Adapter() {
            @Override public String mode() { return "arena"; }
            @Override public Map<UUID, RunParticipant> participants() { return run.participants(); }
            @Override public boolean ended() { return run.phase() == ArenaPhase.CLOSING; }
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
            }
            @Override public String busyReason() { return BUSY_REASON; }
            @Override public void leavePartyTeam(String playerName) {
                net.ledok.arenas_ld.util.RunPartyTeams.remove(world, partyTeamNameFor(run), playerName);
            }
            @Override public net.ledok.arenas_ld.util.RunLeftovers.RunKey leftoversKey() {
                return net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run);
            }
            // 4.61.0 (audit M10): out of the run for good: out of its lobby too, so they can join or make another one
            // now (the raid's rule).
            @Override public void leftForGood(UUID player) {
                if (controller != null) controller.dropFromRunningLobby(run, player);
            }
            @Override public void finishRun() {
                if (controller != null) finalizeRun(world, controller, run);
            }
        };
    }

    private static void tickClosing(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        run.setCloseTimerTicks(run.closeTimerTicks() - 1);
        updateCloseTimerBossBar(world, run);
        if (run.closeTimerTicks() <= 0) finalizeRun(world, controller, run);
    }

    /** Non-linear end-of-run summary: currency + skill XP scaled by deepest wave reached. */
    private static void payoutSummary(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        int waves = run.paidWaves(); // audit L15: a wave the party failed isn't paid
        if (waves <= 0) return;
        List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers = runModifiers(controller, run);
        for (UUID uuid : run.lootEligibleUuids()) {
            net.ledok.arenas_ld.util.Payouts.player(world.getServer(), "The arena reward", uuid,
                () -> paySummary(world, controller, run, uuid, waves, runModifiers));
        }
    }

    private static List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers(ArenaControllerBlockEntity controller, ArenaRun run) {
        return net.ledok.arenas_ld.rewards.RewardModifiers.forRun(
            net.ledok.arenas_ld.rewards.RunRewardContext.of(controller.activityId(), null,
                net.ledok.arenas_ld.rewards.RewardModifiers.Mode.ARENA, run.hardcoreEnabled(), run.runModifiers(),
                run.startPartySize(), run.finishPartySize()));
    }

    /** One player's share of the end-of-run summary for {@code waves} waves. */
    private static void paySummary(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run, UUID uuid, int waves,
                                   List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers) {
        long currency = controller.computeCurrencyReward(waves);
        int xp = controller.computeXpReward(waves);
        boolean skillsLoaded = ArenasPlatform.INSTANCE.isModLoaded("puffish_skills");
        ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
        // The run's modifiers plus the player's LuckPerms bonuses: live when online, else the
        // run-start snapshot.
        net.ledok.arenas_ld.util.EndRewardPerks perks = net.ledok.arenas_ld.util.EndRewardPerks.resolve(
            run.perkSnapshots(), uuid, player != null, net.ledok.arenas_ld.util.EndRewardPerks.Mode.ARENA);
        net.ledok.arenas_ld.rewards.RewardPayout payout = net.ledok.arenas_ld.rewards.RewardPayout.compute(0, currency, xp,
            // 4.61.0 (audit M15): no conversions for a winner who can't be paid XP (offline, no Puffish Skills).
            net.ledok.arenas_ld.rewards.RewardPayout.conversionsIfXpPaid(
                net.ledok.arenas_ld.rewards.RewardPayout.join(perks.modifiers(), runModifiers), player != null && skillsLoaded),
            true, world.random)
            // 4.53.3: arenas have no run level, so only currency_cap_unleveled applies (0 = none).
            .withCurrencyCap(net.ledok.arenas_ld.rewards.CurrencyCap.forLevel(-1));
        long playerCurrency = payout.currency();
        int playerXp = payout.xp();
        RewardDelivery.giveCurrency(world.getServer(), uuid, playerCurrency, "ARENA_REWARD",
            RewardDelivery.rewardNote(controller.activityId(), null, -1, "wave " + waves));
        if (player == null) {
            return;
        }
        int grantedXp = 0;
        if (playerXp > 0 && skillsLoaded && PuffishSkillsCompat.addExperience(player, playerXp)) {
            grantedXp = playerXp;
        }
        player.sendSystemMessage(Component.translatable("message.arenas_ld.arena.summary", waves, playerCurrency, playerXp));
        payout.tell(player, false);
        RewardDelivery.notify(player, net.ledok.arenas_ld.packet.LootRewardPayload.Source.ARENA_SUMMARY,
            java.util.List.of(), RewardDelivery.displayableCurrency(playerCurrency), grantedXp);
    }

    private static void finalizeRun(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        for (UUID uuid : run.practice() ? java.util.Set.<UUID>of() : run.lootEligibleUuids()) {
            net.ledok.arenas_ld.util.PlayerStatsStore.get(world.getServer())
                .recordArenaWave(uuid, run.currentWave());
        }
        List<String> names = new ArrayList<>();
        for (UUID uuid : run.participants().keySet()) {
            RunParticipant p = run.participants().get(uuid);
            if (p != null && p.isEligibleForLoot()) {
                names.add(p.playerName());
                if (run.practice()) net.ledok.arenas_ld.util.BusyStateCompat.clearBusy(uuid, BUSY_REASON);
            }
            restoreToReturnPoint(world, run, uuid);
        }
        net.ledok.arenas_ld.util.RunPartyTeams.teardown(world, partyTeamNameFor(run),
            net.ledok.arenas_ld.util.RunPartyTeams.legacyTeamName("ald_a_", run.spawnerPos()),
            run.participants().values().stream().map(RunParticipant::playerName).toList());
        RunHudSync.hide(world, hudTargets(run));
        run.setPhase(ArenaPhase.DONE);
        net.ledok.arenas_ld.util.RunChunkTickets.release(world.getServer(), chunkOwner(run));
        controller.onArenaEnded(run.instanceKey(), run.practice() ? 0 : run.currentWave(), names);
    }

    // ── Per-player handlers (invoked from the mixin via the manager in a later phase) ──

    public static void handlePlayerDown(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;
        if (player.gameMode.getGameModeForPlayer() == GameType.SPECTATOR) return;
        if (run.downedPlayers().containsKey(player.getUUID())) return;

        // SURVIVE_UNTOUCHED objective is failed the moment anyone goes down.
        if (run.currentObjective() == ObjectiveType.SURVIVE_UNTOUCHED) failObjective(world, run);

        run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, world.getGameTime()));
        run.setDowned(new DownedPlayer(player.getUUID(), resolveRespawnTicks(controller)));
        // 0 means "this wave has no timer", and the timeout fires on the tick that counts down to 0.
        // So penalize only a running timer, and stop at 1: the next tick then times the wave out.
        // Clamping to 0 here would switch the timer off and make the wave unlosable on time.
        int waveTimerBefore = run.waveTicksRemaining();
        if (run.waveTicksRemaining() > 0) {
            run.setWaveTicksRemaining(Math.max(1, run.waveTicksRemaining() - resolveDeathPenaltyTicks(controller)));
        }
        player.setHealth(player.getMaxHealth());
        player.setGameMode(GameType.SPECTATOR);
        // Watching a teammate, or held near where they fell (not a free spectator).
        net.ledok.arenas_ld.util.DownedSpectators.down(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
        // Arenas keep no run stats today, so this stays the plain line until they do (the recap needs the cause);
        // arena players come back with the next wave and there are no run details to link.
        player.sendSystemMessage(net.ledok.arenas_ld.util.DownedRecap.line(player,
            Component.translatable("message.arenas_ld.arena.you_are_downed"),
            waveTimerBefore - run.waveTicksRemaining(), -1, false));
    }

    /** A deadly hit put a player on the ground ({@code RescueCompat}): no death yet, but SURVIVE_UNTOUCHED is failed. */
    public static void onPlayerOnGround(ServerLevel world, ArenaRun run) {
        if (run.currentObjective() == ObjectiveType.SURVIVE_UNTOUCHED) failObjective(world, run);
    }

    /**
     * Audit L11: whether a lethal hit on this run's player comes after the fight (the exit timer). Nobody is downed then
     * (no wave revives them any more, so they'd stay a spectator to the end): {@link #standUpAfterFight} instead.
     */
    public static boolean fightOver(ArenaRun run) {
        return run.phase() == ArenaPhase.CLOSING || run.phase() == ArenaPhase.DONE;
    }

    /**
     * Audit L11: a lethal hit, or a reconnect, after the fight: the player is back on their feet at the nearest respawn
     * point (full health, as a revive) and waits out the exit timer with the others, still on the run's board. With the
     * spawner gone there is no respawn point: they go home now, as by Exit Now.
     */
    public static void standUpAfterFight(ServerLevel world, @Nullable ArenaControllerBlockEntity controller, ArenaRun run,
                                         ServerPlayer player) {
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant != null && participant.status() != ParticipantStatus.REMOVED) {
            ArenaSpawnerBlockEntity spawner = spawnerFor(world, run);
            if (spawner != null) {
                run.clearDowned(player.getUUID());
                if (participant.status() != ParticipantStatus.ACTIVE) {
                    run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, world.getGameTime()));
                }
                net.ledok.arenas_ld.util.DownedSpectators.release(player);
                player.setGameMode(run.survivalMode() ? GameType.SURVIVAL : GameType.ADVENTURE);
                player.setHealth(player.getMaxHealth());
                teleportToRespawn(world, run, spawner, player);
            } else {
                net.ledok.arenas_ld.util.RunExit.leave(world.getServer(), player, exitAdapter(world, controller, run));
            }
        }
        if (player.getHealth() <= 0.0F) {
            player.setHealth(player.getMaxHealth()); // the death is cancelled: never left at 0 health
        }
    }

    public static void handlePlayerHardcoreDeath(ServerLevel world, @Nullable ArenaControllerBlockEntity controller,
                                                 ArenaRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;
        // 4.63.8: paid now, once, for the waves cleared by then: nobody of a hardcore party is left at the run's end. What
        // the party-size rewards look at is read before they are out; the payment comes after, so it can't come twice.
        int waves = run.practice() || controller == null ? 0 : run.clearedWaves();
        List<net.ledok.arenas_ld.rewards.RewardModifier> runModifiers = waves > 0 ? runModifiers(controller, run) : List.of();
        // Not a forfeit; the shared sequence also hides their timer HUD, which this path used to leave up.
        // 4.61.0 (audit M10): with the controller, so the knocked-out player also leaves the running lobby.
        net.ledok.arenas_ld.util.RunExit.knockOut(world.getServer(), player, exitAdapter(world, controller, run),
            Component.translatable("message.arenas_ld.arena.hardcore_death").withStyle(net.minecraft.ChatFormatting.RED));
        if (waves > 0) {
            net.ledok.arenas_ld.util.Payouts.player(world.getServer(), "The arena record", player.getUUID(), () -> {
                net.ledok.arenas_ld.util.PlayerStatsStore.get(world.getServer()).recordArenaWave(player.getUUID(), run.currentWave());
                controller.recordBoard(run.currentWave(), List.of(participant.playerName()));
            });
            net.ledok.arenas_ld.util.Payouts.player(world.getServer(), "The arena reward", player.getUUID(),
                () -> paySummary(world, controller, run, player.getUUID(), waves, runModifiers));
        }
    }

    public static void handlePlayerDisconnect(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) return;
        boolean down = run.downedPlayers().containsKey(player.getUUID())
            || !run.hardcoreEnabled() && net.ledok.arenas_ld.util.RescueCompat.isDown(player); // on the ground: not standing
        run.markAway(player.getUUID(), !world.getServer().isRunning() ? ArenaRun.Away.RESTART // everyone, also who was down
            : down ? ArenaRun.Away.DOWN : ArenaRun.Away.STANDING);
        run.markDisconnected(player.getUUID(), world.getGameTime());
        // Hardcore (4.62.2): held like anyone who drops, and out of the run once they are away too long
        // (tickDisconnectedPlayers). The disconnect every player gets when the server stops is no rage-quit.
        if (run.hardcoreEnabled() && world.getServer().isRunning()) {
            run.markHardcoreAway(player.getUUID());
        }
        controller.setChanged(); // after the last tick at shutdown, so it reaches the save
        if (!run.downedPlayers().containsKey(player.getUUID())) {
            run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, world.getGameTime()));
            run.setDowned(new DownedPlayer(player.getUUID(), resolveRespawnTicks(controller)));
        }
    }

    public static void handlePlayerReconnect(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run, ServerPlayer player) {
        if (player == null || run == null) return;
        RunParticipant participant = run.participants().get(player.getUUID());
        if (participant == null) return;
        ArenaRun.Away away = run.away(player.getUUID());
        boolean wasAway = away != null;
        boolean hardcoreAway = run.isHardcoreAway(player.getUUID());
        run.clearDisconnected(player.getUUID());
        if (participant.status() == ParticipantStatus.REMOVED) {
            run.clearDowned(player.getUUID());
            restoreToReturnPoint(world, run, player.getUUID());
            // Consumed, as exit and hardcore death-out do: otherwise finalizeRun restores them again
            // when the run ends, pulling them back from wherever they have gone since.
            run.removeReturnPoint(player.getUUID());
            return;
        }
        // 4.60.4 (audit H3): BusyLib keeps busy marks in memory only; after a restart they're gone. Still in the run:
        // busy again, before any early return below. Dungeons always did this.
        net.ledok.arenas_ld.util.BusyStateCompat.setBusy(player.getUUID(), BUSY_REASON);
        boolean downed = run.downedPlayers().containsKey(player.getUUID());
        if (!wasAway && !downed) {
            return; // never left the run (it started as they joined): nothing to restore
        }
        if (fightOver(run)) {
            // Audit L11: back during the exit timer: no wave revives anyone any more, so not downed again.
            standUpAfterFight(world, controller, run, player);
            return;
        }
        boolean partyAway = run.participants().values().stream()
            .filter(p -> p.status() != ParticipantStatus.REMOVED && !p.playerUuid().equals(player.getUUID()))
            .noneMatch(p -> world.getServer().getPlayerList().getPlayer(p.playerUuid()) != null);
        ArenaSpawnerBlockEntity spawner = spawnerFor(world, run);
        // 4.63.8: leaving never costs the place. Back in now when no wave is being fought without them: between two waves,
        // after the whole party was away or the server stopped, and when nobody else stands. Hardcore always (one life).
        boolean fightGoesOn = run.currentWave() > 0 && !run.betweenWaves() && !run.activeParticipantUuids().isEmpty();
        if (wasAway && spawner != null
                && (hardcoreAway || away != ArenaRun.Away.DOWN && (away.atOnce || partyAway || !fightGoesOn))) {
            // It never heals or revives either: with the health they left with (as in dungeons), so a relog at low health
            // can't replace a death by a revive. Full only when a restart, or a wave cleared since they fell, gives it.
            float health = away.fullHealth && !hardcoreAway ? player.getMaxHealth()
                : Math.clamp(player.getHealth(), 1.0F, player.getMaxHealth());
            run.clearDowned(player.getUUID());
            run.updateParticipant(participant.withStatus(ParticipantStatus.ACTIVE, world.getGameTime()));
            net.ledok.arenas_ld.util.DownedSpectators.release(player);
            player.setGameMode(run.survivalMode() ? GameType.SURVIVAL : GameType.ADVENTURE);
            player.setHealth(health);
            teleportToRespawn(world, run, spawner, player);
            return;
        }
        // Still part of the run: down when they left, or the others are in the middle of a wave. They wait it out as a
        // spectator and stand up when it is cleared (reviveDowned only brings back the downed).
        if (!downed) {
            run.setDowned(new DownedPlayer(player.getUUID(), resolveRespawnTicks(controller)));
        }
        if (participant.status() != ParticipantStatus.DOWNED) {
            run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, world.getGameTime()));
        }
        player.setGameMode(GameType.SPECTATOR);
        player.setHealth(player.getMaxHealth());
        net.ledok.arenas_ld.util.DownedSpectators.rejoined(player, net.ledok.arenas_ld.util.DownedSpectators.RunView.of(run));
    }

    /**
     * Participants offline with no disconnect on record (the server stopped without one, a crash):
     * handled as if they had just disconnected, so their grace starts now.
     */
    private static void recordUnrecordedDisconnects(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        long now = world.getGameTime();
        for (RunParticipant participant : new ArrayList<>(run.participants().values())) {
            UUID uuid = participant.playerUuid();
            if (participant.status() == ParticipantStatus.REMOVED || run.disconnectedAt().containsKey(uuid)
                    || world.getServer().getPlayerList().getPlayer(uuid) != null) {
                continue;
            }
            run.markAway(uuid, ArenaRun.Away.RESTART);
            run.markDisconnected(uuid, now);
            if (!run.downedPlayers().containsKey(uuid)) {
                run.updateParticipant(participant.withStatus(ParticipantStatus.DOWNED, now));
                run.setDowned(new DownedPlayer(uuid, resolveRespawnTicks(controller)));
            }
            controller.setChanged();
        }
    }

    private static void tickDisconnectedPlayers(ServerLevel world, ArenaControllerBlockEntity controller, ArenaRun run) {
        if (run.disconnectedAt().isEmpty()) return;
        long now = world.getGameTime();
        int grace = controller.getDisconnectGraceTicks();
        for (Map.Entry<UUID, Long> entry : new HashMap<>(run.disconnectedAt()).entrySet()) {
            if (now - entry.getValue() <= grace) continue;
            // Since 4.47.0 the way home is persisted now (sent home on login), as in dungeons and raids,
            // instead of waiting in the run for the reconnect or the run's end; the party is told.
            net.ledok.arenas_ld.util.RunExit.expire(world.getServer(), entry.getKey(), exitAdapter(world, controller, run));
        }
    }

    /** The run's no-friendly-fire player team. */
    private static String partyTeamNameFor(ArenaRun run) {
        return net.ledok.arenas_ld.util.RunPartyTeams.teamName("ald_a_", run.spawnerDimension(), run.spawnerPos());
    }

    private static void leavePartyTeam(ServerLevel world, ArenaRun run, UUID uuid) {
        RunParticipant participant = run.participants().get(uuid);
        if (participant != null) {
            net.ledok.arenas_ld.util.RunPartyTeams.remove(world, partyTeamNameFor(run), participant.playerName());
        }
    }

    private static void restoreToReturnPoint(ServerLevel world, ArenaRun run, UUID uuid) {
        sendHome(world, run, uuid);
        // Then what they leave behind: summons go, pets and thrown items follow them home.
        net.ledok.arenas_ld.util.RunLeftovers.left(world.getServer(), uuid, net.ledok.arenas_ld.util.RunLeftovers.RunKey.of(run));
    }

    private static void sendHome(ServerLevel world, ArenaRun run, UUID uuid) {
        // Every way out of the run (exit, hardcore death-out, disconnect expiry, the end) passes here.
        leavePartyTeam(world, run, uuid);
        PlayerReturnPoint rp = run.returnPoints().get(uuid);
        if (rp == null) return;
        // Offline at run end / forfeit: persisted, and they're sent home on next login. Leaving an
        // arena wipes status effects (skill buffs, potions), as leaving a dungeon does — also for
        // return points saved before they carried that flag.
        net.ledok.arenas_ld.util.ReturnPoints.sendHome(world.getServer(), uuid, rp);
    }

    // ── Boss bars ──────────────────────────────────────────────────────────────

    private static void updateWaveBossBar(ServerLevel world, ArenaRun run, ArenaSpawnerBlockEntity spawner) {
        if (!RunHudSync.isSendTick(world)) {
            return; // only reads run state; build it when it is actually sent
        }
        Component label;
        int remaining;
        int total;
        if (run.prepareTicksRemaining() > 0) {
            total = Math.max(1, spawner.getPrepareTime() * 20);
            remaining = run.prepareTicksRemaining();
            label = Component.translatable("hud.arenas_ld.arena.prepare");
        } else if (run.betweenWaveTicksRemaining() > 0) {
            total = Math.max(1, spawner.getTimeBetweenWaves() * 20);
            remaining = run.betweenWaveTicksRemaining();
            label = Component.translatable("hud.arenas_ld.arena.next_wave", run.currentWave() + 1);
        } else {
            total = Math.max(1, (spawner.getWaveTimer() + Math.max(0, run.currentWave() - 1) * spawner.getAdditionalTime()) * 20);
            remaining = run.waveTicksRemaining();
            label = Component.translatable("hud.arenas_ld.arena.wave", run.currentWave(), run.aliveMobs().size());
        }
        RunHudSync.tickSend(world, hudTargets(run), new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.RUN, label,
            Math.max(0, remaining), total, run.hardcoreEnabled(),
            net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP));
    }

    private static net.ledok.arenas_ld.packet.RunHudPayload closeHudPayload(ArenaRun run) {
        return new net.ledok.arenas_ld.packet.RunHudPayload(
            net.ledok.arenas_ld.packet.RunHudPayload.Kind.CLOSE,
            Component.translatable("hud.arenas_ld.close"),
            Math.max(0, run.closeTimerTicks()), run.initialCloseTimerTicks(),
            run.hardcoreEnabled(), net.ledok.arenas_ld.packet.RunHudPayload.NO_BOSS_HP);
    }

    private static void updateCloseTimerBossBar(ServerLevel world, ArenaRun run) {
        if (!RunHudSync.isSendTick(world)) {
            return;
        }
        RunHudSync.tickSend(world, hudTargets(run), closeHudPayload(run));
    }

    /** Online, non-removed participants — the audience for the run HUD bar. */
    private static List<UUID> hudTargets(ArenaRun run) {
        List<UUID> targets = new ArrayList<>();
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() != ParticipantStatus.REMOVED) {
                targets.add(entry.getKey());
            }
        }
        return targets;
    }

    // ── Misc helpers ────────────────────────────────────────────────────────────

    /**
     * The run's players who are online and still in it. Players who left for good (/exit, a hardcore knock-out, an
     * expired disconnect grace) stay in {@code participants()} as REMOVED: 4.60.4 (audit H1) leaves them out, so they
     * no longer get the wave loot, heal and gear repair (or the run's chat lines) from wherever they went.
     */
    public static List<ServerPlayer> onlineParticipants(ServerLevel world, ArenaRun run) {
        List<ServerPlayer> players = new ArrayList<>();
        for (Map.Entry<UUID, RunParticipant> entry : run.participants().entrySet()) {
            if (entry.getValue().status() == ParticipantStatus.REMOVED) continue;
            ServerPlayer p = world.getServer().getPlayerList().getPlayer(entry.getKey());
            if (p != null) players.add(p);
        }
        return players;
    }

    private static void broadcast(ServerLevel world, ArenaRun run, Component message) {
        for (ServerPlayer player : onlineParticipants(world, run)) player.sendSystemMessage(message);
    }

    private static int resolveRespawnTicks(ArenaControllerBlockEntity controller) {
        return controller != null ? controller.getRespawnTimeTicks() : DOWNED_RESPAWN_TICKS_FALLBACK;
    }

    private static int resolveDeathPenaltyTicks(ArenaControllerBlockEntity controller) {
        return controller != null ? controller.getDeathTimePenaltyTicks() : DEATH_TIME_PENALTY_FALLBACK;
    }
}
