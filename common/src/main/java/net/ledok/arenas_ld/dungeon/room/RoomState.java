package net.ledok.arenas_ld.dungeon.room;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A room's run state and wave machine (4.51.0, moved out of the room controller block so a room from a dungeon file
 * can run the same way): alive and boss mobs, waves, SURVIVE / REACH_ZONE / PROTECT progress, activated and cleared.
 * The room it belongs to is its {@link RoomHost}; the mobs come from the host's {@link RoomSpawn}s.
 */
public final class RoomState {
    private static final int NEXT_WAVE_DELAY_TICKS = 60; // 3 s between waves
    /** Below this fraction of {@link #currentWaveSize} alive, the stragglers get the glow. */
    private static final double GLOW_FRACTION = 0.15;

    private final RoomHost host;
    private final Set<UUID> aliveMobs = new HashSet<>();
    /** Subset of {@link #aliveMobs} spawned by a boss spawn. When this room has any and they've all died, any
     *  remaining adds are discarded instead of requiring them to be killed too. */
    private final Set<UUID> bossMobs = new HashSet<>();
    /** Sorted distinct wave numbers of the room's spawns, computed at activation. Empty = legacy single-wave. */
    private final List<Integer> waveNumbers = new ArrayList<>();
    private int currentWaveIndex = 0;
    private int nextWaveDelayTicks = -1; // -1 = no countdown running
    /** How many mobs the current wave spawned, for the low-wave glow threshold. 0 = no wave yet. */
    private int currentWaveSize = 0;
    /** True while the current wave has a boss spawn; when all of the wave's bosses die, its remaining adds are
     *  discarded instead of requiring them to be killed too. */
    private boolean bossInCurrentWave = false;
    /** Set for one poll when a between-wave countdown begins, so the lifecycle can telegraph the next wave's spawn
     *  positions to clients. Transient. */
    private boolean waveCountdownJustStarted = false;
    /** Transient: the last activation found nothing that could ever spawn (see {@link #activateOrClearIfEmpty}). */
    private boolean lastActivationEmpty = false;
    /** Transient: the "activation deferred" warning was logged since the last reset. */
    private boolean deferredWarned = false;
    private boolean activated = false;
    private boolean cleared = false;
    /** SURVIVE countdown in ticks, set at activation. -1 = no timer running. */
    private int surviveTicksRemaining = -1;
    /** REACH_ZONE: ticks since activation, for the looping wave schedule (4.44.0). */
    private int zoneTicksElapsed = 0;
    /** REACH_ZONE: active players in the zone and how many it takes, for the HUD. Transient. */
    private int zoneInside = 0;
    private int zoneRequired = 1;
    /** PROTECT target spawned at activation; null when none is alive/tracked. */
    @Nullable private UUID protectTargetUuid = null;
    /** Set for one poll when the protect target is found dead, so the lifecycle can fail the run. Transient (the
     *  saved UUID re-detects death after a restart). */
    private boolean protectTargetDied = false;

    public RoomState(RoomHost host) {
        this.host = host;
    }

    // ---- Saving ----

