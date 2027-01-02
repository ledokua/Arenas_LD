package net.ledok.arenas_ld.arena.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.run.DownedPlayer;
import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunCore;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable runtime state of an active arena run. Mirrors {@link net.ledok.arenas_ld.raid.run.RaidRun}
 * but models wave-survival rather than a single boss: it tracks the current wave, its archetype /
 * objective, the per-phase timers, and the set of mobs alive in the wave.
 *
 * <p>Owned by the arena controller. Data + accessors + package-private mutators only — lifecycle
 * transitions live in {@code ArenaRunLifecycle}.
 */
public final class ArenaRun {

    private ArenaPhase phase;
    private ArenaOutcome outcome;
    private final UUID lobbyId;
    private final String ownerName;
    private final boolean hardcoreEnabled;
    private final BlockPos spawnerPos;
    private final ResourceKey<Level> spawnerDimension;
    /** Configured ceiling; {@code -1} means endless until wipe / wave-timer expiry. */
    private final int maxWave;
    private final long startTick;

    // Wave-loop state.
    private int currentWave;
    private WaveArchetype currentArchetype;
    private ObjectiveType currentObjective;
    private int objectiveProgress;
    @Nullable private UUID markedMob;
    private int waveTicksRemaining;
    private int prepareTicksRemaining;
    private int betweenWaveTicksRemaining;
    private int lastClearedWave;
    private final Set<UUID> readyForNextWave = new LinkedHashSet<>();
    private boolean survivalMode;
    private boolean practice;
    /** How each absent player comes back; an entry lives as long as their disconnect mark. */
    private final Map<UUID, Away> away = new java.util.HashMap<>();

    /**
     * How a player who is away comes back (LeDok's direction chat, 2027-01-02): leaving never costs the place, and never
     * heals or revives. In the middle of a wave others are fighting, they wait for the next one, unless {@link #atOnce}.
     */
    enum Away {
        /** Stood when they left: with the health they left with. */
        STANDING(false, false),
        /** Was down, and a wave was cleared since, which would have revived them: with full health. */
        REVIVED(true, false),
        /** Stood, and the whole party was away since, so the run held still. */
        HELD(false, true),
        /** The server went from under them (stop, crash): nobody's doing. */
        RESTART(true, true),
        /** Was down: still down until a wave is cleared. */
        DOWN(true, false);

        static final Codec<Away> CODEC = Codec.STRING.xmap(Away::read, Enum::name);

        final boolean fullHealth;
        final boolean atOnce;

        Away(boolean fullHealth, boolean atOnce) {
            this.fullHealth = fullHealth;
            this.atOnce = atOnce;
        }

        private static Away read(String name) {
            for (Away value : values()) {
                if (value.name().equals(name)) return value;
            }
            return RESTART;
        }
    }

    // CLOSING grace.
    private int closeTimerTicks;
    private int initialCloseTimerTicks;

    private final Set<UUID> aliveMobs;
    /** Participants, return points, downed/disconnected players, run modifiers and perk snapshots (shared with dungeons and raids). */
    private final RunCore core;
    /** Mob HP multiplier from the starting party size — frozen at run start. */
    private double partyHealthMultiplier = 1.0;


    public ArenaRun(
        UUID lobbyId,
        String ownerName,
        boolean hardcoreEnabled,
        BlockPos spawnerPos,
        ResourceKey<Level> spawnerDimension,
        int maxWave,
        long startTick
    ) {
        this.phase = ArenaPhase.STARTING;
        this.outcome = ArenaOutcome.IN_PROGRESS;
        this.lobbyId = lobbyId;
        this.ownerName = ownerName == null ? "" : ownerName;
        this.hardcoreEnabled = hardcoreEnabled;
        this.spawnerPos = spawnerPos;
        this.spawnerDimension = spawnerDimension;
        this.maxWave = maxWave;
        this.startTick = startTick;
        this.currentWave = 0;
        this.currentArchetype = WaveArchetype.HORDE;
        this.currentObjective = ObjectiveType.NONE;
        this.objectiveProgress = 0;
        this.markedMob = null;
        this.waveTicksRemaining = 0;
        this.prepareTicksRemaining = 0;
        this.betweenWaveTicksRemaining = 0;
        this.closeTimerTicks = 0;
        this.initialCloseTimerTicks = 0;
        this.aliveMobs = new LinkedHashSet<>();
        this.core = new RunCore();
    }

