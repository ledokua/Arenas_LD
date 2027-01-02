package net.ledok.arenas_ld.raid.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable runtime state of an active raid. Mirrors {@link net.ledok.arenas_ld.dungeon.run.DungeonRun}.
 *
 * <p>Owned by the raid controller. Data + accessors + package-private mutators only —
 * lifecycle transitions live in {@code RaidRunLifecycle} (added in a later PR).
 */
public final class RaidRun {

    private RaidPhase phase;
    private RaidOutcome outcome;
    private final UUID lobbyId;
    private String ownerName;
    private final DifficultyTier tier;
    private final RaidTierConfig resolvedTierConfig;
    private final boolean hardcoreEnabled;
    private final BlockPos spawnerPos;
    private final ResourceKey<Level> spawnerDimension;
    private int timerTicks;
    private int closeTimerTicks;
    private int initialCloseTimerTicks;
    private int regenerationTickTimer;
    private final long startTick;
    /** The shared respawn interval in effect (from the controller and config); in memory only, set each tick. */
    private int respawnWaveTicks = 1200;
    @Nullable private BossRef bossRef;
    /** Where the boss last stood while loaded (saved; null = unknown, as in saves before 4.12.0). */
    @Nullable private BlockPos bossLastPos;
    /** Not saved: game time the boss was first not found (-1 = found), see {@link BossPresence}. */
    private long bossMissingSince = -1L;
    /** Not saved: game time its last-known chunk was first seen with entities loaded while missing. */
    private long bossMissingLoadedSince = -1L;
    /** Not saved: the boss chunk this run's tickets cover now (null = none taken yet). */
    @Nullable private net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk heldBossChunk;
    /** Participants, return points, downed/disconnected players, run modifiers and perk snapshots (shared with dungeons and arenas). */
    private final RunCore core;

    public RaidRun(
        UUID lobbyId,
        String ownerName,
        DifficultyTier tier,
        RaidTierConfig resolvedTierConfig,
        boolean hardcoreEnabled,
        BlockPos spawnerPos,
        ResourceKey<Level> spawnerDimension,
        long startTick
    ) {
        this.phase = RaidPhase.STARTING;
        this.outcome = RaidOutcome.IN_PROGRESS;
        this.lobbyId = lobbyId;
        this.ownerName = ownerName == null ? "" : ownerName;
        this.tier = tier;
        this.resolvedTierConfig = resolvedTierConfig;
        this.hardcoreEnabled = hardcoreEnabled;
        this.spawnerPos = spawnerPos;
        this.spawnerDimension = spawnerDimension;
        this.timerTicks = resolvedTierConfig.raidTimeSeconds() * 20;
        this.closeTimerTicks = 0;
        this.initialCloseTimerTicks = 0;
        this.regenerationTickTimer = 0;
        this.startTick = startTick;
        this.bossRef = null;
        this.core = new RunCore();
    }

    RaidRun(
        RaidPhase phase,
        RaidOutcome outcome,
        UUID lobbyId,
        DifficultyTier tier,
        RaidTierConfig resolvedTierConfig,
        boolean hardcoreEnabled,
        BlockPos spawnerPos,
        ResourceKey<Level> spawnerDimension,
        RaidRunTimers timers,
        long startTick,
        Optional<BossRef> bossRef,
        RunCore core
    ) {
        this.phase = phase;
        this.outcome = outcome;
        this.lobbyId = lobbyId;
        this.ownerName = "";
        this.tier = tier;
        this.resolvedTierConfig = resolvedTierConfig;
        this.hardcoreEnabled = hardcoreEnabled;
        this.spawnerPos = spawnerPos;
        this.spawnerDimension = spawnerDimension;
        this.timerTicks = timers.timerTicks();
        this.closeTimerTicks = timers.closeTimerTicks();
        this.initialCloseTimerTicks = timers.initialCloseTimerTicks();
        this.regenerationTickTimer = timers.regenerationTickTimer();
        this.startTick = startTick;
        this.bossRef = bossRef.orElse(null);
        this.core = core;
        core.applyLegacyHardcore(hardcoreEnabled);
    }