    /** The saved part of the state (the transient flags are left out). */
    public record Saved(Set<UUID> aliveMobs, Set<UUID> bossMobs, boolean activated, boolean cleared,
                        List<Integer> waveNumbers, int currentWaveIndex, int nextWaveDelayTicks,
                        boolean bossInCurrentWave, int surviveTicksRemaining, Optional<UUID> protectTargetUuid,
                        int currentWaveSize, int zoneTicksElapsed) {
        private static final com.mojang.serialization.Codec<Set<UUID>> UUID_SET = net.minecraft.core.UUIDUtil.CODEC
            .listOf().xmap(list -> (Set<UUID>) new HashSet<>(list), set -> new ArrayList<>(set));

        /**
         * For rooms saved outside a Room Controller block (a dungeon file's rooms live in the boss spawner's save,
         * 4.53.0); the block keeps its own older State layout.
         */
        public static final com.mojang.serialization.Codec<Saved> CODEC =
            com.mojang.serialization.codecs.RecordCodecBuilder.create(i -> i.group(
                UUID_SET.optionalFieldOf("aliveMobs", Set.of()).forGetter(Saved::aliveMobs),
                UUID_SET.optionalFieldOf("bossMobs", Set.of()).forGetter(Saved::bossMobs),
                com.mojang.serialization.Codec.BOOL.optionalFieldOf("activated", false).forGetter(Saved::activated),
                com.mojang.serialization.Codec.BOOL.optionalFieldOf("cleared", false).forGetter(Saved::cleared),
                com.mojang.serialization.Codec.INT.listOf().optionalFieldOf("waveNumbers", List.of()).forGetter(Saved::waveNumbers),
                com.mojang.serialization.Codec.INT.lenientOptionalFieldOf("currentWaveIndex", 0).forGetter(Saved::currentWaveIndex),
                com.mojang.serialization.Codec.INT.lenientOptionalFieldOf("nextWaveDelayTicks", -1).forGetter(Saved::nextWaveDelayTicks),
                com.mojang.serialization.Codec.BOOL.lenientOptionalFieldOf("bossInCurrentWave", false).forGetter(Saved::bossInCurrentWave),
                com.mojang.serialization.Codec.INT.lenientOptionalFieldOf("surviveTicksRemaining", -1).forGetter(Saved::surviveTicksRemaining),
                net.minecraft.core.UUIDUtil.CODEC.optionalFieldOf("protectTargetUuid").forGetter(Saved::protectTargetUuid),
                com.mojang.serialization.Codec.INT.lenientOptionalFieldOf("currentWaveSize", 0).forGetter(Saved::currentWaveSize),
                com.mojang.serialization.Codec.INT.lenientOptionalFieldOf("zoneTicksElapsed", 0).forGetter(Saved::zoneTicksElapsed)
            ).apply(i, Saved::new));

        /** Whether this is an idle room's state (nothing to save). */
        public boolean idle() {
            return !activated && !cleared && aliveMobs.isEmpty() && bossMobs.isEmpty();
        }
    }

    public Saved save() {
        return new Saved(Set.copyOf(aliveMobs), Set.copyOf(bossMobs), activated, cleared, List.copyOf(waveNumbers),
            currentWaveIndex, nextWaveDelayTicks, bossInCurrentWave, surviveTicksRemaining,
            Optional.ofNullable(protectTargetUuid), currentWaveSize, zoneTicksElapsed);
    }

    public void load(Saved saved) {
        aliveMobs.clear();
        aliveMobs.addAll(saved.aliveMobs());
        bossMobs.clear();
        bossMobs.addAll(saved.bossMobs());
        activated = saved.activated();
        cleared = saved.cleared();
        waveNumbers.clear();
        waveNumbers.addAll(saved.waveNumbers());
        currentWaveIndex = saved.currentWaveIndex();
        nextWaveDelayTicks = saved.nextWaveDelayTicks();
        bossInCurrentWave = saved.bossInCurrentWave();
        surviveTicksRemaining = saved.surviveTicksRemaining();
        protectTargetUuid = saved.protectTargetUuid().orElse(null);
        currentWaveSize = saved.currentWaveSize();
        zoneTicksElapsed = saved.zoneTicksElapsed();
    }

    /** Back to idle, without saving (a load uses it too). */
    public void resetFields() {
        activated = false;
        lastActivationEmpty = false;
        deferredWarned = false;
        cleared = false;
        aliveMobs.clear();
        bossMobs.clear();
        waveNumbers.clear();
        currentWaveIndex = 0;
        nextWaveDelayTicks = -1;
        currentWaveSize = 0;
        bossInCurrentWave = false;
        surviveTicksRemaining = -1;
        zoneTicksElapsed = 0;
        zoneInside = 0;
        zoneRequired = 1;
        protectTargetUuid = null;
        protectTargetDied = false;
    }

    // ---- Reading ----

    public Set<UUID> aliveMobs() {
        return Collections.unmodifiableSet(aliveMobs);
    }

    public Set<UUID> bossMobs() {
        return Collections.unmodifiableSet(bossMobs);
    }

    public boolean activated() {
        return activated;
    }

    public boolean cleared() {
        return cleared;
    }

    /** 1-based number of the wave currently in progress, for display. Always 1 for legacy/single-wave rooms. */
    public int waveDisplay() {
        return waveNumbers.isEmpty() ? 1 : Math.min(currentWaveIndex + 1, waveNumbers.size());
    }