    ArenaRun(
        ArenaPhase phase,
        ArenaOutcome outcome,
        UUID lobbyId,
        boolean hardcoreEnabled,
        BlockPos spawnerPos,
        ResourceKey<Level> spawnerDimension,
        int maxWave,
        long startTick,
        WaveState waveState,
        ArenaRunTimers timers,
        Set<UUID> aliveMobs,
        RunCore core,
        double partyHealthMultiplier
    ) {
        this.phase = phase;
        this.outcome = outcome;
        this.lobbyId = lobbyId;
        this.ownerName = "";
        this.hardcoreEnabled = hardcoreEnabled;
        this.spawnerPos = spawnerPos;
        this.spawnerDimension = spawnerDimension;
        this.maxWave = maxWave;
        this.startTick = startTick;
        this.currentWave = waveState.currentWave();
        this.currentArchetype = waveState.archetype();
        this.currentObjective = waveState.objective();
        this.objectiveProgress = waveState.objectiveProgress();
        this.markedMob = waveState.markedMob().orElse(null);
        this.waveTicksRemaining = waveState.waveTicksRemaining();
        this.prepareTicksRemaining = waveState.prepareTicksRemaining();
        this.betweenWaveTicksRemaining = waveState.betweenWaveTicksRemaining();
        this.lastClearedWave = waveState.lastClearedWave() < 0
            ? Math.max(0, currentWave - (betweenWaveTicksRemaining > 0 || aliveMobs.isEmpty() ? 0 : 1))
            : waveState.lastClearedWave();
        this.closeTimerTicks = timers.closeTimerTicks();
        this.initialCloseTimerTicks = timers.initialCloseTimerTicks();
        this.aliveMobs = new LinkedHashSet<>(aliveMobs);
        this.core = core;
        core.applyLegacyHardcore(hardcoreEnabled);
        this.partyHealthMultiplier = Math.max(1.0, partyHealthMultiplier);
    }

    public ArenaPhase phase() { return phase; }
    public ArenaOutcome outcome() { return outcome; }
    public UUID lobbyId() { return lobbyId; }
    public String ownerName() { return ownerName; }
    public boolean hardcoreEnabled() { return hardcoreEnabled; }
    public BlockPos spawnerPos() { return spawnerPos; }
    public ResourceKey<Level> spawnerDimension() { return spawnerDimension; }
    /** The instance this run is in: its spawner, by dimension and position. */
    public net.ledok.arenas_ld.activity.InstanceKey instanceKey() { return new net.ledok.arenas_ld.activity.InstanceKey(spawnerDimension, spawnerPos); }
    public int maxWave() { return maxWave; }
    public long startTick() { return startTick; }
    public int currentWave() { return currentWave; }
    public WaveArchetype currentArchetype() { return currentArchetype; }
    public ObjectiveType currentObjective() { return currentObjective; }
    public int objectiveProgress() { return objectiveProgress; }
    @Nullable public UUID markedMob() { return markedMob; }
    public int waveTicksRemaining() { return waveTicksRemaining; }
    public int prepareTicksRemaining() { return prepareTicksRemaining; }
    public int betweenWaveTicksRemaining() { return betweenWaveTicksRemaining; }
    public boolean betweenWaves() { return currentWave > 0 && lastClearedWave == currentWave; }
    /**
     * The waves the end payout counts (audit L15): a wave the party failed (wiped on it, or its timer ran out) isn't
     * one of them, so a wipe on wave N pays N − 1 waves. A staff end or a missing spawner isn't the party's failure:
     * those keep counting the wave reached, as does a wipe between waves (the last wave was cleared).
     */
    public int paidWaves() {
        boolean failedWave = (outcome == ArenaOutcome.WIPED || outcome == ArenaOutcome.TIMEOUT) && !betweenWaves();
        return failedWave ? Math.max(0, currentWave - 1) : currentWave;
    }
    /** The waves cleared so far, while the run goes on: what a hardcore death pays. */
    int clearedWaves() { return Math.max(0, Math.min(lastClearedWave, currentWave)); }
    boolean markWaveCleared() {
        if (currentWave <= lastClearedWave) return false;
        lastClearedWave = currentWave;
        readyForNextWave.clear();
        return true;
    }
    boolean readyForNextWave(UUID player) { return readyForNextWave.add(player); }
    boolean isReadyForNextWave(UUID player) { return readyForNextWave.contains(player); }
    public boolean survivalMode() { return survivalMode; }
    public void setSurvivalMode(boolean survivalMode) { this.survivalMode = survivalMode; }
    public boolean practice() { return practice; }
    public void preparePracticeWave(int wave) {
        practice = true;
        currentWave = wave - 1;
        lastClearedWave = currentWave;
    }