    public RaidPhase phase() { return phase; }
    public RaidOutcome outcome() { return outcome; }
    public UUID lobbyId() { return lobbyId; }
    public String ownerName() { return ownerName; }
    public DifficultyTier tier() { return tier; }
    public RaidTierConfig resolvedTierConfig() { return resolvedTierConfig; }
    /** The activity's reward table, snapshotted at run start like the tier config (not saved with the run). */
    private final net.ledok.arenas_ld.rewards.RewardTables.Snapshot rewardTable = new net.ledok.arenas_ld.rewards.RewardTables.Snapshot();
    public net.ledok.arenas_ld.rewards.RewardTables.Snapshot rewardTable() { return rewardTable; }
    public boolean hardcoreEnabled() { return hardcoreEnabled; }

    /** Whoever dies is out until the party wins: hardcore, or any raid with Prisms_LD's rescue (LeDok 2026-12-25). */
    public boolean oneLife() { return hardcoreEnabled || net.ledok.arenas_ld.util.RescueCompat.available(); }
    public BlockPos spawnerPos() { return spawnerPos; }
    public ResourceKey<Level> spawnerDimension() { return spawnerDimension; }
    /** The instance this run is in: its spawner, by dimension and position. */
    public net.ledok.arenas_ld.activity.InstanceKey instanceKey() { return new net.ledok.arenas_ld.activity.InstanceKey(spawnerDimension, spawnerPos); }
    public int timerTicks() { return timerTicks; }
    public int closeTimerTicks() { return closeTimerTicks; }
    public int initialCloseTimerTicks() { return initialCloseTimerTicks; }
    public int regenerationTickTimer() { return regenerationTickTimer; }
    public long startTick() { return startTick; }
    public int respawnWaveTicks() { return respawnWaveTicks; }
    public void setRespawnWaveTicks(int ticks) { this.respawnWaveTicks = Math.max(1, ticks); }
    /**
     * Audit L12: ticks since the start at the last downed-player pass (-1 = none yet), so a shared respawn mark the
     * fight's tick skipped still fires on the next pass. In memory only: after a restart the exact mark counts again.
     */
    private long respawnWaveCheckedAt = -1L;
    long respawnWaveCheckedAt() { return respawnWaveCheckedAt; }
    void setRespawnWaveCheckedAt(long elapsed) { this.respawnWaveCheckedAt = elapsed; }
    @Nullable public UUID bossUuid() { return bossRef == null ? null : bossRef.bossUuid(); }
    @Nullable public ResourceKey<Level> bossDimension() { return bossRef == null ? null : bossRef.bossDimension(); }
    @Nullable public BlockPos bossLastPos() { return bossLastPos; }
    long bossMissingSince() { return bossMissingSince; }
    long bossMissingLoadedSince() { return bossMissingLoadedSince; }
    @Nullable net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk heldBossChunk() { return heldBossChunk; }

    public Map<UUID, RunParticipant> participants() { return core.participants(); }
    /** How many players started the run (the party-size reward factor), see {@link RunCore#startPartySize}. */
    public int startPartySize() { return core.startPartySize(); }
    /** How many players are still in the run (the winners a payout pays), see {@link RunCore#finishPartySize}. */
    public int finishPartySize() { return core.finishPartySize(); }
    public Map<UUID, PlayerReturnPoint> returnPoints() { return core.returnPoints(); }
    public Map<UUID, DownedPlayer> downedPlayers() { return core.downedPlayers(); }
    public Map<UUID, Long> disconnectedAt() { return core.disconnectedAt(); }