    /** Total number of waves this room activated with. 1 for legacy/single-wave rooms. */
    public int totalWaves() {
        return Math.max(1, waveNumbers.size());
    }

    private boolean onFinalWave() {
        return currentWaveIndex >= waveNumbers.size() - 1;
    }

    /** SURVIVE countdown in ticks, or -1 when no timer is running. */
    public int surviveTicksRemaining() {
        return surviveTicksRemaining;
    }

    /**
     * True while waves loop and mob deaths don't clear the room: a running SURVIVE timer, or a REACH_ZONE room
     * (with its zone set) that nobody has reached yet.
     */
    private boolean surviveLooping() {
        return host.objective().type() == RoomObjectiveConfig.Type.SURVIVE && surviveTicksRemaining > 0
            || zoneLooping();
    }

    /** A REACH_ZONE room with a zone, activated and not cleared yet. */
    public boolean zoneLooping() {
        RoomObjectiveConfig objective = host.objective();
        return objective.type() == RoomObjectiveConfig.Type.REACH_ZONE && objective.hasZone() && activated && !cleared;
    }

    public int zoneInside() {
        return zoneInside;
    }

    public int zoneRequired() {
        return zoneRequired;
    }

    @Nullable
    public UUID protectTargetUuid() {
        return protectTargetUuid;
    }

    /** True exactly once after the protect target is found dead; reading it resets the flag. */
    public boolean pollProtectTargetDied() {
        boolean died = protectTargetDied;
        protectTargetDied = false;
        return died;
    }

    /** Protect target health as 0–100, or -1 when no target is alive/tracked. */
    public int protectTargetHealthPercent(ServerLevel world) {
        if (protectTargetUuid == null) {
            return -1;
        }
        return world.getEntity(protectTargetUuid) instanceof LivingEntity living && living.getMaxHealth() > 0.0F
            ? Math.clamp(Math.round(living.getHealth() * 100.0F / living.getMaxHealth()), 0, 100)
            : -1;
    }

    /** True exactly once after a between-wave countdown starts; reading it resets the flag. */
    public boolean pollWaveCountdownStarted() {
        boolean started = waveCountdownJustStarted;
        waveCountdownJustStarted = false;
        return started;
    }

    // ---- Changing ----

    public void markActivated() {
        activated = true;
        host.changed();
    }

    public void markCleared() {
        cleared = true;
        host.changed();
    }

    public void trackSpawnedMob(UUID uuid) {
        aliveMobs.add(uuid);
        host.changed();
    }

    /** Like {@link #trackSpawnedMob(UUID)}, but also marks the mob as a boss for {@link #refreshAliveMobs}. */
    public void trackBossMob(UUID uuid) {
        aliveMobs.add(uuid);
        bossMobs.add(uuid);
        host.changed();
    }

    public void untrackSpawnedMob(UUID uuid) {
        aliveMobs.remove(uuid);
        bossMobs.remove(uuid);
        host.changed();
    }

    /**
     * 4.63.0 (proximity encounters): takes a pack spawned outside the wave machine as this room's one and only wave,
     * activated. The wave machine then tracks it as any wave: refresh, the boss-dies-adds-go rule, the clear. Mobs
     * already tracked stay; nothing is spawned here.
     *
     * @param mobs   every mob of the pack (bosses included)
     * @param bosses the pack's bosses
     */
    public void adoptPack(java.util.Collection<UUID> mobs, java.util.Collection<UUID> bosses) {
        aliveMobs.addAll(mobs);
        aliveMobs.addAll(bosses);
        bossMobs.addAll(bosses);
        waveNumbers.clear();
        waveNumbers.add(1);
        currentWaveIndex = 0;
        nextWaveDelayTicks = -1;
        currentWaveSize = aliveMobs.size();
        bossInCurrentWave = !bossMobs.isEmpty();
        surviveTicksRemaining = -1;
        lastActivationEmpty = false;
        cleared = false;
        activated = true;
        host.changed();
    }

    // ---- Activation ----