    public int closeTimerTicks() { return closeTimerTicks; }
    public int initialCloseTimerTicks() { return initialCloseTimerTicks; }
    public double partyHealthMultiplier() { return partyHealthMultiplier; }
    void setPartyHealthMultiplier(double multiplier) { this.partyHealthMultiplier = Math.max(1.0, multiplier); }

    public Set<UUID> aliveMobs() { return Collections.unmodifiableSet(aliveMobs); }
    public Map<UUID, RunParticipant> participants() { return core.participants(); }
    /** How many players started the run (the party-size reward factor), see {@link RunCore#startPartySize}. */
    public int startPartySize() { return core.startPartySize(); }
    /** How many players are still in the run (the winners a payout pays), see {@link RunCore#finishPartySize}. */
    public int finishPartySize() { return core.finishPartySize(); }
    public Map<UUID, PlayerReturnPoint> returnPoints() { return core.returnPoints(); }
    public Map<UUID, DownedPlayer> downedPlayers() { return core.downedPlayers(); }
    public Map<UUID, Long> disconnectedAt() { return core.disconnectedAt(); }

    void setPhase(ArenaPhase phase) { this.phase = phase; }
    void setOutcome(ArenaOutcome outcome) { this.outcome = outcome; }
    void setCurrentWave(int wave) { this.currentWave = wave; }
    void setCurrentArchetype(WaveArchetype archetype) { this.currentArchetype = archetype; }
    void setCurrentObjective(ObjectiveType objective) { this.currentObjective = objective; }
    void setObjectiveProgress(int progress) { this.objectiveProgress = progress; }
    void setMarkedMob(@Nullable UUID mob) { this.markedMob = mob; }
    void setWaveTicksRemaining(int ticks) { this.waveTicksRemaining = ticks; }
    void setPrepareTicksRemaining(int ticks) { this.prepareTicksRemaining = ticks; }
    void setBetweenWaveTicksRemaining(int ticks) { this.betweenWaveTicksRemaining = ticks; }
    void setCloseTimerTicks(int ticks) { this.closeTimerTicks = ticks; }
    void setInitialCloseTimerTicks(int ticks) { this.initialCloseTimerTicks = ticks; }

    void addAliveMob(UUID uuid) { aliveMobs.add(uuid); }
    void removeAliveMob(UUID uuid) { aliveMobs.remove(uuid); }
    void clearAliveMobs() { aliveMobs.clear(); }

    /** Mutable on purpose: the lifecycle snapshots at run start and refreshes at payout. */
    public Map<UUID, net.ledok.arenas_ld.util.EndRewardPerks> perkSnapshots() { return core.perkSnapshots(); }
    public java.util.List<String> runModifiers() { return core.runModifiers(); }
    public void setRunModifiers(java.util.Collection<String> ids) { core.setRunModifiers(ids); }
    void addParticipant(RunParticipant p) { core.putParticipant(p); }
    void updateParticipant(RunParticipant p) { core.putParticipant(p); }
    void removeParticipant(UUID uuid) { core.removeParticipant(uuid); }