    void setPhase(RaidPhase phase) { this.phase = phase; }
    void setOutcome(RaidOutcome outcome) { this.outcome = outcome; }
    void setTimerTicks(int ticks) { this.timerTicks = ticks; }
    void setCloseTimerTicks(int ticks) { this.closeTimerTicks = ticks; }
    void setInitialCloseTimerTicks(int ticks) { this.initialCloseTimerTicks = ticks; }
    void setRegenerationTickTimer(int ticks) { this.regenerationTickTimer = ticks; }
    void setBossRef(@Nullable UUID bossUuid, @Nullable ResourceKey<Level> bossDimension) {
        this.bossRef = (bossUuid == null || bossDimension == null) ? null : new BossRef(bossUuid, bossDimension);
    }

    void setBossLastPos(@Nullable BlockPos pos) { this.bossLastPos = pos == null ? null : pos.immutable(); }
    void setBossMissingSince(long tick) { this.bossMissingSince = tick; }
    void setBossMissingLoadedSince(long tick) { this.bossMissingLoadedSince = tick; }
    void setHeldBossChunk(@Nullable net.ledok.arenas_ld.util.RunChunkTickets.HeldChunk chunk) { this.heldBossChunk = chunk; }

    /**
     * A split boss's other parts (a slime raid boss, {@link net.ledok.arenas_ld.util.RunSplits}): the boss reference is
     * one part, these are the rest. The raid is won when the boss is dead and none of these is left.
     */
    private final java.util.LinkedHashSet<UUID> bossParts = new java.util.LinkedHashSet<>();

    public java.util.Set<UUID> bossParts() { return java.util.Collections.unmodifiableSet(bossParts); }
    void addBossPart(UUID uuid) { bossParts.add(uuid); }
    void removeBossPart(UUID uuid) { bossParts.remove(uuid); }

    /**
     * The boss has split at least once. Its parts can then die unseen (see
     * {@code RaidRunLifecycle.waitForMissingBoss}), which a boss that never split can't.
     */
    private boolean bossSplit;

    public boolean bossSplit() { return bossSplit; }
    void markBossSplit() { bossSplit = true; }

    /** The boss reference that died splitting, until a part takes over (not saved: lost only to a restart). */
    @Nullable private UUID splitRef;

    @Nullable UUID splitRef() { return splitRef; }
    void setSplitRef(@Nullable UUID uuid) { splitRef = uuid; }

    /**
     * The boss reference is a split part that took over while not loaded, so {@link #bossLastPos()} is still
     * the dead part's spot, not this one's, until the part is seen. Saved: it survives a restart.
     */
    private boolean bossPosUnseen;
    /**
     * The START button (4.60.0): {@link #START_NONE}, {@link #START_WAITING} (the party is in, the boss waits for a
     * press) or {@link #START_COUNTDOWN} ({@link #startCountdown} ticks until the boss spawns). Saved.
     */
    private int startButton = START_NONE;
    private int startCountdown;
    public static final int START_NONE = 0;
    public static final int START_WAITING = 1;
    public static final int START_COUNTDOWN = 2;

    public int startButton() { return startButton; }
    public void setStartButton(int state) { this.startButton = state; }
    public int startCountdown() { return startCountdown; }
    public void setStartCountdown(int ticks) { this.startCountdown = ticks; }

    /** Audit M11: ticks the party has waited without pressing START ({@code raid_start_wait_seconds}). Saved. */
    private int startWaitTicks;
    public int startWaitTicks() { return startWaitTicks; }
    public void setStartWaitTicks(int ticks) { this.startWaitTicks = ticks; }

    /**
     * 4.61.0 (audit M7): game time the raid was won (-1 = not won, or won before 4.61.0) and the boss of a START raid
     * spawned (-1 = no START, or before 4.61.0). The leaderboard time runs from the boss's arrival to the win, not
     * from the party's entry to the end of the close timer. Saved.
     */
    private long winTick = -1L;
    private long bossSpawnTick = -1L;