    /**
     * Spawns the room's first wave with the tier's health multiplier × {@code partyHealthMultiplier} and marks it
     * activated. No-op (returns 0) when already activated. A room with nothing that could spawn stays deferred.
     *
     * @return the count of mobs that were spawned and tracked
     */
    public int activate(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        if (activated) return 0;
        RoomObjectiveConfig objective = host.objective();
        if (objective.type() == RoomObjectiveConfig.Type.REACH_ZONE && objective.hasZone()) {
            waveNumbers.clear();
            waveNumbers.addAll(collectWaveNumbers(world));
            zoneTicksElapsed = 0;
            currentWaveIndex = 0;
            nextWaveDelayTicks = -1;
            int spawned = waveNumbers.isEmpty() ? 0
                : spawnWave(world, tier.healthMultiplier() * partyHealthMultiplier, waveNumbers.getFirst(), true).size();
            markActivated();
            return spawned;
        }
        lastActivationEmpty = false;
        if (host.spawns(world).isEmpty()) {
            lastActivationEmpty = true;
            warnDeferredOnce("RoomController at {} has no linked spawners; activation deferred");
            return 0;
        }

        List<Integer> waves = collectWaveNumbers(world);
        if (waves.isEmpty()) {
            // No spawner at any linked position (a broken link): kept deferred, as before.
            warnDeferredOnce("RoomController at {} has no linked spawners; activation deferred");
            return 0;
        }

        double healthMultiplier = tier.healthMultiplier() * partyHealthMultiplier;
        // Walk forward past waves whose spawners are all broken so a bad first wave can't soft-lock activation.
        for (int index = 0; index < waves.size(); index++) {
            int spawned = spawnWave(world, healthMultiplier, waves.get(index), true).size();
            if (spawned > 0) {
                if (objective.type() == RoomObjectiveConfig.Type.REACH_ZONE && !objective.hasZone()) {
                    ArenasLdMod.LOGGER.warn(
                        "RoomController at {}: REACH_ZONE objective has no zone set; falling back to kill-all", host.origin());
                }
                zoneTicksElapsed = 0;
                waveNumbers.clear();
                waveNumbers.addAll(waves);
                currentWaveIndex = index;
                nextWaveDelayTicks = -1;
                if (objective.type() == RoomObjectiveConfig.Type.SURVIVE) {
                    surviveTicksRemaining = Math.max(1, objective.surviveSeconds()) * 20;
                }
                if (objective.type() == RoomObjectiveConfig.Type.PROTECT) {
                    spawnProtectTarget(world);
                }
                markActivated();
                return spawned;
            }
        }
        // The spawners are there but none produced a mob (a mob id a pack update removed, all broken).
        lastActivationEmpty = true;
        warnDeferredOnce("RoomController at {} linked spawners but spawned 0 mobs; activation deferred");
        return 0;
    }

    /** The "activation deferred" warning, once per run: linear runs retry activation every tick. */
    private void warnDeferredOnce(String message) {
        if (!deferredWarned) {
            deferredWarned = true;
            ArenasLdMod.LOGGER.warn(message, host.origin());
        }
    }

    /**
     * Linear runs: like {@link #activate}, but a room that can never spawn anything (no spawners, or its spawners
     * yield 0 mobs) is marked activated + cleared, so its door opens instead of the run waiting out its timer. A
     * linked position with no spawner still defers.
     */
    public int activateOrClearIfEmpty(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        int spawned = activate(world, tier, partyHealthMultiplier);
        if (spawned == 0 && !activated && lastActivationEmpty) {
            markActivated();
            markCleared();
            ArenasLdMod.LOGGER.warn("RoomController at {} auto-cleared (0 mobs spawned)", host.origin());
        }
        return spawned;
    }

    /**
     * Like {@link #activate}, but for lock-in rooms: a room that yields 0 mobs is marked activated + cleared
     * instead of deferring, because under lock-in a deferred room is a cage with no key.
     */
    public int activateOrAutoClear(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        int spawned = activate(world, tier, partyHealthMultiplier);
        if (spawned == 0 && !activated) {
            markActivated();
            markCleared();
            ArenasLdMod.LOGGER.warn("RoomController at {} auto-cleared under lock-in (0 mobs spawned)", host.origin());
        }
        return spawned;
    }

    /** Sorted distinct wave numbers across the valid spawns; empty if none is valid. */
    private List<Integer> collectWaveNumbers(ServerLevel world) {
        Set<Integer> waves = new java.util.TreeSet<>();
        for (RoomSpawn spawn : host.spawns(world)) {
            if (spawn.valid()) {
                waves.add(Math.max(1, spawn.wave()));
            }
        }
        return new ArrayList<>(waves);
    }