    void setReturnPoint(UUID uuid, PlayerReturnPoint rp) { core.setReturnPoint(uuid, rp); }
    void removeReturnPoint(UUID uuid) { core.removeReturnPoint(uuid); }

    void setDowned(DownedPlayer dp) { core.setDowned(dp); }
    void clearDowned(UUID uuid) { core.clearDowned(uuid); }
    void markDisconnected(UUID uuid, long tick) { core.markDisconnected(uuid, tick); }
    void clearDisconnected(UUID uuid) { core.clearDisconnected(uuid); away.remove(uuid); }

    /** Call before {@link #markDisconnected}. Gone again before their return was handled: as they first left. */
    void markAway(UUID uuid, Away how) {
        if (!core.disconnectedAt().containsKey(uuid)) away.put(uuid, how);
    }
    /** How they come back; null when they aren't away. A save from before 4.63.8 doesn't say: as after a restart. */
    @Nullable Away away(UUID uuid) {
        return core.disconnectedAt().containsKey(uuid) ? away.getOrDefault(uuid, Away.RESTART) : null;
    }
    /** The whole party is away and the run holds still: whoever stood is back in at once, also as the second one. */
    boolean holdAway() {
        boolean changed = false;
        for (UUID uuid : core.disconnectedAt().keySet()) {
            Away held = switch (away(uuid)) {
                case STANDING -> Away.HELD;
                case REVIVED -> Away.RESTART;
                case null, default -> null;
            };
            if (held != null) {
                away.put(uuid, held);
                changed = true;
            }
        }
        return changed;
    }
    /** A wave was cleared while they were away: it revives who was down. */
    void waveClearedWhileAway(UUID uuid) {
        if (away(uuid) == Away.DOWN) away.put(uuid, Away.REVIVED);
    }
    /** Nobody stands now, but someone who stood when they left can still come back in time. */
    boolean someoneComesBackStanding() {
        for (UUID uuid : core.disconnectedAt().keySet()) {
            RunParticipant participant = participants().get(uuid);
            if (participant != null && participant.isEligibleForLoot() && away(uuid) != Away.DOWN) return true;
        }
        return false;
    }
    void markHardcoreAway(UUID uuid) { core.markHardcoreAway(uuid); }
    boolean isHardcoreAway(UUID uuid) { return core.isHardcoreAway(uuid); }

    public Set<UUID> activeParticipantUuids() { return core.activeParticipantUuids(); }

    public Set<UUID> lootEligibleUuids() { return core.lootEligibleUuids(); }

    public boolean isFinished() {
        return phase == ArenaPhase.DONE;
    }

    private WaveState waveStateSnapshot() {
        return new WaveState(currentWave, currentArchetype, currentObjective, objectiveProgress,
            Optional.ofNullable(markedMob), waveTicksRemaining, prepareTicksRemaining, betweenWaveTicksRemaining, lastClearedWave);
    }

    private ArenaRunTimers timersSnapshot() {
        return new ArenaRunTimers(closeTimerTicks, initialCloseTimerTicks);
    }