    public long winTick() { return winTick; }
    void setWinTick(long tick) { this.winTick = tick; }
    public long bossSpawnTick() { return bossSpawnTick; }
    void setBossSpawnTick(long tick) { this.bossSpawnTick = tick; }

    /** The fight's length for the leaderboard: boss arrival (the START press, else the run start) to the win. */
    public long fightTicks(long gameTime) {
        long from = bossSpawnTick >= 0 ? bossSpawnTick : startTick;
        long to = winTick >= 0 ? winTick : gameTime;
        return Math.max(0L, to - from);
    }

    boolean bossPosUnseen() { return bossPosUnseen; }
    void setBossPosUnseen(boolean unseen) { bossPosUnseen = unseen; }

    /** Mutable on purpose: the lifecycle snapshots at run start and refreshes at payout. */
    public Map<UUID, net.ledok.arenas_ld.util.EndRewardPerks> perkSnapshots() { return core.perkSnapshots(); }
    /** The run's live combat stats; its totals go into the run's save. */
    private net.ledok.arenas_ld.stats.RunStats runStats;

    /** Its totals from the save, until the stats exist (after a restart). */
    private String savedRunStats = "";

    public net.ledok.arenas_ld.stats.RunStats runStats(java.util.function.Supplier<net.ledok.arenas_ld.stats.RunDetailsSource> source) {
        if (runStats == null) {
            runStats = new net.ledok.arenas_ld.stats.RunStats(net.ledok.arenas_ld.util.DownedSpectators.RunView.of(this), source);
            runStats.load(savedRunStats);
            savedRunStats = "";
        }
        return runStats;
    }

    private String runStatsForSave() {
        return runStats != null ? runStats.saveTotals() : savedRunStats;
    }

    public @org.jetbrains.annotations.Nullable net.ledok.arenas_ld.stats.RunStats runStatsOrNull() {
        return runStats;
    }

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
    void clearDisconnected(UUID uuid) { core.clearDisconnected(uuid); }
    void markHardcoreAway(UUID uuid) { core.markHardcoreAway(uuid); }
    boolean isHardcoreAway(UUID uuid) { return core.isHardcoreAway(uuid); }

    public Set<UUID> activeParticipantUuids() { return core.activeParticipantUuids(); }

    public Set<UUID> lootEligibleUuids() { return core.lootEligibleUuids(); }

    public boolean isFinished() {
        return phase == RaidPhase.DONE;
    }

    private RaidRunTimers timersSnapshot() {
        return new RaidRunTimers(timerTicks, closeTimerTicks, initialCloseTimerTicks,
            regenerationTickTimer);
    }

    private Optional<BossRef> bossRefSnapshot() {
        return Optional.ofNullable(bossRef);
    }

    public record BossRef(UUID bossUuid, ResourceKey<Level> bossDimension) {
        public static final Codec<BossRef> CODEC = RecordCodecBuilder.create(i -> i.group(
            UUIDUtil.CODEC.fieldOf("uuid").forGetter(BossRef::bossUuid),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("dim").forGetter(BossRef::bossDimension)
        ).apply(i, BossRef::new));
    }