    /**
     * Spawns every source of {@code waveNumber} and tracks the mobs. {@code logInvalid} limits the "not a spawner"
     * warning to activation so it isn't re-logged for every later wave.
     */
    private List<UUID> spawnWave(ServerLevel world, double healthMultiplier, int waveNumber, boolean logInvalid) {
        bossInCurrentWave = false;
        List<UUID> spawned = new ArrayList<>();
        // The room's mob cap (SURVIVE / REACH_ZONE): only as many as fit under it. Boss spawns always spawn.
        int cap = host.objective().mobCap();
        for (RoomSpawn spawn : host.spawns(world)) {
            if (!spawn.valid()) {
                if (logInvalid) {
                    ArenasLdMod.LOGGER.warn("RoomController at {}: linked position {} is not a spawner",
                        host.origin(), spawn.describe());
                }
                continue;
            }
            if (Math.max(1, spawn.wave()) != waveNumber) continue;
            if (spawn.boss()) {
                for (LivingEntity entity : spawn.spawn(world, healthMultiplier, Integer.MAX_VALUE)) {
                    trackBossMob(entity.getUUID());
                    net.ledok.arenas_ld.stats.RunStats.markBoss(entity);
                    bossInCurrentWave = true;
                    spawned.add(entity.getUUID());
                }
                continue;
            }
            int room = cap > 0 ? cap - aliveMobs.size() : Integer.MAX_VALUE;
            if (room <= 0) continue;
            for (LivingEntity entity : spawn.spawn(world, healthMultiplier, room)) {
                trackSpawnedMob(entity.getUUID());
                spawned.add(entity.getUUID());
            }
        }
        if (!spawned.isEmpty()) {
            currentWaveSize = spawned.size();
        }
        return spawned;
    }