    public record WaveState(
        int currentWave,
        WaveArchetype archetype,
        ObjectiveType objective,
        int objectiveProgress,
        Optional<UUID> markedMob,
        int waveTicksRemaining,
        int prepareTicksRemaining,
        int betweenWaveTicksRemaining,
        int lastClearedWave
    ) {
        public static final WaveState ZERO =
            new WaveState(0, WaveArchetype.HORDE, ObjectiveType.NONE, 0, Optional.empty(), 0, 0, 0, -1);

        public static final Codec<WaveState> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.fieldOf("currentWave").forGetter(WaveState::currentWave),
            WaveArchetype.CODEC.optionalFieldOf("archetype", WaveArchetype.HORDE).forGetter(WaveState::archetype),
            ObjectiveType.CODEC.optionalFieldOf("objective", ObjectiveType.NONE).forGetter(WaveState::objective),
            Codec.INT.optionalFieldOf("objectiveProgress", 0).forGetter(WaveState::objectiveProgress),
            UUIDUtil.CODEC.optionalFieldOf("markedMob").forGetter(WaveState::markedMob),
            Codec.INT.optionalFieldOf("waveTicksRemaining", 0).forGetter(WaveState::waveTicksRemaining),
            Codec.INT.optionalFieldOf("prepareTicksRemaining", 0).forGetter(WaveState::prepareTicksRemaining),
            Codec.INT.optionalFieldOf("betweenWaveTicksRemaining", 0).forGetter(WaveState::betweenWaveTicksRemaining),
            Codec.INT.optionalFieldOf("lastClearedWave", -1).forGetter(WaveState::lastClearedWave)
        ).apply(i, WaveState::new));
    }

    public record ArenaRunTimers(
        int closeTimerTicks,
        int initialCloseTimerTicks
    ) {
        public static final ArenaRunTimers ZERO = new ArenaRunTimers(0, 0);

        public static final Codec<ArenaRunTimers> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.optionalFieldOf("closeTimerTicks", 0).forGetter(ArenaRunTimers::closeTimerTicks),
            Codec.INT.optionalFieldOf("initialCloseTimerTicks", 0).forGetter(ArenaRunTimers::initialCloseTimerTicks)
        ).apply(i, ArenaRunTimers::new));
    }

    /** The original fields — a flattened map codec, so the saved layout is unchanged (the shared per-player ones come
     *  from {@link RunCore#MAP_CODEC} under their old keys); DFU caps group() at 16. */
    private static final com.mojang.serialization.MapCodec<ArenaRun> BASE_CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            ArenaPhase.CODEC.fieldOf("phase").forGetter(ArenaRun::phase),
            ArenaOutcome.CODEC.fieldOf("outcome").forGetter(ArenaRun::outcome),
            UUIDUtil.CODEC.fieldOf("lobbyId").forGetter(ArenaRun::lobbyId),
            Codec.BOOL.fieldOf("hardcore").forGetter(ArenaRun::hardcoreEnabled),
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(ArenaRun::spawnerPos),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("spawnerDim").forGetter(ArenaRun::spawnerDimension),
            Codec.INT.optionalFieldOf("maxWave", -1).forGetter(ArenaRun::maxWave),
            Codec.LONG.fieldOf("startTick").forGetter(ArenaRun::startTick),
            WaveState.CODEC.optionalFieldOf("waveState", WaveState.ZERO).forGetter(ArenaRun::waveStateSnapshot),
            ArenaRunTimers.CODEC.optionalFieldOf("timers", ArenaRunTimers.ZERO).forGetter(ArenaRun::timersSnapshot),
            UUIDUtil.CODEC.listOf().xmap(
                (java.util.List<UUID> list) -> (Set<UUID>) new LinkedHashSet<>(list),
                (Set<UUID> set) -> new java.util.ArrayList<>(set))
                .optionalFieldOf("aliveMobs", new LinkedHashSet<>()).forGetter(ArenaRun::aliveMobs),
            RunCore.MAP_CODEC.forGetter(run -> run.core),
            Codec.DOUBLE.optionalFieldOf("partyHealthMultiplier", 1.0).forGetter(ArenaRun::partyHealthMultiplier)
        ).apply(instance, ArenaRun::new)
    );

    public static final Codec<ArenaRun> CODEC = RecordCodecBuilder.create(instance ->
        instance.group(
            BASE_CODEC.forGetter(run -> run),
            Codec.BOOL.optionalFieldOf("survivalMode", false).forGetter(ArenaRun::survivalMode),
            Codec.BOOL.optionalFieldOf("practice", false).forGetter(ArenaRun::practice),
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, Away.CODEC).optionalFieldOf("away", Map.of()).forGetter(run -> run.away)
        ).apply(instance, (run, survivalMode, practice, away) -> {
            run.survivalMode = survivalMode;
            run.practice = practice;
            run.away.putAll(away);
            return run;
        })
    );
}