    public record RaidRunTimers(
        int timerTicks,
        int closeTimerTicks,
        int initialCloseTimerTicks,
        int regenerationTickTimer
    ) {
        public static final RaidRunTimers ZERO = new RaidRunTimers(0, 0, 0, 0);

        public static final Codec<RaidRunTimers> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.fieldOf("timerTicks").forGetter(RaidRunTimers::timerTicks),
            Codec.INT.fieldOf("closeTimerTicks").forGetter(RaidRunTimers::closeTimerTicks),
            Codec.INT.optionalFieldOf("initialCloseTimerTicks", 0).forGetter(RaidRunTimers::initialCloseTimerTicks),
            Codec.INT.optionalFieldOf("regenerationTickTimer", 0).forGetter(RaidRunTimers::regenerationTickTimer)
        ).apply(i, RaidRunTimers::new));
    }

    /** The original fields — a flattened map codec, so the saved layout is unchanged (the shared per-player ones come
     *  from {@link RunCore#MAP_CODEC} under their old keys); DFU caps group() at 16. */
    private static final com.mojang.serialization.MapCodec<RaidRun> BASE_CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            RaidPhase.CODEC.fieldOf("phase").forGetter(RaidRun::phase),
            RaidOutcome.CODEC.fieldOf("outcome").forGetter(RaidRun::outcome),
            UUIDUtil.CODEC.fieldOf("lobbyId").forGetter(RaidRun::lobbyId),
            DifficultyTier.CODEC.fieldOf("tier").forGetter(RaidRun::tier),
            RaidTierConfig.CODEC.fieldOf("tierConfig").forGetter(RaidRun::resolvedTierConfig),
            Codec.BOOL.fieldOf("hardcore").forGetter(RaidRun::hardcoreEnabled),
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(RaidRun::spawnerPos),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("spawnerDim").forGetter(RaidRun::spawnerDimension),
            RaidRunTimers.CODEC.optionalFieldOf("timers", RaidRunTimers.ZERO).forGetter(RaidRun::timersSnapshot),
            Codec.LONG.fieldOf("startTick").forGetter(RaidRun::startTick),
            BossRef.CODEC.optionalFieldOf("bossRef").forGetter(RaidRun::bossRefSnapshot),
            RunCore.MAP_CODEC.forGetter(run -> run.core)
        ).apply(instance, RaidRun::new)
    );

    public static final Codec<RaidRun> CODEC = RecordCodecBuilder.create(instance ->
        instance.group(
            BASE_CODEC.forGetter(run -> run),
            BlockPos.CODEC.optionalFieldOf("bossLastPos").forGetter(run -> Optional.ofNullable(run.bossLastPos)),
            net.ledok.arenas_ld.stats.RunStatsSave.CODEC.optionalFieldOf("runStats", "").forGetter(RaidRun::runStatsForSave),
            UUIDUtil.STRING_CODEC.listOf().optionalFieldOf("bossParts", java.util.List.of())
                .forGetter(run -> java.util.List.copyOf(run.bossParts)),
            Codec.BOOL.optionalFieldOf("bossSplit", false).forGetter(RaidRun::bossSplit),
            Codec.BOOL.optionalFieldOf("bossPosUnseen", false).forGetter(RaidRun::bossPosUnseen),
            Codec.INT.optionalFieldOf("startButton", 0).forGetter(RaidRun::startButton),
            Codec.INT.optionalFieldOf("startCountdown", 0).forGetter(RaidRun::startCountdown),
            Codec.LONG.optionalFieldOf("winTick", -1L).forGetter(RaidRun::winTick),
            Codec.STRING.optionalFieldOf("ownerName", "").forGetter(RaidRun::ownerName),
            Codec.LONG.optionalFieldOf("bossSpawnTick", -1L).forGetter(RaidRun::bossSpawnTick),
            Codec.INT.optionalFieldOf("startWaitTicks", 0).forGetter(RaidRun::startWaitTicks)
        ).apply(instance, (run, bossLastPos, runStats, bossParts, bossSplit, bossPosUnseen, startButton, startCountdown,
                           winTick, ownerName, bossSpawnTick, startWaitTicks) -> {
            run.ownerName = ownerName;
            run.startButton = startButton;
            run.startWaitTicks = startWaitTicks;
            run.winTick = winTick;
            run.bossSpawnTick = bossSpawnTick;
            run.startCountdown = startCountdown;
            run.savedRunStats = runStats;
            run.bossPosUnseen = bossPosUnseen;
            // Saved before 4.46.0: a run with parts has split.
            run.bossSplit = bossSplit || !bossParts.isEmpty();
            run.bossParts.addAll(bossParts);
            run.bossLastPos = bossLastPos.orElse(null);
            return run;
        })
    );
}
