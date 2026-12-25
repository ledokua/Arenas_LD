package net.ledok.arenas_ld.dungeon.run;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable runtime state of an active (or just-ended) dungeon run.
 *
 * <p>Owned by the dungeon controller (Phase E). This class is the centerpiece of the v4.0
 * architecture: it holds every piece of state that used to be spread across the legacy
 * {@code DungeonBossSpawnerBlockEntity} (trackedPlayers, downedPlayers, isBattleActive,
 * isDungeonActive, internalDungeonCloseTimer, dungeonTimeTicksRemaining, etc).
 *
 * <p>This class is intentionally <b>data + accessors + mutators only</b>. Lifecycle methods
 * (tick, handleWin, handleLoss, transitions) live in Phase E sibling code and call the
 * package-private mutators here. This prevents controllers in other packages from mutating
 * run state directly.
 *
 * <p>Persisted via {@link #CODEC} so runs survive server restarts.
 *
 * <p>Not thread-safe. Block entities tick on the server thread only.
 */
public final class DungeonRun {

    // ---- Fields ----

    private DungeonPhase phase;
    private DungeonOutcome outcome;
    private final DifficultyTier tier;
    /** Who started the run (the lobby owner). Saved since 4.61.x (audit L8); older saves read "". */
    private String ownerName;
    private final TierConfig resolvedTierConfig;
    private final boolean hardcoreEnabled;
    private final BlockPos dbsPos;
    private final ResourceKey<Level> dbsDimension;
    private int currentRoomIndex;
    private int dungeonTimerTicks;
    private int closeTimerTicks;
    private int initialCloseTimerTicks;
    private final long startTick;
    /** Participants, return points, downed/disconnected players, run modifiers and perk snapshots (shared with raids and arenas). */
    private final RunCore core;
    /** Mob HP multiplier from the starting party size — frozen at run start, like the tier config. */
    private double partyHealthMultiplier = 1.0;
    // Branching-mode progression (legacy linear runs leave these untouched):
    /** Room the party is locked into (PENDING/ACTIVE), or null while EXPLORING. */
    @Nullable private BlockPos currentRoomPos = null;
    private final Set<BlockPos> clearedRooms = new java.util.LinkedHashSet<>();
    /** Grace countdown before the current room activates; -1 = not pending. */
    private int pendingGraceTicks = -1;
    /**
     * The START button (4.59.0): {@link #START_NONE}, {@link #START_WAITING} (the start room's way in stays closed and
     * the party sees the button) or {@link #START_COUNTDOWN} (pressed: the start room's grace runs, its way in opens at
     * the first wave). Saved, so a restart doesn't leave the party behind a closed door.
     */
    private int startButton = START_NONE;
    public static final int START_NONE = 0;
    public static final int START_WAITING = 1;
    public static final int START_COUNTDOWN = 2;
    /** Entrance-door block → room lookup for crossing detection; rebuilt lazily, never persisted. */
    @Nullable private transient Map<BlockPos, BlockPos> entranceDetectionCache = null;
    /** While EXPLORING: each player's most recently touched entrance door's room. A room locks in
     *  once enough players registered on it. Never persisted — players re-touch after a reload. */
    private final transient Map<UUID, BlockPos> roomEntryRegistrations = new HashMap<>();
    /** Explore-HUD "Waiting players x/y" cache; quotas are only re-evaluated when a registration
     *  changes or the heartbeat fires, not every tick. */
    private transient int entryWaitingCount = 0;
    private transient int entryWaitingRequired = 1;
    private transient int entryEvalHeartbeatTicks = 0;
    /**
     * 4.61.0 (audit M4): the current room's doors, remembered when the run first ticks it and saved, so a room that
     * loses its controller (or its file room) can still be opened instead of caging the party.
     */
    private List<BlockPos> currentRoomDoors = List.of();
    /** 4.61.0 (audit M4): file runs: the file dungeon instance the room positions belong to. Not saved. */
    @Nullable private transient Object roomKeysOwner = null;
    /** 4.61.0 (audit M4): file runs: that instance's room keys by position, so the save can name rooms by key. */
    private transient Map<BlockPos, String> roomKeys = Map.of();
    /** 4.61.0 (audit M4): room keys read from the save, until the run first sees its file dungeon (null = none). */
    @Nullable private transient RoomKeys savedRoomKeys = null;
    /** 4.61.0 (audit M3): restored from a save: the lifecycle re-applies the door states once. Not saved. */
    private transient boolean doorsToRestore = false;
    /** 4.61.0 (audit M5): ticks the end of the close timer has waited for the run's entities to load. Not saved. */
    private transient int finalizeWaitTicks = 0;
    /**
     * Audit L6: whether the run walks the door graph (branching) or the linear room list, fixed at run start so a Start
     * or Final marker set or cleared mid-run can't switch it. Saved; null for a run saved before this (it is read from
     * the boss spawner on the run's first tick, then kept).
     */
    @Nullable private Boolean branching = null;
    /** Audit L1: the instance was swept for mobs earlier runs left behind (once per run and server start). Not saved. */
    private transient boolean straysSwept = false;

    /** 4.61.0 (audit M4): the current room by key, and the cleared rooms' keys in {@link #clearedRooms} order ("" = no key). */
    record RoomKeys(java.util.Optional<String> current, List<String> cleared) {
    }

    // ---- Constructors ----

    /**
     * Construct a fresh run, ready to begin its STARTING phase.
     * Maps start empty; phase=STARTING; outcome=IN_PROGRESS; currentRoomIndex=0;
     * dungeonTimerTicks = resolvedTierConfig.dungeonTimeSeconds() * 20; closeTimerTicks=0.
     *
     * @param tier               the chosen difficulty tier
     * @param resolvedTierConfig snapshotted at run start — admin edits during a run don't affect this run
     * @param hardcoreEnabled    whether hardcore mode is active for this run
     * @param dbsPos             position of the DungeonBossSpawner anchoring this run
     * @param dbsDimension       dimension of the DungeonBossSpawner
     * @param startTick          server tick at which the run was created
     */
    public DungeonRun(
        DifficultyTier tier,
        TierConfig resolvedTierConfig,
        boolean hardcoreEnabled,
        BlockPos dbsPos,
        ResourceKey<Level> dbsDimension,
        long startTick,
        String ownerName
    ) {
        this.phase = DungeonPhase.STARTING;
        this.outcome = DungeonOutcome.IN_PROGRESS;
        this.tier = tier;
        this.ownerName = ownerName == null ? "" : ownerName;
        this.resolvedTierConfig = resolvedTierConfig;
        this.hardcoreEnabled = hardcoreEnabled;
        this.dbsPos = dbsPos;
        this.dbsDimension = dbsDimension;
        this.currentRoomIndex = 0;
        this.dungeonTimerTicks = resolvedTierConfig.dungeonTimeSeconds() * 20;
        this.closeTimerTicks = 0;
        this.initialCloseTimerTicks = 0;
        this.startTick = startTick;
        this.core = new RunCore();
    }

    /**
     * Constructor used by the codec when loading from NBT. Takes every field explicitly.
     * Package-private — outside callers use the public constructor + mutators.
     */
    DungeonRun(
        DungeonPhase phase,
        DungeonOutcome outcome,
        DifficultyTier tier,
        TierConfig resolvedTierConfig,
        boolean hardcoreEnabled,
        BlockPos dbsPos,
        ResourceKey<Level> dbsDimension,
        int currentRoomIndex,
        int dungeonTimerTicks,
        int closeTimerTicks,
        int initialCloseTimerTicks,
        long startTick,
        RunCore core
    ) {
        this.phase = phase;
        this.outcome = outcome;
        this.tier = tier;
        this.ownerName = "";
        this.resolvedTierConfig = resolvedTierConfig;
        this.hardcoreEnabled = hardcoreEnabled;
        this.dbsPos = dbsPos;
        this.dbsDimension = dbsDimension;
        this.currentRoomIndex = currentRoomIndex;
        this.dungeonTimerTicks = dungeonTimerTicks;
        this.closeTimerTicks = closeTimerTicks;
        this.initialCloseTimerTicks = initialCloseTimerTicks;
        this.startTick = startTick;
        this.core = core;
        core.applyLegacyHardcore(hardcoreEnabled);
    }

    // ---- Public getters ----

    public DungeonPhase phase() { return phase; }
    public DungeonOutcome outcome() { return outcome; }
    public DifficultyTier tier() { return tier; }
    public double partyHealthMultiplier() { return partyHealthMultiplier; }
    public void setPartyHealthMultiplier(double multiplier) { this.partyHealthMultiplier = Math.max(1.0, multiplier); }
    public String ownerName() { return ownerName; }
    public TierConfig resolvedTierConfig() { return resolvedTierConfig; }
    /** The activity's reward table, snapshotted at run start like the tier config (not saved with the run). */
    private final net.ledok.arenas_ld.rewards.RewardTables.Snapshot rewardTable = new net.ledok.arenas_ld.rewards.RewardTables.Snapshot();
    public net.ledok.arenas_ld.rewards.RewardTables.Snapshot rewardTable() { return rewardTable; }
    public boolean hardcoreEnabled() { return hardcoreEnabled; }

    /** Whoever dies is out until the party wins: hardcore, or any dungeon with Prisms_LD's rescue (LeDok 2026-12-25). */
    public boolean oneLife() { return hardcoreEnabled || net.ledok.arenas_ld.util.RescueCompat.available(); }
    public BlockPos dbsPos() { return dbsPos; }
    public ResourceKey<Level> dbsDimension() { return dbsDimension; }
    /** Legacy linear progression cursor; branching runs use {@link #currentRoomPos()} instead. */
    public int currentRoomIndex() { return currentRoomIndex; }
    @Nullable public BlockPos currentRoomPos() { return currentRoomPos; }
    public Set<BlockPos> clearedRooms() { return Collections.unmodifiableSet(clearedRooms); }
    public boolean isRoomCleared(BlockPos roomPos) { return clearedRooms.contains(roomPos); }
    public int pendingGraceTicks() { return pendingGraceTicks; }

    /** Players away when the party reached the boss room: their relic charges come back when they do. Not saved. */
    private final java.util.Set<UUID> missedRelicRefill = new java.util.HashSet<>();
    void missRelicRefill(UUID player) { missedRelicRefill.add(player); }
    boolean takeMissedRelicRefill(UUID player) { return missedRelicRefill.remove(player); }
    public int startButton() { return startButton; }
    public void setStartButton(int state) { this.startButton = state; }
    @Nullable public Map<BlockPos, BlockPos> entranceDetectionCache() { return entranceDetectionCache; }
    public int dungeonTimerTicks() { return dungeonTimerTicks; }
    public int closeTimerTicks() { return closeTimerTicks; }
    public int initialCloseTimerTicks() { return initialCloseTimerTicks; }
    public long startTick() { return startTick; }

    public Map<UUID, RunParticipant> participants() { return core.participants(); }
    /** How many players started the run (the party-size reward factor), see {@link RunCore#startPartySize}. */
    public int startPartySize() { return core.startPartySize(); }
    /** How many players are still in the run (the winners a payout pays), see {@link RunCore#finishPartySize}. */
    public int finishPartySize() { return core.finishPartySize(); }
    public Map<UUID, PlayerReturnPoint> returnPoints() { return core.returnPoints(); }
    public Map<UUID, DownedPlayer> downedPlayers() { return core.downedPlayers(); }
    public Map<UUID, Long> disconnectedAt() { return core.disconnectedAt(); }

    // ---- Package-private mutators (called by lifecycle code in Phase E) ----

    void setPhase(DungeonPhase phase) { this.phase = phase; }
    void setOutcome(DungeonOutcome outcome) { this.outcome = outcome; }
    void setCurrentRoomIndex(int index) { this.currentRoomIndex = index; }
    void setCurrentRoomPos(@Nullable BlockPos pos) {
        if (!java.util.Objects.equals(pos, currentRoomPos)) {
            this.currentRoomDoors = List.of(); // another room: its doors are remembered when it first ticks
        }
        this.currentRoomPos = pos;
    }
    /** 4.61.0 (audit M4): the current room's doors as last remembered (empty when unknown). */
    List<BlockPos> currentRoomDoors() { return currentRoomDoors; }
    void setCurrentRoomDoors(List<BlockPos> doors) { this.currentRoomDoors = List.copyOf(doors); }
    /** 4.61.0 (audit M3): marks the run as restored from a save. */
    void markDoorsToRestore() { this.doorsToRestore = true; }
    /** 4.61.0 (audit M3): whether the door states should be re-applied now (true once after a restore). */
    boolean takeDoorsToRestore() {
        boolean take = doorsToRestore;
        doorsToRestore = false;
        return take;
    }
    /**
     * Audit L6: the run's mode (branching or linear) as fixed at its start; a run saved before the mode was saved takes
     * {@code current} once and keeps it.
     */
    boolean branching(java.util.function.BooleanSupplier current) {
        if (branching == null) {
            branching = current.getAsBoolean();
        }
        return branching;
    }
    /** Audit L6: the mode as fixed at run start, or null when not known yet (a run saved before it was saved). */
    @Nullable Boolean branchingOrNull() { return branching; }
    void setBranching(boolean branching) { this.branching = branching; }
    /** Audit L1: whether this run object already swept its instance (once per run and server start). */
    boolean straysSwept() { return straysSwept; }
    void markStraysSwept() { this.straysSwept = true; }
    /** 4.61.0 (audit M5): counts one more tick of waiting before the finalize; false once {@code max} ticks have passed. */
    boolean waitBeforeFinalize(int max) { return finalizeWaitTicks++ < max; }
    /** 4.61.0 (audit M4): whether the room positions already belong to file dungeon instance {@code owner}. */
    boolean usesRoomKeysOf(Object owner) { return roomKeysOwner == owner; }

    /**
     * 4.61.0 (audit M4): the run now takes its rooms from file dungeon instance {@code owner}, whose rooms are
     * {@code keysByPos}. A file room's position is computed from the file, so it can move when the file changes: the
     * current and cleared rooms are carried over by key, from the save (after a restart) or from the instance the run
     * used before. A cleared room whose key is gone from the file is dropped; a current room whose key is gone keeps its
     * position (it is then lost, and auto-cleared with its doors opened). The entrance detection cache goes.
     *
     * @return whether the instance changed
     */
    boolean followRoomKeys(Object owner, Map<BlockPos, String> keysByPos) {
        if (owner == roomKeysOwner) {
            return false;
        }
        RoomKeys keys = savedRoomKeys != null ? savedRoomKeys : roomKeysOwner != null ? currentKeys() : null;
        if (keys != null) {
            Map<String, BlockPos> posByKey = new HashMap<>();
            keysByPos.forEach((pos, key) -> posByKey.put(key, pos));
            if (currentRoomPos != null && keys.current().isPresent()) {
                BlockPos moved = posByKey.get(keys.current().get());
                if (moved != null) {
                    this.currentRoomPos = moved; // the same room: its remembered doors stay
                }
            }
            if (keys.cleared().size() == clearedRooms.size()) {
                List<BlockPos> old = List.copyOf(clearedRooms);
                clearedRooms.clear();
                for (int i = 0; i < old.size(); i++) {
                    String key = keys.cleared().get(i);
                    if (key.isEmpty()) {
                        clearedRooms.add(old.get(i));
                    } else if (posByKey.get(key) != null) {
                        clearedRooms.add(posByKey.get(key));
                    }
                }
            }
        }
        this.roomKeysOwner = owner;
        this.roomKeys = Map.copyOf(keysByPos);
        this.savedRoomKeys = null;
        this.entranceDetectionCache = null;
        return true;
    }

    /** The current and cleared rooms by key as the run knows them now (from the save until they were applied). */
    RoomKeys currentKeys() {
        if (savedRoomKeys != null) {
            return savedRoomKeys;
        }
        if (roomKeys.isEmpty()) {
            return new RoomKeys(java.util.Optional.empty(), List.of());
        }
        return new RoomKeys(
            currentRoomPos == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(roomKeys.get(currentRoomPos)),
            clearedRooms.stream().map(pos -> roomKeys.getOrDefault(pos, "")).toList());
    }
    void addClearedRoom(BlockPos pos) { this.clearedRooms.add(pos); }
    void setPendingGraceTicks(int ticks) { this.pendingGraceTicks = ticks; }
    void setEntranceDetectionCache(@Nullable Map<BlockPos, BlockPos> cache) { this.entranceDetectionCache = cache; }
    void invalidateEntranceDetectionCache() { this.entranceDetectionCache = null; }
    /** Mutable on purpose: the lifecycle registers, re-registers, prunes and clears in place. */
    Map<UUID, BlockPos> roomEntryRegistrations() { return roomEntryRegistrations; }
    int entryWaitingCount() { return entryWaitingCount; }
    int entryWaitingRequired() { return entryWaitingRequired; }
    void setEntryWaiting(int count, int required) {
        this.entryWaitingCount = count;
        this.entryWaitingRequired = required;
    }
    /** True once a second, so quota changes with no door touches (a logout, say) still land. */
    boolean entryEvalHeartbeat() {
        if (--entryEvalHeartbeatTicks <= 0) {
            entryEvalHeartbeatTicks = 20;
            return true;
        }
        return false;
    }
    void setDungeonTimerTicks(int ticks) { this.dungeonTimerTicks = ticks; }
    void setCloseTimerTicks(int ticks) { this.closeTimerTicks = ticks; }
    void setInitialCloseTimerTicks(int ticks) { this.initialCloseTimerTicks = ticks; }

    /** Mutable on purpose: the lifecycle snapshots at run start and refreshes at payout. */
    public Map<UUID, net.ledok.arenas_ld.util.EndRewardPerks> perkSnapshots() { return core.perkSnapshots(); }
    /** The run's live combat stats; its totals go into the run's save. */
    private net.ledok.arenas_ld.stats.RunStats runStats;
    private boolean restoredIndexRegistered;
    private boolean practice;

    public boolean practice() { return practice; }
    void setPractice(boolean practice) { this.practice = practice; }

    /** 4.63.0: a proximity run's progress (null for every other run). */
    @Nullable private ProximityRun proximity;
    /** 4.63.0: the dungeon file says {@code testNoPayout}: the run pays nothing and logs its win. */
    private boolean testNoPayout;

    /** 4.63.0: the proximity progress, or null when the run walks doors (or is a block dungeon). */
    public @Nullable ProximityRun proximity() { return proximity; }
    void setProximity(@Nullable ProximityRun progress) { this.proximity = progress; }

    /** 4.63.0: the run pays nothing (its file's {@code testNoPayout}, fixed at start). */
    public boolean testNoPayout() { return testNoPayout; }
    void setTestNoPayout(boolean on) { this.testNoPayout = on; }

    /** No completion payout, leaderboard, run hooks or stats record: a staff practice or a {@code testNoPayout} run. */
    public boolean paysNothing() { return practice || testNoPayout; }

    boolean registerRestoredIndex() {
        if (restoredIndexRegistered) return false;
        restoredIndexRegistered = true;
        return true;
    }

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

    // ---- Convenience predicates ----

    /** True if the player is currently within their disconnect grace window. */
    public boolean isDisconnected(UUID uuid) { return core.isDisconnected(uuid); }

    /** True if the player has an active downed (awaiting-respawn) entry. */
    public boolean isDowned(UUID uuid) { return core.isDowned(uuid); }

    /** UUIDs of participants whose status is exactly ACTIVE. */
    public Set<UUID> activeParticipantUuids() { return core.activeParticipantUuids(); }

    /** UUIDs of participants eligible for loot at win — any status except REMOVED. */
    public Set<UUID> lootEligibleUuids() { return core.lootEligibleUuids(); }

    /** True only when phase == DONE. */
    public boolean isFinished() {
        return phase == DungeonPhase.DONE;
    }

    // ---- Serialization ----

    /** Branching-mode progression snapshot; EMPTY for legacy runs and pre-upgrade saves. */
    /**
     * 4.61.0 (audit M4): file runs also save their rooms by key ({@code currentRoomKey}, and {@code clearedRoomKeys} in
     * {@code clearedRooms} order, "" for a room without one) and the current room's doors; older saves have none.
     */
    public record RoomProgress(java.util.Optional<BlockPos> currentRoomPos, java.util.List<BlockPos> clearedRooms, int pendingGraceTicks,
                               int startButton, java.util.Optional<String> currentRoomKey, java.util.List<String> clearedRoomKeys,
                               java.util.List<BlockPos> currentRoomDoors) {
        public static final RoomProgress EMPTY = new RoomProgress(java.util.Optional.empty(), java.util.List.of(), -1, 0,
            java.util.Optional.empty(), java.util.List.of(), java.util.List.of());
        public static final Codec<RoomProgress> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.optionalFieldOf("currentRoomPos").forGetter(RoomProgress::currentRoomPos),
            BlockPos.CODEC.listOf().optionalFieldOf("clearedRooms", java.util.List.of()).forGetter(RoomProgress::clearedRooms),
            Codec.INT.optionalFieldOf("pendingGraceTicks", -1).forGetter(RoomProgress::pendingGraceTicks),
            Codec.INT.optionalFieldOf("startButton", 0).forGetter(RoomProgress::startButton),
            Codec.STRING.optionalFieldOf("currentRoomKey").forGetter(RoomProgress::currentRoomKey),
            Codec.STRING.listOf().optionalFieldOf("clearedRoomKeys", java.util.List.of()).forGetter(RoomProgress::clearedRoomKeys),
            BlockPos.CODEC.listOf().optionalFieldOf("currentRoomDoors", java.util.List.of()).forGetter(RoomProgress::currentRoomDoors)
        ).apply(i, RoomProgress::new));
    }

    private RoomProgress snapshotRoomProgress() {
        RoomKeys keys = currentKeys();
        return new RoomProgress(java.util.Optional.ofNullable(currentRoomPos),
            java.util.List.copyOf(clearedRooms), pendingGraceTicks, startButton,
            keys.current(), keys.cleared(), currentRoomDoors);
    }

    private void applyRoomProgress(RoomProgress progress) {
        this.currentRoomPos = progress.currentRoomPos().orElse(null);
        this.clearedRooms.clear();
        this.clearedRooms.addAll(progress.clearedRooms());
        this.pendingGraceTicks = progress.pendingGraceTicks();
        this.startButton = progress.startButton();
        this.currentRoomDoors = List.copyOf(progress.currentRoomDoors());
        this.savedRoomKeys = progress.currentRoomKey().isPresent() || !progress.clearedRoomKeys().isEmpty()
            ? new RoomKeys(progress.currentRoomKey(), List.copyOf(progress.clearedRoomKeys())) : null;
    }

    /** The original fields, the shared per-player ones flattened in from {@link RunCore#MAP_CODEC} under their old keys
     *  — kept in their own group because DFU caps group() at 16 entries. */
    private static final com.mojang.serialization.MapCodec<DungeonRun> BASE_CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            DungeonPhase.CODEC.fieldOf("phase").forGetter(DungeonRun::phase),
            DungeonOutcome.CODEC.fieldOf("outcome").forGetter(DungeonRun::outcome),
            DifficultyTier.CODEC.fieldOf("tier").forGetter(DungeonRun::tier),
            TierConfig.CODEC.fieldOf("tierConfig").forGetter(DungeonRun::resolvedTierConfig),
            Codec.BOOL.fieldOf("hardcore").forGetter(DungeonRun::hardcoreEnabled),
            BlockPos.CODEC.fieldOf("dbsPos").forGetter(DungeonRun::dbsPos),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("dbsDim").forGetter(DungeonRun::dbsDimension),
            Codec.INT.fieldOf("currentRoomIndex").forGetter(DungeonRun::currentRoomIndex),
            Codec.INT.fieldOf("dungeonTimerTicks").forGetter(DungeonRun::dungeonTimerTicks),
            Codec.INT.fieldOf("closeTimerTicks").forGetter(DungeonRun::closeTimerTicks),
            Codec.INT.optionalFieldOf("initialCloseTimerTicks", 0).forGetter(DungeonRun::initialCloseTimerTicks),
            Codec.LONG.fieldOf("startTick").forGetter(DungeonRun::startTick),
            RunCore.MAP_CODEC.forGetter(run -> run.core)
        ).apply(instance, DungeonRun::new)
    );

    public static final Codec<DungeonRun> CODEC = RecordCodecBuilder.create(instance ->
        instance.group(
            BASE_CODEC.forGetter(run -> run),
            Codec.DOUBLE.optionalFieldOf("partyHealthMultiplier", 1.0).forGetter(DungeonRun::partyHealthMultiplier),
            RoomProgress.CODEC.optionalFieldOf("roomProgress", RoomProgress.EMPTY).forGetter(DungeonRun::snapshotRoomProgress),
            // Always true since 4.7.0 (runs hold chunk tickets). The pre-4.7.0 force-load cleanup is gone in 4.47.0,
            // so a read value is ignored; it is still written so a rollback to an older build doesn't take a run
            // saved now for a force-loading one. The default stays false: a default-equal value is not written.
            Codec.BOOL.optionalFieldOf("chunkTickets", false).forGetter(run -> true),
            net.ledok.arenas_ld.stats.RunStatsSave.CODEC.optionalFieldOf("runStats", "").forGetter(DungeonRun::runStatsForSave),
            Codec.BOOL.optionalFieldOf("practice", false).forGetter(DungeonRun::practice),
            // Audit L8: the run's owner (the admin screen's running-instance list). Older saves have none ("").
            Codec.STRING.optionalFieldOf("ownerName", "").forGetter(DungeonRun::ownerName),
            // Audit L6: the mode fixed at run start; older saves have none (read once on the first tick).
            Codec.BOOL.optionalFieldOf("branching").forGetter(run -> java.util.Optional.ofNullable(run.branching)),
            // 4.63.0: proximity progress (absent for other runs) and the no-payout flag (written only when set).
            ProximityRun.CODEC.optionalFieldOf("proximity").forGetter(run -> java.util.Optional.ofNullable(run.proximity)),
            Codec.BOOL.optionalFieldOf("testNoPayout", false).forGetter(DungeonRun::testNoPayout)
        ).apply(instance, (run, partyHealthMultiplier, roomProgress, chunkTickets, runStats, practice, ownerName, branching,
                           proximity, testNoPayout) -> {
            run.practice = practice;
            run.proximity = proximity.orElse(null);
            run.testNoPayout = testNoPayout;
            run.ownerName = ownerName;
            run.branching = branching.orElse(null);
            run.savedRunStats = runStats;
            run.setPartyHealthMultiplier(partyHealthMultiplier);
            run.applyRoomProgress(roomProgress);
            return run;
        })
    );
}