    /**
     * When {@link #GLOW_FRACTION} or less of the current wave is left alive (10 mobs → the last one), the stragglers
     * get a permanent glow so the party can find them. Per wave.
     */
    private void tickLowWaveGlow(ServerLevel world) {
        if (aliveMobs.isEmpty() || currentWaveSize <= 0) {
            return;
        }
        int threshold = Math.max(1, (int) Math.floor(currentWaveSize * GLOW_FRACTION));
        if (aliveMobs.size() > threshold) {
            return;
        }
        for (UUID uuid : aliveMobs) {
            if (world.getEntity(uuid) instanceof LivingEntity living
                && !living.hasEffect(net.minecraft.world.effect.MobEffects.GLOWING)) {
                living.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.GLOWING,
                    net.minecraft.world.effect.MobEffectInstance.INFINITE_DURATION, 0, false, false));
            }
        }
    }

    /**
     * Advances the wave machine: once the current wave is dead (and it isn't the last), counts down
     * {@link #NEXT_WAVE_DELAY_TICKS}, then spawns the next non-empty wave. If every remaining wave spawns 0 mobs, the
     * room is cleared instead of soft-locking. Called once per tick while the room is active.
     *
     * @return UUIDs of newly spawned mobs, for run registration; empty when nothing spawned
     */
    public List<UUID> tickWaveProgression(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        if (!activated || cleared) {
            nextWaveDelayTicks = -1;
            return List.of();
        }
        RoomObjectiveConfig objective = host.objective();
        // SURVIVE runs on its own schedule: waves force-spawn at a fixed interval no matter what's still alive, and
        // the timer — not mob deaths — ends the room.
        if (surviveTicksRemaining > 0 && objective.type() == RoomObjectiveConfig.Type.SURVIVE) {
            nextWaveDelayTicks = -1;
            surviveTicksRemaining--;
            if (surviveTicksRemaining == 0) {
                discardAliveMobs(world);
                markCleared();
                return List.of();
            }
            if (surviveTicksRemaining % 200 == 0) {
                host.changed(); // saved now and then, so a restart goes on close to where it was
            }
            int elapsed = Math.max(1, objective.surviveSeconds()) * 20 - surviveTicksRemaining;
            return tickSurviveSchedule(world, tier, partyHealthMultiplier, elapsed);
        }
        // REACH_ZONE: the same looping schedule with no time limit; reaching the zone ends the room (tickReachZone).
        if (zoneLooping()) {
            nextWaveDelayTicks = -1;
            zoneTicksElapsed++;
            if (zoneTicksElapsed % 200 == 0) {
                host.changed(); // saved now and then (a restart resumes the schedule close to where it was)
            }
            return tickSurviveSchedule(world, tier, partyHealthMultiplier, zoneTicksElapsed);
        }
        tickLowWaveGlow(world);
        if (!aliveMobs.isEmpty() || onFinalWave()) {
            nextWaveDelayTicks = -1;
            return List.of();
        }
        if (nextWaveDelayTicks < 0) {
            nextWaveDelayTicks = NEXT_WAVE_DELAY_TICKS;
            waveCountdownJustStarted = true;
            host.changed();
            return List.of();
        }
        if (--nextWaveDelayTicks > 0) {
            return List.of();
        }
        nextWaveDelayTicks = -1;
        double healthMultiplier = tier.healthMultiplier() * partyHealthMultiplier;
        while (!onFinalWave()) {
            currentWaveIndex++;
            if (!spawnWave(world, healthMultiplier, waveNumbers.get(currentWaveIndex), false).isEmpty()) {
                host.changed();
                return List.copyOf(aliveMobs); // was empty before spawn → exactly the new mobs
            }
        }
        markCleared();
        discardProtectTarget(world);
        return List.of();
    }

    /**
     * SURVIVE / REACH_ZONE wave schedule, derived from the elapsed time so no extra state needs saving: every
     * {@code surviveWaveIntervalSeconds} the next wave (looping back to the first) spawns on top of whatever is still
     * alive, telegraphed {@link #NEXT_WAVE_DELAY_TICKS} in advance. Waves that spawn 0 are skipped.
     */
    private List<UUID> tickSurviveSchedule(ServerLevel world, TierConfig tier, double partyHealthMultiplier,
                                           int elapsedTicks) {
        if (waveNumbers.isEmpty()) {
            return List.of();
        }
        int intervalTicks = Math.max(1, host.objective().surviveWaveIntervalSeconds()) * 20;
        if (elapsedTicks <= 0) {
            return List.of();
        }
        if ((elapsedTicks + NEXT_WAVE_DELAY_TICKS) % intervalTicks == 0) {
            waveCountdownJustStarted = true;
        }
        if (elapsedTicks % intervalTicks != 0) {
            return List.of();
        }
        double healthMultiplier = tier.healthMultiplier() * partyHealthMultiplier;
        for (int attempts = 0; attempts < waveNumbers.size(); attempts++) {
            currentWaveIndex = (currentWaveIndex + 1) % waveNumbers.size();
            List<UUID> spawned = spawnWave(world, healthMultiplier, waveNumbers.get(currentWaveIndex), false);
            if (!spawned.isEmpty()) {
                host.changed();
                return spawned;
            }
        }
        return List.of();
    }

    /**
     * REACH_ZONE, once per tick while the room runs: counts the active players in the zone and clears the room once
     * enough of them are in at once ({@code Required players %} of the active party, rounded up, at least 1).
     * Remaining mobs are discarded then.
     */
    public void tickReachZone(ServerLevel world, List<ServerPlayer> activePlayers) {
        if (!zoneLooping()) {
            return;
        }
        AABB zone = host.zoneBox();
        if (zone == null) {
            return;
        }
        int inside = 0;
        for (ServerPlayer player : activePlayers) {
            if (player.level() == world && player.getBoundingBox().intersects(zone)) {
                inside++;
            }
        }
        zoneInside = inside;
        zoneRequired = Math.max(1, (int) Math.ceil(activePlayers.size() * host.objective().clampedEntryPercent() / 100.0));
        if (!activePlayers.isEmpty() && inside >= zoneRequired) {
            discardAliveMobs(world);
            markCleared();
        }
    }

    /**
     * Spawns the PROTECT objective's target mob. On a missing position or invalid mob id the room falls back to plain
     * kill-everything behavior (no target tracked), so a config mistake can never brick a run — it just logs.
     */
    private void spawnProtectTarget(ServerLevel world) {
        RoomObjectiveConfig objective = host.objective();
        BlockPos spawnPos = host.protectPos();
        if (spawnPos == null) {
            ArenasLdMod.LOGGER.warn(
                "RoomController at {}: PROTECT objective has no position set; falling back to kill-all", host.origin());
            return;
        }
        Optional<net.minecraft.world.entity.EntityType<?>> type =
            net.minecraft.world.entity.EntityType.byString(objective.protectMobId());
        if (type.isEmpty()) {
            ArenasLdMod.LOGGER.warn("RoomController at {}: invalid PROTECT mob id {}; falling back to kill-all",
                host.origin(), objective.protectMobId());
            return;
        }
        Entity created = type.get().create(world);
        if (!(created instanceof LivingEntity living)) {
            ArenasLdMod.LOGGER.warn("RoomController at {}: PROTECT mob {} is not a LivingEntity; falling back to kill-all",
                host.origin(), objective.protectMobId());
            return;
        }
        // Deliberately NOT on the arenas_dungeon mob team (wave mobs must be able to hurt it); the run lifecycle adds
        // it to the party's no-friendly-fire team so players can't.
        living.addTag(net.ledok.arenas_ld.util.RunEffects.NOT_A_FOE_TAG); // run modifiers leave it alone
        net.ledok.arenas_ld.util.EntityEquipmentHelper.markRunMob(living);
        if (objective.protectStationary() && living instanceof net.minecraft.world.entity.Mob mob) {
            mob.setNoAi(true);
        }
        // Configured attributes are absolute — the target isn't scaled by tier or party size.
        net.ledok.arenas_ld.util.EntityEquipmentHelper.applyScaledAttributes(
            living, objective.protectAttributes(), world.registryAccess(), 1.0, 1.0, 1.0);
        living.heal(living.getMaxHealth());
        living.moveTo(spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5, 0.0F, 0.0F);
        if (world.addFreshEntity(living)) {
            protectTargetUuid = living.getUUID();
            protectTargetDied = false;
            host.changed();
        }
    }

    /** Removes the protect target from the world without failing the objective (room cleared / reset). */
    private void discardProtectTarget(ServerLevel world) {
        if (protectTargetUuid == null) {
            return;
        }
        Entity target = world.getEntity(protectTargetUuid);
        if (target != null && target.isAlive()) {
            target.discard();
        }
        protectTargetUuid = null;
        host.changed();
    }

    /**
     * Whether {@code uuid} is a live mob of another dungeon instance's run. A room pasted from a live instance holds
     * that instance's mob UUIDs; resetting the copy must not despawn or unregister the original's mobs.
     */
    private boolean belongsToOtherRun(ServerLevel world, UUID uuid) {
        DungeonRun run = ArenasLdMod.DUNGEON_MANAGER.getRunForEntity(uuid);
        return run != null && !host.ownedBy(world, run);
    }

    /** Discards every tracked mob and unregisters it from the run. */
    private void discardAliveMobs(ServerLevel world) {
        for (UUID uuid : new ArrayList<>(aliveMobs)) {
            if (belongsToOtherRun(world, uuid)) {
                continue;
            }
            Entity entity = world.getEntity(uuid);
            if (entity != null && entity.isAlive()) {
                entity.discard();
            }
            ArenasLdMod.DUNGEON_MANAGER.unregisterMob(uuid);
        }
        aliveMobs.clear();
        bossMobs.clear();
        bossInCurrentWave = false;
        host.changed();
    }

    // ---- Telegraph positions ----

    /** Configured spawn positions of the given wave, for client-side telegraphing. */
    public List<BlockPos> waveSpawnPositions(ServerLevel world, int waveNumber) {
        List<BlockPos> positions = new ArrayList<>();
        for (RoomSpawn spawn : host.spawns(world)) {
            if (spawn.valid() && Math.max(1, spawn.wave()) == waveNumber) {
                positions.addAll(spawn.telegraph());
            }
        }
        return positions;
    }

    /** Spawn positions of the first wave that will actually fire on activation. */
    public List<BlockPos> firstWaveSpawnPositions(ServerLevel world) {
        List<Integer> waves = collectWaveNumbers(world);
        return waves.isEmpty() ? List.of() : waveSpawnPositions(world, waves.get(0));
    }

    /** Spawn positions of the next wave, or empty on the final wave (unless a survive loop wraps to the first). */
    public List<BlockPos> upcomingWaveSpawnPositions(ServerLevel world) {
        if (waveNumbers.isEmpty()) return List.of();
        if (onFinalWave()) {
            return surviveLooping() ? waveSpawnPositions(world, waveNumbers.get(0)) : List.of();
        }
        return waveSpawnPositions(world, waveNumbers.get(currentWaveIndex + 1));
    }

    // ---- Reset and refresh ----

    /** Despawns the mobs this room spawned (not another instance's) and the protect target, then goes idle. */
    public void reset(ServerLevel world) {
        for (UUID uuid : new ArrayList<>(aliveMobs)) {
            if (belongsToOtherRun(world, uuid)) {
                continue;
            }
            Entity entity = world.getEntity(uuid);
            if (entity != null && entity.isAlive()) {
                entity.discard();
            }
            ArenasLdMod.DUNGEON_MANAGER.unregisterMob(uuid);
        }
        discardProtectTarget(world);
        resetFields();
        host.changed();
    }

    /**
     * Drops alive-mob UUIDs whose entities are dead, removed, in another dimension, or unloaded, and clears the room
     * when that leaves none (on the final wave, not looping). When every boss of the current wave is gone, the
     * remaining adds are discarded on the spot. Doors are the lifecycle's job.
     *
     * @param entitiesSettledCheck asked (at most once per call) only when a lookup misses: while the run's chunks
     *                             don't have their entities loaded, a mob that isn't found is kept
     */
    public void refreshAliveMobs(ServerLevel world, java.util.function.BooleanSupplier entitiesSettledCheck) {
        Boolean settledAnswer = null;
        // PROTECT: notice the target dying before anything else this tick.
        LivingEntity protectTarget = null;
        if (protectTargetUuid != null && activated && !cleared) {
            Entity targetEntity = world.getEntity(protectTargetUuid);
            if (targetEntity instanceof LivingEntity livingTarget && livingTarget.isAlive() && !livingTarget.isRemoved()) {
                protectTarget = livingTarget;
            } else if (targetEntity == null && !(settledAnswer = entitiesSettledCheck.getAsBoolean())) {
                // Not loaded yet; decide once it could be.
            } else {
                protectTargetUuid = null;
                protectTargetDied = true;
                host.changed();
            }
        }

        Iterator<UUID> it = aliveMobs.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            UUID uuid = it.next();
            Entity entity = world.getEntity(uuid);
            if (entity == null) {
                if (settledAnswer == null) {
                    settledAnswer = entitiesSettledCheck.getAsBoolean();
                }
                if (!settledAnswer) {
                    continue; // not loaded yet, see above
                }
            }
            // A run slime that died but hasn't split yet still holds the room: its parts come when it's removed.
            if (entity == null || (!entity.isAlive() && !net.ledok.arenas_ld.util.RunSplits.pendingSplit(entity))
                    || entity.isRemoved() || entity.level() != world) {
                it.remove();
                bossMobs.remove(uuid);
                ArenasLdMod.DUNGEON_MANAGER.unregisterMob(uuid);
                changed = true;
            } else if (protectTarget != null
                    && entity instanceof net.minecraft.world.entity.Mob mob
                    && (mob.getTarget() == null || !mob.getTarget().isAlive())) {
                // Idle wave mobs beeline the protect target; player aggro (revenge) overrides until it drops.
                mob.setTarget(protectTarget);
            }
        }

        // All bosses of the current wave died → discard the wave's remaining adds on the spot.
        if (bossInCurrentWave && bossMobs.isEmpty()) {
            if (!aliveMobs.isEmpty()) {
                discardAliveMobs(world);
            }
            bossInCurrentWave = false;
            changed = true;
            // KILL_BOSS: the boss dying ends the room outright, waves left or not.
            if (host.objective().type() == RoomObjectiveConfig.Type.KILL_BOSS && activated && !cleared) {
                markCleared();
                return;
            }
        }

        // A running SURVIVE timer owns the clear — dead waves loop instead (tickWaveProgression).
        if (activated && !cleared && aliveMobs.isEmpty() && onFinalWave() && !surviveLooping()) {
            markCleared();
            discardProtectTarget(world);
            return;
        }
        if (changed) host.changed();
    }
}
