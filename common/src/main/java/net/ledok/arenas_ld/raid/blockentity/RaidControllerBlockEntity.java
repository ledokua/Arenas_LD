package net.ledok.arenas_ld.raid.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.raid.screen.RaidControllerData;
import net.ledok.arenas_ld.raid.screen.RaidControllerScreenHandler;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.util.InstanceStatus;
import net.ledok.arenas_ld.raid.run.RaidDifficulty;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class RaidControllerBlockEntity extends BlockEntity
    implements ExtendedMenuProvider<RaidControllerData>, net.ledok.arenas_ld.activity.ActivityHost,
    net.ledok.arenas_ld.util.BreakableBlocks.Holder, net.ledok.arenas_ld.util.RunSettings.Holder,
    net.ledok.arenas_ld.util.BrokenSave.Holder {
    private net.ledok.arenas_ld.util.BreakableBlocks breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.DEFAULT;
    private net.ledok.arenas_ld.util.RunSettings runSettings = net.ledok.arenas_ld.util.RunSettings.DEFAULT;

    // ─────────────────────────────────────────────────────────────────────────
    //  Inner types
    // ─────────────────────────────────────────────────────────────────────────

    public record ControllerKey(BlockPos pos, ResourceKey<Level> dimension) {}

    public record RaidInstanceState(
        BlockPos spawnerPos,
        ResourceKey<Level> dimension,
        InstanceStatus status,
        int cooldownTicksRemaining
    ) {
        public net.ledok.arenas_ld.activity.InstanceKey key() { return new net.ledok.arenas_ld.activity.InstanceKey(dimension, spawnerPos); }

        public RaidInstanceState withStatus(InstanceStatus nextStatus, int nextCooldownTicks) {
            return new RaidInstanceState(spawnerPos, dimension, nextStatus, nextCooldownTicks);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Constants
    // ─────────────────────────────────────────────────────────────────────────

    private static final String BUSY_REASON = "arenas_ld:raid";
    /** The respawn interval (downed players come back together every this often): 60 s. */
    private static final int DEFAULT_RESPAWN_TIME_TICKS = 1200;
    private static final int DEFAULT_MAX_PARTY_SIZE = 10;
    private static final int DEFAULT_INVITE_EXPIRY_TICKS = 30 * 20;
    private static final int DEFAULT_COOLDOWN_TICKS = 5 * 60 * 20;
    /** How long the front queued lobby keeps priority on a free instance before it rotates to the next. */
    private static final int QUEUE_PRIORITY_TIMEOUT_TICKS = 20 * 20;
    private static final int DEFAULT_CLOSE_TIMER_SECONDS = 30;
    private static final int DEFAULT_DEATH_TIME_PENALTY_TICKS = 10 * 20;
    private static final int DEFAULT_DISCONNECT_GRACE_TICKS = 5 * 60 * 20;
    private static final int DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS = 5 * 60 * 20;
    private static final int MAX_LEADERBOARD_ENTRIES = 10;

    /** Global registry of all loaded raid controllers (server-side). */
    private static final Set<ControllerKey> CONTROLLERS = Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    public static Set<ControllerKey> getControllers() {
        return CONTROLLERS;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Fields
    // ─────────────────────────────────────────────────────────────────────────

    /** Pool of all registered raid instances. */
    private final List<RaidInstanceState> instances = new ArrayList<>();
    /** All active lobbies. */
    private final List<Lobby> lobbies = new ArrayList<>();
    /** Ordered queue of lobby IDs waiting for a free instance. */
    private final List<UUID> queuedLobbyIds = new ArrayList<>();
    /** While an instance is free: which queued lobby currently holds priority, and since when (tick). Transient. */
    private UUID priorityFrontLobby = null;
    private long priorityFrontSinceTick = -1L;
    /** The front lobby was reminded that it is its turn. Transient. */
    private boolean frontReminded;
    /** All pending invites across all lobbies. */
    private final List<PendingInvite> pendingInvites = new ArrayList<>();
    /** All pending join requests across all lobbies. */
    private final List<PendingJoinRequest> pendingJoinRequests = new ArrayList<>();

    /**
     * In-progress raid runs, keyed by spawner position. Sole index of active raids; each
     * {@link RaidRun} carries its lobby id, so reverse lookups iterate this map.
     */
    private final Map<net.ledok.arenas_ld.activity.InstanceKey, RaidRun> activeRuns = new HashMap<>();
    /** Per-player offline timestamp for grace-period tracking. */
    private final Map<UUID, Long> offlineSinceTick = new HashMap<>();
    /** Leaderboard entries, top 10 per tier. */
    private final Map<DifficultyTier, List<LeaderboardEntry>> leaderboards = new EnumMap<>(DifficultyTier.class);

    private int respawnTimeTicks = DEFAULT_RESPAWN_TIME_TICKS;
    private int maxPartySize = DEFAULT_MAX_PARTY_SIZE;
    private int inviteExpiryTicks = DEFAULT_INVITE_EXPIRY_TICKS;
    private int cooldownTicks = DEFAULT_COOLDOWN_TICKS;
    private int closeTimerSeconds = DEFAULT_CLOSE_TIMER_SECONDS;
    private int deathTimePenaltyTicks = DEFAULT_DEATH_TIME_PENALTY_TICKS;
    private int disconnectGraceTicks = DEFAULT_DISCONNECT_GRACE_TICKS;
    private int lobbyOfflineTimeoutTicks = DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS;
    private String raidName = "";
    /** Stable API id (e.g. {@code arenas_ld:dragon}); assigned on the first server tick when missing. */
    private @Nullable ResourceLocation activityId;
    /** Whether this controller registered with the activity index this session. Transient. */
    private transient boolean activityAttached = false;
    /** Loaded from a save without an activity id (pre-API controller). Transient. */
    private transient boolean loadedWithoutId = false;
    /** The saved State failed to parse at the last load: settings snapshots skip it (see SettingsSnapshots). */
    private transient boolean settingsLoadFailed = false;
    /** The State tag that failed to parse at the last load, written back unchanged until dealt with (see BrokenSave). */
    private final transient net.ledok.arenas_ld.util.BrokenSave brokenSave = new net.ledok.arenas_ld.util.BrokenSave();
    /** Entry-gate locks each open lobby screen last got. Transient. */
    private final transient net.ledok.arenas_ld.activity.LockWatch lockWatch = new net.ledok.arenas_ld.activity.LockWatch();
    /**
     * Open admin screens get one fresh snapshot at the end of the tick: something changed, from a
     * screen (an Apply sends several edits at once) or on its own (a run started or ended, a
     * cooldown ran out). Transient.
     */
    private transient boolean adminSnapshotStale = false;
    /** Per-tier raid configs (health/damage multipliers, time limit, enabled, reward currency). */
    private final Map<DifficultyTier, RaidTierConfig> tierConfigs = new EnumMap<>(DifficultyTier.class);
    /** Instances queued for removal once their current run ends. */
    private final Set<net.ledok.arenas_ld.activity.InstanceKey> pendingInstanceRemovals = new HashSet<>();

    /**
     * Whether this controller has force-loaded its own chunk this session. The controller drives
     * active runs and ticks instance cooldowns from its block-entity tick, so it must keep ticking
     * even when no player is nearby — otherwise cooldowns freeze and runs stall. Set once on the
     * first server tick; the forced-chunk set is released in {@link #setRemoved()}.
     */
    private transient boolean chunkForceLoaded = false;
    /** Audit L22: when this controller's chunk is marked unsaved for its runs. */
    private final transient net.ledok.arenas_ld.util.RunSaveCadence saveCadence = new net.ledok.arenas_ld.util.RunSaveCadence();

    // ─────────────────────────────────────────────────────────────────────────
    //  NBT codecs
    // ─────────────────────────────────────────────────────────────────────────

    /** Groups per-run timing knobs so the State codec stays under DFU's 16-field limit. */
    private record LifecycleTimings(
        int disconnectGraceTicks,
        int lobbyOfflineTimeoutTicks,
        int respawnTimeTicks,
        int deathTimePenaltyTicks
    ) {
        static final Codec<LifecycleTimings> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("disconnectGraceTicks", DEFAULT_DISCONNECT_GRACE_TICKS).forGetter(LifecycleTimings::disconnectGraceTicks),
            Codec.INT.lenientOptionalFieldOf("lobbyOfflineTimeoutTicks", DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS).forGetter(LifecycleTimings::lobbyOfflineTimeoutTicks),
            // The respawn interval, under a new key since 4.22.3: the old "respawnTimeTicks" (a per-player wait,
            // often the old 5 min default) isn't read, so every raid starts on the 60 s interval.
            Codec.INT.lenientOptionalFieldOf("respawnWaveTicks", DEFAULT_RESPAWN_TIME_TICKS).forGetter(LifecycleTimings::respawnTimeTicks),
            Codec.INT.lenientOptionalFieldOf("deathTimePenaltyTicks", DEFAULT_DEATH_TIME_PENALTY_TICKS).forGetter(LifecycleTimings::deathTimePenaltyTicks)
        ).apply(i, LifecycleTimings::new));

        static final LifecycleTimings DEFAULT = new LifecycleTimings(
            DEFAULT_DISCONNECT_GRACE_TICKS, DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS,
            DEFAULT_RESPAWN_TIME_TICKS, DEFAULT_DEATH_TIME_PENALTY_TICKS
        );
    }

    private record InstanceEntry(
        BlockPos spawnerPos,
        String dimension,
        String status,
        int cooldownTicksRemaining
    ) {
        static final Codec<InstanceEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(InstanceEntry::spawnerPos),
            Codec.STRING.fieldOf("dimension").forGetter(InstanceEntry::dimension),
            Codec.STRING.fieldOf("status").forGetter(InstanceEntry::status),
            Codec.INT.fieldOf("cooldownTicksRemaining").forGetter(InstanceEntry::cooldownTicksRemaining)
        ).apply(i, InstanceEntry::new));
    }

    private record InstanceRunEntry(BlockPos spawnerPos, RaidRun run) {
        static final Codec<InstanceRunEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(InstanceRunEntry::spawnerPos),
            RaidRun.CODEC.fieldOf("run").forGetter(InstanceRunEntry::run)
        ).apply(i, InstanceRunEntry::new));
    }

    private record State(
        LifecycleTimings lifecycle,
        int maxPartySize,
        int inviteExpiryTicks,
        int cooldownTicks,
        int closeTimerSeconds,
        List<InstanceEntry> instances,
        List<Lobby> lobbies,
        List<UUID> queuedLobbyIds,
        List<PendingInvite> pendingInvites,
        List<PendingJoinRequest> pendingJoinRequests,
        Map<DifficultyTier, List<LeaderboardEntry>> leaderboards,
        Map<DifficultyTier, RaidTierConfig> tierConfigs,
        List<BlockPos> pendingInstanceRemovals,
        List<InstanceRunEntry> activeRuns,
        List<net.ledok.arenas_ld.activity.InstanceKey> pendingRemovalKeys
    ) {
        // Number and on/off knobs are lenient: a bad value falls back to its default instead of failing the whole
        // State. Lists, maps and ids stay strict, since a silent default there loses data (BrokenSave keeps those).
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            LifecycleTimings.CODEC.lenientOptionalFieldOf("lifecycle", LifecycleTimings.DEFAULT).forGetter(State::lifecycle),
            Codec.INT.lenientOptionalFieldOf("maxPartySize", DEFAULT_MAX_PARTY_SIZE).forGetter(State::maxPartySize),
            Codec.INT.lenientOptionalFieldOf("inviteExpiryTicks", DEFAULT_INVITE_EXPIRY_TICKS).forGetter(State::inviteExpiryTicks),
            Codec.INT.lenientOptionalFieldOf("cooldownTicks", DEFAULT_COOLDOWN_TICKS).forGetter(State::cooldownTicks),
            Codec.INT.lenientOptionalFieldOf("closeTimerSeconds", DEFAULT_CLOSE_TIMER_SECONDS).forGetter(State::closeTimerSeconds),
            InstanceEntry.CODEC.listOf().optionalFieldOf("instances", List.of()).forGetter(State::instances),
            Lobby.CODEC.listOf().optionalFieldOf("lobbies", List.of()).forGetter(State::lobbies),
            UUIDUtil.CODEC.listOf().optionalFieldOf("queuedLobbyIds", List.of()).forGetter(State::queuedLobbyIds),
            PendingInvite.CODEC.listOf().optionalFieldOf("pendingInvites", List.of()).forGetter(State::pendingInvites),
            PendingJoinRequest.CODEC.listOf().optionalFieldOf("pendingJoinRequests", List.of()).forGetter(State::pendingJoinRequests),
            Codec.unboundedMap(DifficultyTier.CODEC, LeaderboardEntry.CODEC.listOf())
                .optionalFieldOf("leaderboards", Map.of()).forGetter(State::leaderboards),
            Codec.unboundedMap(DifficultyTier.CODEC, RaidTierConfig.CODEC)
                .optionalFieldOf("tierConfigs", Map.of()).forGetter(State::tierConfigs),
            BlockPos.CODEC.listOf().optionalFieldOf("pendingInstanceRemovals", List.of()).forGetter(State::pendingInstanceRemovals),
            InstanceRunEntry.CODEC.listOf().optionalFieldOf("activeRuns", List.of()).forGetter(State::activeRuns),
            net.ledok.arenas_ld.activity.InstanceKey.CODEC.listOf().optionalFieldOf("pendingRemovalKeys", List.of()).forGetter(State::pendingRemovalKeys)
        ).apply(i, State::new));
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Constructor
    // ─────────────────────────────────────────────────────────────────────────

    public RaidControllerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.RAID_CONTROLLER_BLOCK_ENTITY, pos, state);
        for (DifficultyTier tier : DifficultyTier.values()) {
            leaderboards.putIfAbsent(tier, new ArrayList<>());
            tierConfigs.putIfAbsent(tier, RaidTierConfig.defaultFor(tier));
        }
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (level != null && !level.isClientSide) {
            CONTROLLERS.add(new ControllerKey(worldPosition, level.dimension()));
            // A chunk load runs loadAdditional before setLevel: the saved runs are here now, so a
            // reconnect after a restart finds its run (RunIndex) before this controller first ticks.
            // A pasted copy of a live controller carries that controller's runs until attach clears
            // them on its first tick: indexing them would point the players' hints at the copy.
            if (!net.ledok.arenas_ld.activity.ActivityRegistry.isUnclaimedCopy(this)) {
                net.ledok.arenas_ld.util.RunIndex.indexRuns(this);
            }
        }
    }

    /**
     * The controller block is being broken or replaced while runs are going: end each one now, as
     * staff force-end does, and close it at once (nothing will tick its exit timer any more). It
     * used to just vanish with the block, leaving its players in the instance in Adventure or
     * Spectator with their busy flag, team and mobs, and its chunk tickets held until the server
     * stopped.
     */
    public void endRunsForRemoval() {
        if (!(level instanceof ServerLevel own)) {
            return;
        }
        net.minecraft.server.MinecraftServer server = own.getServer();
        for (RaidRun run : new java.util.ArrayList<>(activeRuns.values())) {
            int calls = 0;
            // First call: a running run is lost (or won/lost already and closing); second: closed.
            while (activeRuns.get(run.instanceKey()) == run && calls++ < 2) {
                net.ledok.arenas_ld.raid.run.RaidRunLifecycle.forceEnd(server, this, run);
            }
        }
    }

    @Override
    public void setRemoved() {
        if (level instanceof ServerLevel serverLevel) {
            CONTROLLERS.remove(new ControllerKey(worldPosition, serverLevel.dimension()));
            // The chunk stays force-loaded: this also runs when the chunk unloads (every clean
            // stop). Breaking the block lets go of it (the block's onRemove).
        }
        super.setRemoved();
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Static tick entry-point
    // ─────────────────────────────────────────────────────────────────────────

    public static void tick(Level level, BlockPos pos, BlockState state, RaidControllerBlockEntity be) {
        if (level.isClientSide || !(level instanceof ServerLevel serverLevel)) {
            return;
        }
        be.ensureChunkForceLoaded(serverLevel);
        if (!be.activityAttached) {
            be.activityAttached = true;
            net.ledok.arenas_ld.activity.ActivityRegistry.attach(be);
        }
        be.tickCooldowns(serverLevel);
        be.tickQueuePriority(serverLevel);
        be.tickLobbies(serverLevel);
        be.tickActiveRuns(serverLevel);
        be.reconcileInstances(serverLevel);
        // A gate verdict can change on its own (a level-up): re-send those screens.
        for (ServerPlayer viewer : be.lockWatch.changedViewers(be, serverLevel.getGameTime())) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(viewer,
                new net.ledok.arenas_ld.raid.packet.RaidControllerSnapshotPayload(be.getScreenOpeningData(viewer)));
        }
        // One admin snapshot for everything that changed since the last tick.
        if (be.adminSnapshotStale) {
            be.sendAdminSnapshot();
        }
    }

    /** Force-load this controller's chunk (once per session) so it keeps ticking unattended. */
    private void ensureChunkForceLoaded(ServerLevel serverLevel) {
        if (chunkForceLoaded) return;
        net.ledok.arenas_ld.util.ControllerChunks.hold(serverLevel, worldPosition);
        chunkForceLoaded = true;
    }

    /**
     * Drive every active raid run through {@link RaidRunLifecycle}. Each run is ticked in its
     * SPAWNER's level (which may differ from the controller's). Iterates a snapshot because the
     * lifecycle mutates {@code activeRuns} (via {@link #onRaidEnded}) during finalize.
     */
    private void tickActiveRuns(ServerLevel controllerLevel) {
        if (activeRuns.isEmpty()) return;
        var server = controllerLevel.getServer();
        for (RaidRun run : new ArrayList<>(activeRuns.values())) {
            ServerLevel spawnerLevel = server.getLevel(run.spawnerDimension());
            if (spawnerLevel == null) continue;
            // 4.60.4 (audit H2): a failing tick is logged and, if it keeps failing, the run is ended, instead of
            // crashing the server (and again after every restart).
            net.ledok.arenas_ld.util.RunTickGuard.tick("raid", run, run.spawnerPos().toShortString() + " in "
                + run.spawnerDimension().location(), () -> {
                // The run's picked modifiers: mobs spawned this tick get them, its players keep them.
                net.ledok.arenas_ld.util.RunEffects.refresh(server, run.runModifiers(), run.participants());
                // Its live stats: its players carry them, mobs spawned this tick count for it.
                net.ledok.arenas_ld.stats.RunStats stats = runStats(run);
                net.ledok.arenas_ld.util.RunRentals.tickRun(server, stats);
                if (!activeRuns.containsKey(run.instanceKey())) return;
                stats.tick(server);
                net.ledok.arenas_ld.util.RunEffects.during(run.runModifiers(),
                    () -> net.ledok.arenas_ld.stats.RunStats.during(stats, () -> RaidRunLifecycle.tick(spawnerLevel, this, run)));
            }, () -> RaidRunLifecycle.forceEnd(server, this, run));
        }
        // Run state (timers, phases, participants, return points) changes every tick, yet nothing
        // else marks this chunk unsaved; without this, a restart can bring back stale run state
        // (a player who left listed as ACTIVE, a finished run as RUNNING). Audit L22: marked when that
        // state changes or once a minute (not every tick: each save serializes the runs' stats), and
        // saved at once when a run ends (L17: a crash must not replay the payout); see RunSaveCadence.
        saveCadence.afterTick(controllerLevel, worldPosition, saveSignature());
    }

    /**
     * What a restart must keep of the runs (audit L22, {@link net.ledok.arenas_ld.util.RunSaveCadence}); the boss's
     * last position counts by chunk (the chunk the restart loads to find it).
     */
    private net.ledok.arenas_ld.util.RunSaveCadence.Signature saveSignature() {
        var signature = new net.ledok.arenas_ld.util.RunSaveCadence.Signature();
        for (RaidRun run : activeRuns.values()) {
            BlockPos boss = run.bossLastPos();
            signature.run(run.phase(), run.outcome(), run.outcome() != net.ledok.arenas_ld.raid.run.RaidOutcome.IN_PROGRESS,
                run.participants(), run.downedPlayers(), run.disconnectedAt(),
                run.bossUuid(), run.bossParts().size(), run.startButton(),
                boss == null ? null : net.minecraft.world.level.ChunkPos.asLong(boss));
        }
        return signature;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Accessors
    // ─────────────────────────────────────────────────────────────────────────

    public List<RaidInstanceState> getInstances() {
        return Collections.unmodifiableList(instances);
    }

    public List<Lobby> getLobbies() {
        return Collections.unmodifiableList(lobbies);
    }

    public List<UUID> getQueuedLobbyIds() {
        return Collections.unmodifiableList(queuedLobbyIds);
    }

    @Override
    public int queuePlace(UUID lobbyId) {
        return queuedLobbyIds.indexOf(lobbyId) + 1;
    }

    @Override
    public long priorityDeadlineTick(UUID lobbyId) {
        if (priorityFrontSinceTick < 0 || !lobbyId.equals(priorityFrontLobby)
            || queuedLobbyIds.isEmpty() || !queuedLobbyIds.get(0).equals(lobbyId)) {
            return -1L;
        }
        // Alone in the queue the timer only re-sends the reminder, so the turn has no deadline to show.
        return queuedLobbyIds.size() > 1 ? priorityFrontSinceTick + QUEUE_PRIORITY_TIMEOUT_TICKS : 0L;
    }

    public int getRespawnTimeTicks() {
        return Math.max(0, respawnTimeTicks);
    }

    public void setRespawnTimeTicks(int ticks) {
        this.respawnTimeTicks = Math.max(0, ticks);
        markDirtyAndSync();
    }

    public int getMaxPartySize() {
        return Math.max(1, Math.min(20, maxPartySize));
    }

    public void setMaxPartySize(int size) {
        this.maxPartySize = Math.max(1, Math.min(20, size));
        markDirtyAndSync();
    }

    public int getInviteExpiryTicks() {
        return inviteExpiryTicks;
    }

    public boolean setInviteExpiryTicks(int ticks) {
        if (ticks <= 0) return false;
        this.inviteExpiryTicks = ticks;
        markDirtyAndSync();
        return true;
    }

    public int getCooldownTicks() {
        return cooldownTicks;
    }

    public boolean setCooldownTicks(int ticks) {
        if (ticks < 0) return false;
        this.cooldownTicks = ticks;
        markDirtyAndSync();
        return true;
    }

    public int getCloseTimerSeconds() {
        return closeTimerSeconds;
    }

    public boolean setCloseTimerSeconds(int seconds) {
        if (seconds <= 0) return false;
        this.closeTimerSeconds = seconds;
        markDirtyAndSync();
        return true;
    }

    public int getDeathTimePenaltyTicks() {
        return deathTimePenaltyTicks;
    }

    public boolean setDeathTimePenaltyTicks(int ticks) {
        if (ticks < 0) return false;
        this.deathTimePenaltyTicks = ticks;
        markDirtyAndSync();
        return true;
    }

    public int getDisconnectGraceTicks() {
        return disconnectGraceTicks;
    }

    public boolean setDisconnectGraceTicks(int ticks) {
        if (ticks < 0) return false;
        this.disconnectGraceTicks = ticks;
        markDirtyAndSync();
        return true;
    }

    public int getLobbyOfflineTimeoutTicks() {
        return lobbyOfflineTimeoutTicks;
    }

    public boolean setLobbyOfflineTimeoutTicks(int ticks) {
        if (ticks < 0) return false;
        this.lobbyOfflineTimeoutTicks = ticks;
        markDirtyAndSync();
        return true;
    }

    public String getRaidName() {
        return raidName;
    }

    public void setRaidName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() > 48) {
            trimmed = trimmed.substring(0, 48);
        }
        if (this.raidName.equals(trimmed)) {
            return;
        }
        this.raidName = trimmed;
        markDirtyAndSync();
        refreshActivity();
    }

    // ── Activity (public API) ──────────────────────────────────────────────

    @Override
    public net.ledok.arenas_ld.api.ArenasApi.ActivityType activityType() {
        return net.ledok.arenas_ld.api.ArenasApi.ActivityType.RAID;
    }

    @Override
    public @Nullable ResourceLocation activityId() {
        return activityId;
    }

    @Override
    public boolean loadedWithoutId() {
        return loadedWithoutId;
    }

    @Override
    public boolean settingsLoadFailed() {
        return settingsLoadFailed;
    }

    @Override
    public void clearSettingsLoadFailed() {
        settingsLoadFailed = false;
        brokenSave.clear(); // what it holds now is the truth: save it from here on
    }

    @Override
    public void storeActivityId(ResourceLocation id) {
        this.activityId = id;
        markDirtyAndSync();
    }

    @Override
    public String activityName() {
        return raidName;
    }

    @Override
    public void setActivityName(String name) {
        setRaidName(name);
    }

    @Override
    public void clearCopiedState(@Nullable net.ledok.arenas_ld.activity.ActivityHost original) {
        activeRuns.clear();
        // A copy never indexes its copied runs (ActivityRegistry.isUnclaimedCopy), but a hint set before that
        // check (an older entry, a manual index) may still name this block: point the players back at the original.
        if (original instanceof RaidControllerBlockEntity originalController) {
            net.ledok.arenas_ld.util.RunIndex.indexRuns(originalController);
        }
        instances.clear();
        pendingInstanceRemovals.clear();
        leaderboards.values().forEach(List::clear);
        lobbies.clear();
        queuedLobbyIds.clear();
        priorityFrontLobby = null;
        priorityFrontSinceTick = -1L;
        pendingInvites.clear();
        pendingJoinRequests.clear();
        offlineSinceTick.clear();
        markDirtyAndSync();
    }

    @Override
    public List<DifficultyTier> enabledTiers() {
        List<DifficultyTier> enabled = new ArrayList<>();
        for (DifficultyTier tier : DifficultyTier.values()) {
            if (isTierEnabled(tier)) {
                enabled.add(tier);
            }
        }
        return enabled;
    }

    @Override
    public LiveStatus liveStatus() {
        List<ArenasApi.InstanceStatus> instanceStatuses = new ArrayList<>(instances.size());
        for (RaidInstanceState inst : instances) {
            ArenasApi.InstanceState state = switch (inst.status()) {
                case FREE -> ArenasApi.InstanceState.FREE;
                case RUNNING -> ArenasApi.InstanceState.RUNNING;
                case COOLDOWN -> ArenasApi.InstanceState.COOLDOWN;
            };
            int cooldownLeft = state == ArenasApi.InstanceState.COOLDOWN ? Math.max(0, inst.cooldownTicksRemaining()) : 0;
            // Pending removals only ever flag a running instance.
            boolean pendingRemoval = inst.status() == InstanceStatus.RUNNING
                && pendingInstanceRemovals.contains(inst.key());
            instanceStatuses.add(new ArenasApi.InstanceStatus(new ArenasApi.InstanceRef(inst.dimension(), inst.spawnerPos()),
                state, cooldownLeft, pendingRemoval));
        }

        List<ArenasApi.RunStatus> runs = new ArrayList<>();
        if (level instanceof ServerLevel serverLevel) {
            List<RaidRun> ordered = new ArrayList<>(activeRuns.values());
            ordered.sort(Comparator.comparingInt(this::instanceIndex));
            long now = serverLevel.getGameTime();
            for (RaidRun run : ordered) {
                if (!run.isFinished()) {
                    runs.add(RaidRunLifecycle.status(serverLevel.getServer(), run, now));
                }
            }
        }

        int openLobbies = 0;
        int waitingPlayers = 0;
        for (Lobby lobby : lobbies) {
            if (isOpenLobby(lobby)) {
                openLobbies++;
                waitingPlayers += lobby.members().size();
            }
        }
        int queuedLobbies = 0;
        for (UUID lobbyId : queuedLobbyIds) {
            Lobby lobby = getLobbyById(lobbyId);
            if (lobby != null && isOpenLobby(lobby)) {
                queuedLobbies++;
            }
        }
        return new LiveStatus(instanceStatuses, runs, openLobbies, queuedLobbies, waitingPlayers);
    }

    /** Forming or ready: not yet in its run. */
    private static boolean isOpenLobby(Lobby lobby) {
        return lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.FORMING
            || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.READY;
    }

    /** The run's place in the instance list, so status lists runs in the controller's order. */
    private int instanceIndex(RaidRun run) {
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.spawnerPos().equals(run.spawnerPos()) && inst.dimension().equals(run.spawnerDimension())) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    /** The run's live stats, with what the details screen shows about it. */
    public net.ledok.arenas_ld.stats.RunStats runStats(RaidRun run) {
        return run.runStats(() -> new net.ledok.arenas_ld.stats.RunDetailsSource(activityId(),
            net.ledok.arenas_ld.activity.ActivityRegistry.displayName(activityType(), activityName()), "raid", run.tier(),
            new ArenasApi.InstanceRef(run.spawnerDimension(), run.spawnerPos()), run.hardcoreEnabled(), run.runModifiers(),
            run.startTick(), run.resolvedTierConfig().rewardCurrency(), run.resolvedTierConfig().skillExperiencePerWin(),
            switch (run.outcome()) {
                case IN_PROGRESS -> "";
                case WIN -> "win";
                case LOSS_ABANDONED -> "abandoned";
                // Only a staff end is "forced"; LOSS_FORCED is every natural loss (see RaidOutcome).
                case LOSS_STAFF -> "forced";
                default -> "fail";
            },
            run.resolvedTierConfig().effectiveRunLevel(),
            Math.max(0, run.resolvedTierConfig().raidTimeSeconds()),
            runSettings.baseLootRolls()));
    }

    @Override
    public int resetCooldowns(@Nullable ArenasApi.InstanceRef instance) {
        int reset = 0;
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.status() == InstanceStatus.COOLDOWN && inst.cooldownTicksRemaining() > 1
                && (instance == null || (inst.spawnerPos().equals(instance.pos()) && inst.dimension().equals(instance.dimension())))) {
                instances.set(i, inst.withStatus(InstanceStatus.COOLDOWN, 1));
                reset++;
            }
        }
        if (reset > 0) {
            cooldownResetPending = true;
            setChanged();
        }
        return reset;
    }

    @Override
    public int forceEnd(@Nullable ArenasApi.InstanceRef instance) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return 0;
        }
        int ended = 0;
        // A copy: closing a run takes it out of activeRuns.
        for (RaidRun run : new ArrayList<>(activeRuns.values())) {
            if (instance != null
                && !(run.spawnerPos().equals(instance.pos()) && run.spawnerDimension().equals(instance.dimension()))) {
                continue;
            }
            if (RaidRunLifecycle.forceEnd(serverLevel.getServer(), this, run)) {
                ended++;
            }
        }
        if (ended > 0) {
            setChanged(); // a run left on its exit timer must be saved as closing
        }
        return ended;
    }

    @Override
    public int leaderboardEntryCount() {
        return leaderboards.values().stream().mapToInt(List::size).sum();
    }

    @Override
    public int clearLeaderboards() {
        int removed = leaderboardEntryCount();
        // Clear the lists, not the map: every enabled tier keeps its (now empty) board.
        leaderboards.values().forEach(List::clear);
        syncViewers();
        return removed;
    }

    @Override
    public void syncViewers() {
        markDirtyAndSync();
        // The admin snapshot waits for the end of the tick like every other admin edit's: the
        // General tab's Apply sends the name and its settings as separate packets, and the screen
        // takes the first snapshot after a save as the save's echo.
        broadcastSnapshots();
    }

    private void refreshActivity() {
        if (activityAttached) {
            net.ledok.arenas_ld.activity.ActivityRegistry.refresh(this);
        }
    }

    public Map<DifficultyTier, RaidTierConfig> getTierConfigs() {
        return Collections.unmodifiableMap(tierConfigs);
    }

    public RaidTierConfig getTierConfig(DifficultyTier tier) {
        return tierConfigs.getOrDefault(tier, RaidTierConfig.defaultFor(tier));
    }

    public void setTierConfig(DifficultyTier tier, RaidTierConfig config) {
        if (tier == null || config == null) return;
        tierConfigs.put(tier, config);
        markDirtyAndSync();
        refreshActivity();
    }

    /** Live read-only view of in-progress raid runs, keyed by instance (spawner dimension and position). */
    public Map<net.ledok.arenas_ld.activity.InstanceKey, RaidRun> getActiveRuns() {
        return Collections.unmodifiableMap(activeRuns);
    }

    public Set<net.ledok.arenas_ld.activity.InstanceKey> getPendingInstanceRemovals() {
        return Collections.unmodifiableSet(pendingInstanceRemovals);
    }

    /**
     * Convenience UUID-only leave, used by cross-controller lobby cleanup.
     * No server-player reference is needed; member is simply removed.
     */
    public boolean leaveLobby(UUID uuid) {
        Lobby lobby = getLobbyByMember(uuid);
        if (lobby == null) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (lobby.isOwner(uuid)) {
            if (lobby.members().size() <= 1) {
                disbandLobby(lobby);
            } else {
                UUID newOwner = net.ledok.arenas_ld.activity.LobbyOffline.nextOwner(level instanceof ServerLevel sl ? sl.getServer() : null, lobby, uuid);
                replaceLobby(withReadiness(lobby.withMemberRemoved(uuid).withOwner(newOwner)));
            }
        } else {
            replaceLobby(withReadiness(lobby.withMemberRemoved(uuid)));
        }
        dropPendingForLobby(uuid, lobby.lobbyId());
        offlineSinceTick.remove(uuid);
        BusyStateCompat.clearBusy(uuid, BUSY_REASON);
        markDirtyAndSync();
        return true;
    }

    /**
     * A player who is out of this controller's running raid for good (a forfeit with /exit, offline past the
     * disconnect grace, offline at launch) leaves its IN_RUN lobby. Otherwise the lobby keeps them until the raid
     * ends, and every lobby (dungeon, raid, arena) refuses them as "already in a party" all that time. Ownership
     * goes to a member still in the run. The last member is kept: the lobby must not be empty while the run is
     * going, and a run nobody is left in ends at once, which frees them.
     */
    public void dropFromRunningLobby(RaidRun run, UUID member) {
        Lobby lobby = getLobbyById(run.lobbyId());
        if (lobby == null || !lobby.isMember(member) || lobby.members().size() <= 1) return;
        Lobby updated = lobby.withMemberRemoved(member);
        if (lobby.isOwner(member)) {
            java.util.Set<UUID> inRun = run.activeParticipantUuids();
            UUID newOwner = updated.members().stream().filter(inRun::contains).findFirst().orElse(updated.ownerUuid());
            updated = updated.withOwner(newOwner);
        }
        replaceLobby(updated);
        offlineSinceTick.remove(member);
        markDirtyAndSync();
    }

    /**
     * Returns top leaderboard entries for the given RaidDifficulty (legacy helper for ModPackets).
     */
    public java.util.List<net.ledok.arenas_ld.raid.run.RaidLeaderboardEntry> getLeaderboardForDifficulty(net.ledok.arenas_ld.raid.run.RaidDifficulty difficulty) {
        if (difficulty == null) return java.util.List.of();
        DifficultyTier tier = difficulty.toDifficultyTier();
        List<LeaderboardEntry> entries = leaderboards.getOrDefault(tier, java.util.List.of());
        return entries.stream()
            .map(e -> new net.ledok.arenas_ld.raid.run.RaidLeaderboardEntry(e.playerName(), e.timeSeconds()))
            .toList();
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Instance management
    // ─────────────────────────────────────────────────────────────────────────

    public boolean addInstance(BlockPos spawnerPos, ResourceKey<Level> dimension) {
        if (spawnerPos == null || dimension == null) return false;
        for (RaidInstanceState inst : instances) {
            if (inst.spawnerPos().equals(spawnerPos) && inst.dimension().equals(dimension)) return false;
        }
        instances.add(new RaidInstanceState(spawnerPos, dimension, InstanceStatus.FREE, 0));
        markDirtyAndSync();
        net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this); // instance links are part of the snapshot
        return true;
    }

    public boolean removeInstance(BlockPos spawnerPos, ResourceKey<Level> dimension) {
        for (Iterator<RaidInstanceState> it = instances.iterator(); it.hasNext(); ) {
            RaidInstanceState inst = it.next();
            if (inst.spawnerPos().equals(spawnerPos) && inst.dimension().equals(dimension)) {
                if (inst.status() == InstanceStatus.RUNNING) {
                    // Toggle pending-removal flag — actual removal happens when the run ends.
                    if (!pendingInstanceRemovals.remove(inst.key())) {
                        pendingInstanceRemovals.add(inst.key());
                    }
                    markDirtyAndSync();
                    return true;
                }
                it.remove();
                activeRuns.remove(inst.key());
                pendingInstanceRemovals.remove(inst.key());
                markDirtyAndSync();
                net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
                return true;
            }
        }
        return false;
    }

    /** Move an instance one slot up ({@code direction < 0}) or down ({@code direction > 0}) within the pool. */
    public boolean moveInstance(BlockPos spawnerPos, ResourceKey<Level> dimension, int direction) {
        for (int from = 0; from < instances.size(); from++) {
            RaidInstanceState inst = instances.get(from);
            if (!inst.spawnerPos().equals(spawnerPos) || !inst.dimension().equals(dimension)) continue;
            int to = from + Integer.signum(direction);
            if (to == from || to < 0 || to >= instances.size()) return false;
            instances.add(to, instances.remove(from));
            markDirtyAndSync();
            return true;
        }
        return false;
    }

    /**
     * Audit L14: once a second, an instance marked RUNNING with no run stored for it is let go (freed, or unlinked when
     * its removal is pending), as a run's end would. Only an exception between reserving the instance and storing its
     * run leaves one like that; nothing else would ever free it. An instance whose position a stored run still uses
     * (a save from before dimension-aware keys) is left alone.
     */
    private void reconcileInstances(ServerLevel level) {
        if (level.getGameTime() % 20 != 0) return;
        boolean changed = false;
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.status() != InstanceStatus.RUNNING || activeRuns.containsKey(inst.key())
                || activeRuns.keySet().stream().anyMatch(key -> key.pos().equals(inst.spawnerPos()))) {
                continue;
            }
            ArenasLdMod.LOGGER.warn("Raid controller at {}: instance {} in {} was RUNNING with no run; freed.",
                worldPosition, inst.spawnerPos().toShortString(), inst.dimension().location());
            if (pendingInstanceRemovals.remove(inst.key())) {
                instances.remove(i--);
                net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
            } else {
                instances.set(i, inst.withStatus(InstanceStatus.FREE, 0));
            }
            changed = true;
        }
        if (changed) {
            adminSnapshotStale = true;
            markDirtyAndSync();
            broadcastPlayerSnapshots();
        }
    }

    /** Instances held by a lobby's start countdown (lobby id → instance), not saved: free but not offered. */
    private final java.util.Map<UUID, net.ledok.arenas_ld.activity.InstanceKey> preparing = new java.util.HashMap<>();

    @Override
    public boolean holdsInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        return activeRuns.containsKey(key) || preparing.containsValue(key) || instances.stream()
            .anyMatch(inst -> inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING);
    }

    private boolean isFree(RaidInstanceState inst) {
        return inst.status() == InstanceStatus.FREE && !isPreparingInstance(inst)
            && !net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeldByOther(this, inst.key());
    }

    private boolean isPreparingInstance(RaidInstanceState inst) {
        return preparing.containsValue(inst.key());
    }

    /** Reserves this instance (RUNNING) if it is still free; null if not. */
    private @Nullable RaidInstanceState reserveInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.key().equals(key) && isFree(inst)) {
                RaidInstanceState running = inst.withStatus(InstanceStatus.RUNNING, 0);
                instances.set(i, running);
                return running;
            }
        }
        return null;
    }

    private @Nullable RaidInstanceState reserveFreeInstance() {
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (isFree(inst)) {
                RaidInstanceState running = inst.withStatus(InstanceStatus.RUNNING, 0);
                instances.set(i, running);
                return running;
            }
        }
        return null;
    }

    private boolean hasAnyFreeInstance() {
        return instances.stream().anyMatch(this::isFree);
    }

    private void releaseInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING) {
                int cooldown = net.ledok.arenas_ld.util.CooldownClock.aligned(Math.max(0, cooldownTicks), level,
                    level != null && cooldownsCountedAt == level.getGameTime());
                InstanceStatus next = cooldown > 0 ? InstanceStatus.COOLDOWN : InstanceStatus.FREE;
                instances.set(i, inst.withStatus(next, cooldown));
                return;
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Lobby lookups
    // ─────────────────────────────────────────────────────────────────────────

    public @Nullable Lobby getLobbyById(UUID lobbyId) {
        if (lobbyId == null) return null;
        for (Lobby lobby : lobbies) {
            if (lobby.lobbyId().equals(lobbyId)) return lobby;
        }
        return null;
    }

    private int indexOfLobby(UUID lobbyId) {
        for (int i = 0; i < lobbies.size(); i++) {
            if (lobbies.get(i).lobbyId().equals(lobbyId)) return i;
        }
        return -1;
    }

    private void replaceLobby(Lobby updated) {
        int idx = indexOfLobby(updated.lobbyId());
        if (idx >= 0) lobbies.set(idx, updated);
    }

    public @Nullable Lobby getLobbyByMember(UUID playerUuid) {
        if (playerUuid == null) return null;
        for (Lobby lobby : lobbies) {
            if (lobby.isMember(playerUuid)) return lobby;
        }
        return null;
    }

    /**
     * Returns pending invites targeting the given player UUID (for building the legacy info payload).
     */
    public List<PendingInvite> getPendingInvitesForPlayer(UUID playerUuid) {
        List<PendingInvite> result = new ArrayList<>();
        for (PendingInvite inv : pendingInvites) {
            if (inv.invitedUuid().equals(playerUuid)) result.add(inv);
        }
        return result;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Lobby operations
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Creates a new lobby owned by the given player.
     * @return true if created, false if player already has a lobby or is busy.
     */
    public boolean createLobby(ServerPlayer player) {
        UUID uuid = player.getUUID();
        String name = player.getGameProfile().getName();
        DifficultyTier defaultTier = defaultEnabledTier();
        if (defaultTier == null) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.lobby.no_tiers_enabled"));
            return false;
        }
        defaultTier = firstEnterableTier(player, defaultTier);
        if (defaultTier == null) {
            return false;
        }
        // Another lobby (here or elsewhere) is left now that this one can be made.
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, null)) return false;
        Set<UUID> members = new HashSet<>();
        members.add(uuid);
        Map<UUID, String> memberNames = new HashMap<>();
        memberNames.put(uuid, name);
        Lobby lobby = new Lobby(
            UUID.randomUUID(), uuid, name, members, memberNames,
            Set.of(), defaultTier, false,
            net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility.PUBLIC, net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.FORMING,
            level != null ? level.getGameTime() : 0L
        );
        lobbies.add(lobby);
        markDirtyAndSync();
        return true;
    }

    /**
     * 4.61.0 (audit M12): the owner takes their queued lobby out of the queue; the party stays together. False when
     * the player owns no lobby here or it isn't queued. The queue banner's "Leave Queue" used to leave the party.
     */
    public boolean leaveQueue(ServerPlayer player) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID()) || !queuedLobbyIds.remove(lobby.lobbyId())) {
            return false;
        }
        if (lobby.lobbyId().equals(priorityFrontLobby)) {
            priorityFrontLobby = null;
            priorityFrontSinceTick = -1L;
        }
        notifyLobbyMembers(lobby, Component.translatableWithFallback("message.arenas_ld.lobby.left_queue",
                "Your lobby left the queue. The party stays together."),
            net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
        markDirtyAndSync();
        return true;
    }

    /**
     * Removes player from their lobby; transfers ownership or disbands as needed.
     */
    public boolean leaveLobby(ServerPlayer player) {
        UUID uuid = player.getUUID();
        Lobby lobby = getLobbyByMember(uuid);
        if (lobby == null) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) {
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.cannot_leave_running",
                "You can't leave the lobby while its run is in progress."));
            return false;
        }

        if (lobby.isOwner(uuid)) {
            if (lobby.members().size() <= 1) {
                // Only owner left → disband
                disbandLobby(lobby);
            } else {
                UUID newOwner = net.ledok.arenas_ld.activity.LobbyOffline.nextOwner(player.server, lobby, uuid);
                Lobby updated = withReadiness(lobby.withMemberRemoved(uuid).withOwner(newOwner));
                replaceLobby(updated);
                notifyLobbyMembers(updated, Component.translatable("message.arenas_ld.lobby_owner_transferred"));
            }
        } else {
            Lobby updated = withReadiness(lobby.withMemberRemoved(uuid));
            replaceLobby(updated);
        }
        dropPendingForLobby(uuid, lobby.lobbyId());
        offlineSinceTick.remove(uuid);
        BusyStateCompat.clearBusy(uuid, BUSY_REASON);
        markDirtyAndSync();
        return true;
    }

    /**
     * Invites a player by name to the inviter's lobby.
     */
    public boolean invitePlayer(ServerPlayer inviter, UUID inviteeUuid) {
        Lobby lobby = getLobbyByMember(inviter.getUUID());
        if (lobby == null || !lobby.isOwner(inviter.getUUID())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (lobby.isFull(getMaxPartySize())) return false;
        if (!(level instanceof ServerLevel sl)) return false;

        ServerPlayer target = sl.getServer().getPlayerList().getPlayer(inviteeUuid);
        if (target == null || target.getUUID().equals(inviter.getUUID())) return false;
        // Busy elsewhere (a duel, the tutorial), as the dungeon controller checks.
        if (BusyStateCompat.isBusy(target.getUUID())) return false;
        if (getLobbyByMember(target.getUUID()) != null) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.inviteAllowed(inviter, inviteeUuid, this)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(sl.getServer(), inviter, inviteeUuid, this, lobby.selectedTier(), false)) return false;
        // Check if already has pending invite
        for (PendingInvite invite : pendingInvites) {
            if (invite.lobbyId().equals(lobby.lobbyId()) && invite.invitedUuid().equals(target.getUUID())) return false;
        }

        long expiry = (level != null ? level.getGameTime() : 0L) + inviteExpiryTicks;
        pendingInvites.add(new PendingInvite(
            lobby.lobbyId(), target.getUUID(), inviter.getUUID(),
            expiry, lobby.selectedTier(), inviter.getGameProfile().getName()
        ));
        markDirtyAndSync();
        return true;
    }

    /**
     * Accepts an invite and adds the player to the lobby.
     */
    public boolean acceptInvite(ServerPlayer player, UUID lobbyId) {
        UUID uuid = player.getUUID();
        // Busy elsewhere (a duel, the tutorial): the chat "accept" command comes straight here.
        if (BusyStateCompat.isBusy(uuid)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.already_in_party").withStyle(net.minecraft.ChatFormatting.RED));
            return false;
        }
        PendingInvite invite = findInvite(lobbyId, uuid);
        if (invite == null) {
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.invite_expired_or_not_found",
                "That invite has expired or no longer exists."));
            return false;
        }
        Lobby lobby = getLobbyById(lobbyId);
        if (lobby == null || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) {
            pendingInvites.remove(invite);
            markDirtyAndSync();
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.lobby.full_or_started",
                "That lobby is full or its run has started."));
            return false;
        }
        if (lobby.isMember(uuid)) return false;
        if (lobby.isFull(getMaxPartySize())) {
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.lobby.full_or_started",
                "That lobby is full or its run has started."));
            return false;
        }
        if ((level != null ? level.getGameTime() : Long.MAX_VALUE) > invite.expiresAtTick()) {
            pendingInvites.remove(invite);
            markDirtyAndSync();
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.invite_expired_or_not_found",
                "That invite has expired or no longer exists."));
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, lobby.selectedTier())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, lobbyId)) return false;
        lobby = getLobbyById(lobbyId);
        if (lobby == null) return false;

        dropPendingOnJoin(uuid);
        Lobby updated = withReadiness(lobby.withMemberAdded(uuid, player.getGameProfile().getName()));
        replaceLobby(updated);
        markDirtyAndSync();
        return true;
    }

    /**
     * Declines an invite.
     */
    public boolean declineInvite(ServerPlayer player, UUID lobbyId) {
        PendingInvite invite = findInvite(lobbyId, player.getUUID());
        if (invite == null) return false;
        pendingInvites.remove(invite);
        markDirtyAndSync();
        return true;
    }

    /**
     * Owner kicks a member from their lobby.
     */
    public boolean kickFromLobby(ServerPlayer owner, UUID targetUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (owner.getUUID().equals(targetUuid)) return false;
        if (!lobby.isMember(targetUuid)) return false;

        Lobby updated = withReadiness(lobby.withMemberRemoved(targetUuid));
        net.ledok.arenas_ld.packet.LobbyRemovedPayload.kicked(owner.server, targetUuid, activityId(), lobby.lobbyId());
        replaceLobby(updated);
        dropPendingForLobby(targetUuid, lobby.lobbyId());
        offlineSinceTick.remove(targetUuid);
        BusyStateCompat.clearBusy(targetUuid, BUSY_REASON);
        // The kicked player gets a notice (4.43.1: a toast, and the hub goes back to its lobby list).
        markDirtyAndSync();
        return true;
    }

    public boolean setTier(ServerPlayer player, DifficultyTier tier) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (!isTierEnabled(tier)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, tier)) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withTier(tier)));
        markDirtyAndSync();
        return true;
    }

    /** Whether the builder left this tier selectable in the lobby. */
    private boolean isTierEnabled(DifficultyTier tier) {
        return tierConfigs.getOrDefault(tier, RaidTierConfig.defaultFor(tier)).enabled();
    }

    /** The tier a new lobby starts on: NORMAL when enabled, else the first enabled tier,
     *  or {@code null} when every tier is disabled (no lobby can be created then). */
    private @Nullable DifficultyTier defaultEnabledTier() {
        if (isTierEnabled(DifficultyTier.NORMAL)) {
            return DifficultyTier.NORMAL;
        }
        for (DifficultyTier tier : DifficultyTier.values()) {
            if (isTierEnabled(tier)) {
                return tier;
            }
        }
        return null;
    }

    /**
     * The entry gate's pick for a new lobby: {@code preferred} when the owner may enter it, else
     * the first enabled tier they may. Null (with the preferred tier's reason sent) when none.
     */
    private @Nullable DifficultyTier firstEnterableTier(ServerPlayer owner, DifficultyTier preferred) {
        Component refusal = net.ledok.arenas_ld.activity.EntryGates.check(owner, this, preferred);
        if (refusal == null) {
            return preferred;
        }
        for (DifficultyTier tier : enabledTiers()) {
            if (net.ledok.arenas_ld.activity.EntryGates.check(owner, this, tier) == null) {
                return tier;
            }
        }
        owner.sendSystemMessage(refusal);
        return null;
    }

    public boolean setHardcore(ServerPlayer player, boolean hardcore) {
        // Hardcore is the hardcore_run modifier: through setLobbyModifier, so its selectable and refusePick checks apply.
        return setLobbyModifier(player, net.ledok.arenas_ld.rewards.RunModifierCatalog.HARDCORE, hardcore);
    }

    /** The owner switches run modifier {@code id} on or off (one of its exclusive group goes off). */
    public boolean setLobbyModifier(ServerPlayer player, String id, boolean on) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (on && !net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("raid").containsKey(id)) return false;
        if (on && net.ledok.arenas_ld.rewards.RunModifierCatalog.refusePick(player, id, lobby.modifiers())) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withModifier(id, on, net.ledok.arenas_ld.rewards.RunModifierCatalog.sameGroup(id))));
        markDirtyAndSync();
        return true;
    }

    public boolean setVisibility(ServerPlayer player, net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility visibility) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withVisibility(visibility)));
        markDirtyAndSync();
        return true;
    }

    /**
     * Toggles the player's ready state. Updates lobby status to READY when all members ready,
     * back to FORMING when any unready.
     */
    public boolean toggleReady(ServerPlayer player) {
        UUID uuid = player.getUUID();
        Lobby lobby = getLobbyByMember(uuid);
        if (lobby == null) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        // "Rental kits only": a member can't get ready before picking a rental build (told why).
        if (!lobby.readyMembers().contains(uuid) && net.ledok.arenas_ld.util.RunRentals.required(this)
            && !net.ledok.arenas_ld.util.RunRentals.hasPick(uuid, lobby)) {
            Component pickFirst = Component.translatable("message.arenas_ld.rental.pick_first")
                .withStyle(net.minecraft.ChatFormatting.RED);
            player.displayClientMessage(pickFirst, false);
            net.ledok.arenas_ld.packet.LobbyNoticePayload.send(player, lobby, pickFirst, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }

        Lobby updated;
        if (lobby.readyMembers().contains(uuid)) {
            updated = lobby.withUnready(uuid);
        } else {
            updated = lobby.withReady(uuid);
        }
        // Update status
        if (updated.allReady()) {
            updated = updated.withStatus(net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.READY);
        } else if (updated.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.READY) {
            updated = updated.withStatus(net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.FORMING);
        }
        replaceLobby(updated);
        markDirtyAndSync();
        return true;
    }

    /**
     * Directly joins a PUBLIC lobby.
     */
    public boolean joinLobby(ServerPlayer player, UUID lobbyId) {
        UUID uuid = player.getUUID();
        // Busy elsewhere (a duel, the tutorial), as the dungeon controller checks.
        if (BusyStateCompat.isBusy(uuid)) return false;
        Lobby lobby = getLobbyById(lobbyId);
        if (lobby == null || lobby.isMember(uuid)) return false;
        if (lobby.visibility() != net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility.PUBLIC) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(getMaxPartySize())) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, lobby.selectedTier())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(player, lobby)) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, lobbyId)) return false;
        lobby = getLobbyById(lobbyId);
        if (lobby == null) return false;

        Lobby updated = withReadiness(lobby.withMemberAdded(uuid, player.getGameProfile().getName()));
        replaceLobby(updated);
        dropPendingOnJoin(uuid);
        markDirtyAndSync();
        return true;
    }

    /**
     * Sends a join request to a FRIENDS lobby.
     */
    public boolean requestJoin(ServerPlayer player, UUID lobbyId) {
        UUID uuid = player.getUUID();
        Lobby lobby = getLobbyById(lobbyId);
        if (lobby == null || lobby.isMember(uuid)) return false;
        if (lobby.visibility() != net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility.FRIENDS) return false;
        // Friends-only means friends only: a modified client can ask for any lobby id it saw or guessed.
        if (!net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(player, lobby, pendingInvites)) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(getMaxPartySize())) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, lobby.selectedTier())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(player, lobby)) return false;
        // No duplicate requests
        for (PendingJoinRequest req : pendingJoinRequests) {
            if (req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(uuid)) return false;
        }

        long expiry = (level != null ? level.getGameTime() : 0L) + inviteExpiryTicks;
        pendingJoinRequests.add(new PendingJoinRequest(
            lobbyId, uuid, player.getGameProfile().getName(), expiry, lobby.selectedTier()
        ));
        markDirtyAndSync();
        return true;
    }

    /**
     * Owner accepts a join request.
     */
    public boolean acceptJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;

        PendingJoinRequest req = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (req == null) return false;
        pendingJoinRequests.remove(req);

        if (lobby.isMember(requesterUuid) || lobby.isFull(getMaxPartySize())) return false;
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.DISBANDED) return false;
        // The requester got busy elsewhere (a duel, the tutorial) since asking, as the dungeon controller checks.
        if (BusyStateCompat.isBusy(requesterUuid)) {
            markDirtyAndSync();
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(owner.server, owner, requesterUuid, this, lobby.selectedTier(), true)) {
            markDirtyAndSync();
            return false;
        }

        String requesterName = req.requesterName();
        if (level instanceof ServerLevel sl) {
            ServerPlayer requester = sl.getServer().getPlayerList().getPlayer(requesterUuid);
            if (requester != null) requesterName = requester.getGameProfile().getName();
        }
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(owner.server, requesterUuid, lobby.lobbyId())) {
            markDirtyAndSync();
            return false;
        }
        lobby = getLobbyById(lobby.lobbyId());
        if (lobby == null) return false;
        Lobby updated = withReadiness(lobby.withMemberAdded(requesterUuid, requesterName));
        replaceLobby(updated);
        dropPendingOnJoin(requesterUuid);
        markDirtyAndSync();
        return true;
    }

    /**
     * Owner declines a join request.
     */
    public boolean declineJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;

        PendingJoinRequest req = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (req == null) return false;
        pendingJoinRequests.remove(req);
        markDirtyAndSync();
        return true;
    }

    /**
     * Owner starts the raid. If a free instance exists the run starts immediately;
     * otherwise the lobby is queued.
     */
    public boolean startRaid(ServerPlayer player) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID())) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.only_owner_can_start_dungeon"));
            return false;
        }
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) return false;
        if (net.ledok.arenas_ld.util.RunPreparation.isPreparing(lobby.lobbyId())) return false;
        if (!(level instanceof ServerLevel serverLevel)) return false;
        // Only the client hid Start until everyone is ready and online; the queue's chat [Start] and a modified
        // client came here anyway and pulled unready, offline or busy members in. Checked as the dungeon does.
        Component partyRefusal = startRefusal(serverLevel.getServer(), lobby);
        if (partyRefusal != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, partyRefusal);
            player.sendSystemMessage(partyRefusal);
            net.ledok.arenas_ld.packet.LobbyNoticePayload.send(player, lobby, partyRefusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }
        // The builder may have disabled the tier while the lobby was forming.
        if (!isTierEnabled(lobby.selectedTier())) {
            Component tierOff = Component.translatable("message.arenas_ld.lobby.tier_disabled");
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, tierOff);
            notifyLobbyMembers(lobby, tierOff, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }
        Component refusal = net.ledok.arenas_ld.activity.EntryGates.partyRefusal(serverLevel.getServer(), lobby, this, lobby.selectedTier());
        if (refusal != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, refusal);
            notifyLobbyMembers(lobby, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }

        boolean isFront = queuedLobbyIds.isEmpty() || queuedLobbyIds.get(0).equals(lobby.lobbyId());
        boolean free = hasAnyFreeInstance();

        // No free instance, or other lobbies are ahead in line → queue this lobby and report.
        if (!free || !isFront) {
            if (!queuedLobbyIds.contains(lobby.lobbyId())) {
                queuedLobbyIds.add(lobby.lobbyId());
            }
            int position = queuedLobbyIds.indexOf(lobby.lobbyId()) + 1;
            if (!free) {
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby.queued",
                    position, formatDuration(getEstimatedWaitSeconds())), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            } else {
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby.queue_position", position), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            }
            markDirtyAndSync();
            return false;
        }

        RaidInstanceState freeInst = reserveFreeInstance();
        if (freeInst == null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.NO_FREE_INSTANCE);
            markDirtyAndSync();
            return false;
        }
        queuedLobbyIds.remove(lobby.lobbyId());
        if (net.ledok.arenas_ld.util.RunPreparation.enabled()) {
            return prepareRaid(serverLevel, lobby, freeInst);
        }
        return launchRaidOnInstance(serverLevel, lobby, freeInst);
    }

    /** Why the lobby can't start: a member not ready, offline or busy elsewhere; null when it can. */
    private @Nullable Component startRefusal(net.minecraft.server.MinecraftServer server, Lobby lobby) {
        if (!lobby.allReady()) {
            return Component.translatable("gui.arenas_ld.raid_controller.error.all_ready_required").withStyle(net.minecraft.ChatFormatting.RED);
        }
        for (UUID member : lobby.members()) {
            String name = lobby.memberNames().getOrDefault(member, member.toString());
            if (server.getPlayerList().getPlayer(member) == null) {
                return Component.translatableWithFallback("message.arenas_ld.lobby.member_offline",
                    "Can't start: %s is offline.", name).withStyle(net.minecraft.ChatFormatting.RED);
            }
        }
        Component dead = net.ledok.arenas_ld.util.RunPreparation.deadMember(server, lobby);
        if (dead != null) {
            return dead.copy().withStyle(net.minecraft.ChatFormatting.RED);
        }
        // A member who got busy elsewhere after joining (a duel, the tutorial) would be teleported out of it.
        String busy = busyMember(lobby);
        if (busy != null) {
            return Component.translatableWithFallback("message.arenas_ld.lobby.member_busy",
                "Can't start: %s is busy with another activity.", busy).withStyle(net.minecraft.ChatFormatting.RED);
        }
        return null;
    }

    /** The first member busy in another activity (BusyLib: a duel, the tutorial), or null. */
    private static @Nullable String busyMember(Lobby lobby) {
        for (UUID member : lobby.members()) {
            if (BusyStateCompat.isBusy(member)) {
                return lobby.memberNames().getOrDefault(member, member.toString());
            }
        }
        return null;
    }

    /**
     * The start countdown ({@link net.ledok.arenas_ld.util.RunPreparation}): the reserved instance goes back to free
     * but is held for this lobby, its chunks load, and the raid launches when the countdown ends. A party change, an
     * offline member or a gone lobby cancels it.
     */
    private boolean prepareRaid(ServerLevel serverLevel, Lobby lobby, RaidInstanceState reserved) {
        net.ledok.arenas_ld.activity.InstanceKey key = reserved.key();
        for (int i = 0; i < instances.size(); i++) {
            if (instances.get(i).key().equals(key)) {
                instances.set(i, instances.get(i).withStatus(InstanceStatus.FREE, 0));
            }
        }
        ServerLevel spawnerLevel = serverLevel.getServer().getLevel(reserved.dimension());
        if (spawnerLevel == null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.SPAWNER_MISSING);
            markDirtyAndSync();
            return false;
        }
        UUID lobbyId = lobby.lobbyId();
        java.util.Set<UUID> party = new java.util.HashSet<>(lobby.members());
        preparing.put(lobbyId, key);
        boolean began = net.ledok.arenas_ld.util.RunPreparation.begin(serverLevel.getServer(), lobbyId,
            RaidRunLifecycle.preloadChunks(spawnerLevel, reserved.spawnerPos(), net.ledok.arenas_ld.util.RunPreparation.radius()),
            new net.ledok.arenas_ld.util.RunPreparation.Hooks() {
                @Override
                public java.util.Collection<UUID> members() {
                    return party;
                }

                @Override
                public String activity() {
                    return String.valueOf(RaidControllerBlockEntity.this.activityId());
                }

                @Override
                public java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrival() {
                    return RaidRunLifecycle.arrivalChunks(spawnerLevel, reserved.spawnerPos());
                }

                @Override
                public @Nullable Component problem(net.minecraft.server.MinecraftServer server) {
                    if (isRemoved()) {
                        return Component.translatableWithFallback("message.arenas_ld.run.prepare.gone", "the lobby is gone");
                    }
                    Lobby current = getLobbyById(lobbyId);
                    Component problem = net.ledok.arenas_ld.util.RunPreparation.partyProblem(server, current, party, true);
                    if (problem == null && current != null) {
                        // Our own run marks the party busy only at launch, so this never trips on this run.
                        String busy = busyMember(current);
                        if (busy != null) {
                            problem = Component.translatableWithFallback("message.arenas_ld.run.prepare.busy",
                                "%s is busy with another activity", busy);
                        }
                    }
                    return problem;
                }

                @Override
                public void launch(net.minecraft.server.MinecraftServer server) {
                    preparing.remove(lobbyId);
                    Lobby current = getLobbyById(lobbyId);
                    Component refusal = current == null ? null
                        : net.ledok.arenas_ld.activity.EntryGates.partyRefusal(server, current, RaidControllerBlockEntity.this, current.selectedTier());
                    if (refusal == null && current != null) {
                        refusal = startRefusal(server, current);
                    }
                    if (current == null || refusal != null) {
                        if (current != null) notifyLobbyMembers(current, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
                        markDirtyAndSync();
                        return;
                    }
                    RaidInstanceState inst = reserveInstance(key);
                    if (inst == null) {
                        inst = reserveFreeInstance();
                    }
                    if (inst == null) {
                        notifyLobbyMembers(current, Component.translatableWithFallback("message.arenas_ld.run.prepare.no_instance",
                            "No free instance any more; press start again."), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
                        markDirtyAndSync();
                        return;
                    }
                    launchRaidOnInstance(serverLevel, current, inst);
                    markDirtyAndSync();
                }

                @Override
                public void cancelled(net.minecraft.server.MinecraftServer server, Component reason) {
                    preparing.remove(lobbyId);
                    markDirtyAndSync();
                }

                @Override
                public void closeScreens(net.minecraft.server.MinecraftServer server) {
                    var close = new net.ledok.arenas_ld.raid.packet.RaidCloseScreenPayload(worldPosition);
                    for (UUID member : party) {
                        ServerPlayer player = server.getPlayerList().getPlayer(member);
                        if (player != null) {
                            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(player, close);
                        }
                    }
                }
            });
        if (!began) {
            preparing.remove(lobbyId);
            RaidInstanceState inst = reserveInstance(key);
            return inst != null && launchRaidOnInstance(serverLevel, lobby, inst);
        }
        markDirtyAndSync();
        return true;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Run end notification (called by RaidBossSpawnerBlockEntity)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * @return each recorded winner's place on the tier's board, by player name (4.47.0: the lifecycle tells them);
     *         empty for a loss
     */
    public Map<String, net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement> onRaidEnded(
        net.ledok.arenas_ld.activity.InstanceKey key,
        boolean wasWin,
        RaidDifficulty difficulty,
        List<String> playerNames,
        int timeSeconds
    ) {
        Map<String, net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement> placements = new java.util.HashMap<>();
        // Update leaderboard
        if (wasWin && playerNames != null && difficulty != null) {
            DifficultyTier tier = difficulty.toDifficultyTier();
            long now = System.currentTimeMillis();
            List<LeaderboardEntry> list = leaderboards.computeIfAbsent(tier, t -> new ArrayList<>());
            for (String name : playerNames) {
                if (name == null || name.isBlank()) continue;
                placements.put(name, net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement.record(
                    list, new LeaderboardEntry(name, timeSeconds, now), MAX_LEADERBOARD_ENTRIES));
            }
            // A later teammate's insert can push an earlier one down or off the top list: rank them on the final board.
            placements.replaceAll((name, placement) -> placement.rankedOn(list, name));
        }

        // Find which lobby this spawner belonged to via the active run
        RaidRun endingRun = activeRuns.get(key);
        UUID lobbyId = endingRun != null ? endingRun.lobbyId() : null;

        // Clear busy state
        if (lobbyId != null) {
            Lobby lobby = getLobbyById(lobbyId);
            if (lobby != null) {
                for (UUID memberUuid : lobby.members()) {
                    BusyStateCompat.clearBusy(memberUuid, BUSY_REASON);
                }
                lobbies.remove(lobby);
                // Clean up related invites, requests, queue
                final UUID finalLobbyId = lobbyId;
                pendingInvites.removeIf(inv -> inv.lobbyId().equals(finalLobbyId));
                pendingJoinRequests.removeIf(req -> req.lobbyId().equals(finalLobbyId));
            }
            queuedLobbyIds.remove(lobbyId);
        } else if (playerNames != null && level instanceof ServerLevel sl) {
            for (String name : playerNames) {
                ServerPlayer p = sl.getServer().getPlayerList().getPlayerByName(name);
                if (p != null) BusyStateCompat.clearBusy(p.getUUID(), BUSY_REASON);
            }
        }

        // Release the instance, or unlink it when an admin removed it while this run was going.
        if (pendingInstanceRemovals.remove(key)) {
            instances.removeIf(inst -> inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING);
            net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
        } else {
            releaseInstance(key);
        }

        // Tear down the run-side mirror entry.
        activeRuns.remove(key);
        if (endingRun != null) {
            net.ledok.arenas_ld.util.RunIndex.forgetRun(net.ledok.arenas_ld.util.RunIndex.Mode.RAID, key, endingRun.participants().keySet());
        }

        // The freed instance is now on cooldown; tickQueuePriority offers it to the queue front
        // once the cooldown expires (notify-only, never auto-start).
        adminSnapshotStale = true;
        markDirtyAndSync();
        return placements;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Tick helpers
    // ─────────────────────────────────────────────────────────────────────────

    /** A staff reset cut a cooldown to one tick: count down on the next tick, not the next step. Transient. */
    private transient boolean cooldownResetPending = false;
    /** Game tick the cooldowns were last counted on (see {@link net.ledok.arenas_ld.util.CooldownClock#aligned}). Transient. */
    private transient long cooldownsCountedAt = Long.MIN_VALUE;

    /**
     * Counts instance cooldowns down, once a second. Only an instance coming free is sent to clients:
     * no client reads the countdown from the block entity (the admin screen counts down
     * by itself), so resending the whole controller each tick was pure network load.
     */
    private void tickCooldowns(ServerLevel level) {
        // One-second steps (see CooldownClock): no record per cooling instance per tick.
        boolean step = net.ledok.arenas_ld.util.CooldownClock.isStep(level);
        cooldownsCountedAt = level.getGameTime();
        if (!step && !cooldownResetPending) return;
        cooldownResetPending = false;
        boolean freed = false;
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState inst = instances.get(i);
            if (inst.status() != InstanceStatus.COOLDOWN) continue;
            int remaining = net.ledok.arenas_ld.util.CooldownClock.advance(inst.cooldownTicksRemaining(), step);
            InstanceStatus next = remaining > 0 ? InstanceStatus.COOLDOWN : InstanceStatus.FREE;
            instances.set(i, inst.withStatus(next, remaining));
            freed |= next == InstanceStatus.FREE;
        }
        if (freed) {
            adminSnapshotStale = true;
            markDirtyAndSync();
            broadcastPlayerSnapshots();
        }
        // A step that frees nothing isn't marked dirty: a save between steps keeps the older
        // remaining time (at worst a little more cooldown after a crash).
    }

    private void tickLobbies(ServerLevel serverLevel) {
        long now = serverLevel.getGameTime();
        boolean changed = false;

        // Expire invites
        changed |= pendingInvites.removeIf(inv -> now > inv.expiresAtTick());

        // Expire join requests
        changed |= pendingJoinRequests.removeIf(req -> now > req.expiresAtTick());

        // Clean offline members
        List<UUID> toDisband = new ArrayList<>();
        for (Lobby lobby : List.copyOf(lobbies)) {
            if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN) {
                offlineSinceTick.keySet().removeIf(lobby::isMember);
                continue;
            }
            Lobby left = net.ledok.arenas_ld.activity.LobbyOffline.dropTimedOut(serverLevel.getServer(), lobby,
                offlineSinceTick, now, lobbyOfflineTimeoutTicks);
            if (left == null) {
                toDisband.add(lobby.lobbyId());
            } else if (left != lobby) {
                replaceLobby(withReadiness(left));
                changed = true;
            }
        }

        // Disband empty lobbies
        for (UUID lobbyId : toDisband) {
            Lobby lobby = getLobbyById(lobbyId);
            if (lobby != null) {
                disbandLobby(lobby);
                changed = true;
            }
        }

        if (changed) {
            markDirtyAndSync();
        }
    }

    /** Estimated ticks until the soonest instance frees (run remaining + cooldown, or current cooldown). */
    public int estimateWaitTicks() {
        int min = Integer.MAX_VALUE;
        for (RaidInstanceState inst : instances) {
            int untilFree;
            if (inst.status() == InstanceStatus.RUNNING) {
                RaidRun run = activeRuns.get(inst.key());
                int remaining = run != null ? Math.max(0, run.timerTicks()) : 0;
                untilFree = remaining + cooldownTicks;
            } else if (inst.status() == InstanceStatus.COOLDOWN) {
                untilFree = inst.cooldownTicksRemaining();
            } else {
                untilFree = 0;
            }
            min = Math.min(min, untilFree);
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    public int getEstimatedWaitSeconds() {
        return estimateWaitTicks() / 20;
    }

    /** Notifies the front queued lobby that an instance is free (clickable [Start]; does not auto-start). */
    private void notifyFrontOfQueue() {
        if (queuedLobbyIds.isEmpty() || !hasAnyFreeInstance() || !(level instanceof ServerLevel serverLevel)) {
            return;
        }
        while (!queuedLobbyIds.isEmpty() && getLobbyById(queuedLobbyIds.get(0)) == null) {
            queuedLobbyIds.remove(0);
        }
        if (queuedLobbyIds.isEmpty()) {
            return;
        }
        Lobby front = getLobbyById(queuedLobbyIds.get(0));
        if (front == null) {
            return;
        }
        Component start = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.lobby.button.start"), 0x86D36C,
            net.ledok.arenas_ld.util.LobbyChatActions.startCommand(serverLevel, worldPosition),
            Component.translatable("message.arenas_ld.lobby.button.start.hover"));
        notifyLobbyMembers(front, Component.translatable("message.arenas_ld.lobby.instance_free").append(" ").append(start));
        // The footer gets the line without the chat's [Start] (it has its own Start button).
        net.ledok.arenas_ld.packet.LobbyNoticePayload.toMembers(serverLevel.getServer(), front,
            Component.translatable("message.arenas_ld.lobby.instance_free"), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
    }

    /**
     * Per-tick queue priority. While an instance is free, the front lobby has
     * {@link #QUEUE_PRIORITY_TIMEOUT_TICKS} to start; if it doesn't, priority rotates to the next
     * lobby (the laggard goes to the back). Notify-only — never auto-starts.
     */
    private void tickQueuePriority(ServerLevel serverLevel) {
        while (!queuedLobbyIds.isEmpty() && getLobbyById(queuedLobbyIds.get(0)) == null) {
            queuedLobbyIds.remove(0);
            markDirtyAndSync();
        }
        if (serverLevel.getGameTime() % 20 == 0) {
            tickQueueDiagnostics(serverLevel);
        }
        if (queuedLobbyIds.isEmpty() || !hasAnyFreeInstance()) {
            priorityFrontLobby = null;
            priorityFrontSinceTick = -1L;
            return;
        }

        long now = serverLevel.getGameTime();
        UUID front = queuedLobbyIds.get(0);
        if (!front.equals(priorityFrontLobby)) {
            priorityFrontLobby = front;
            priorityFrontSinceTick = now;
            frontReminded = false;
            notifyFrontOfQueue();
            return;
        }
        if (now - priorityFrontSinceTick < QUEUE_PRIORITY_TIMEOUT_TICKS) {
            return;
        }
        if (queuedLobbyIds.size() > 1) {
            UUID demoted = queuedLobbyIds.remove(0);
            queuedLobbyIds.add(demoted);
            Lobby demotedLobby = getLobbyById(demoted);
            if (demotedLobby != null) {
                notifyLobbyMembers(demotedLobby, Component.translatable("message.arenas_ld.lobby.priority_lost")
                    .withStyle(net.minecraft.ChatFormatting.YELLOW), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.WARN);
            }
            priorityFrontLobby = null;
            priorityFrontSinceTick = -1L;
            markDirtyAndSync();
            broadcastPlayerSnapshots();
        } else {
            priorityFrontSinceTick = now;
            if (!frontReminded) { // once, then it keeps its turn in silence
                frontReminded = true;
                notifyFrontOfQueue();
            }
        }
    }

    /** Once a second: why the queue still waits ({@link net.ledok.arenas_ld.activity.StartDiagnostics#queueTick}). */
    private void tickQueueDiagnostics(ServerLevel serverLevel) {
        if (queuedLobbyIds.isEmpty()) {
            // Nothing waits: skip building the slot list (a dungeon's free-instance check walks every
            // controller), so an idle controller costs nothing here.
            net.ledok.arenas_ld.activity.StartDiagnostics.queueCleared(this);
            return;
        }
        List<Lobby> queued = queuedLobbyIds.stream().distinct().map(this::getLobbyById)
            .filter(java.util.Objects::nonNull).toList();
        List<net.ledok.arenas_ld.activity.StartDiagnostics.Slot> slots = new ArrayList<>(instances.size());
        for (RaidInstanceState inst : instances) {
            slots.add(pendingInstanceRemovals.contains(inst.key()) ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.REMOVING
                : inst.status() == InstanceStatus.RUNNING ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.RUNNING
                : inst.status() == InstanceStatus.COOLDOWN ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.COOLDOWN
                : isFree(inst) ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.FREE
                : net.ledok.arenas_ld.activity.StartDiagnostics.Slot.HELD); // a countdown or another activity
        }
        net.ledok.arenas_ld.activity.StartDiagnostics.queueTick(this, serverLevel, queued, slots);
    }

    /**
     * Pushes fresh data to this controller's open screens after a change: each lobby screen its
     * player's lobby snapshot now, the admin screens one admin snapshot at the end of the tick.
     */
    public void broadcastSnapshots() {
        broadcastPlayerSnapshots();
        adminSnapshotStale = true;
    }

    /** Pushes the player-facing controller snapshot to everyone with its lobby screen open (live queue/lobby UI). */
    private void broadcastPlayerSnapshots() {
        if (!(level instanceof ServerLevel serverLevel) || serverLevel.getServer() == null) {
            return;
        }
        for (ServerPlayer target : net.ledok.arenas_ld.activity.LobbyScreens.viewers(this)) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(target,
                new net.ledok.arenas_ld.raid.packet.RaidControllerSnapshotPayload(getScreenOpeningData(target)));
        }
    }

    /**
     * Pushes the admin snapshot to the ops whose admin screen shows this controller, and to no one
     * else: it carries the whole setup. Built once, and only when someone is looking.
     */
    private void sendAdminSnapshot() {
        adminSnapshotStale = false;
        List<ServerPlayer> viewers = net.ledok.arenas_ld.activity.AdminScreens.viewers(this);
        if (viewers.isEmpty()) {
            return;
        }
        net.ledok.arenas_ld.raid.packet.RaidControllerAdminSnapshotPayload payload =
            new net.ledok.arenas_ld.raid.packet.RaidControllerAdminSnapshotPayload(buildAdminData());
        for (ServerPlayer viewer : viewers) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(viewer, payload);
        }
    }

    private void freeReservation(net.ledok.arenas_ld.activity.InstanceKey key) {
        for (int i = 0; i < instances.size(); i++) {
            RaidInstanceState instance = instances.get(i);
            if (instance.key().equals(key)) {
                instances.set(i, instance.withStatus(InstanceStatus.FREE, 0));
                return;
            }
        }
    }

    private boolean launchRaidOnInstance(ServerLevel serverLevel, Lobby lobby, RaidInstanceState instance) {
        ServerLevel spawnerLevel = serverLevel.getServer().getLevel(instance.dimension());
        if (spawnerLevel == null || !(spawnerLevel.getBlockEntity(instance.spawnerPos()) instanceof RaidBossSpawnerBlockEntity)) {
            freeReservation(instance.key());
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.SPAWNER_MISSING);
            return false;
        }
        // A linked raid file that isn't loaded (4.56.0): no run until it is.
        Component unavailable = ((RaidBossSpawnerBlockEntity) spawnerLevel.getBlockEntity(instance.spawnerPos())).source().unavailable();
        if (unavailable != null) {
            freeReservation(instance.key());
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, unavailable);
            notifyLobbyMembers(lobby, unavailable.copy().withStyle(net.minecraft.ChatFormatting.RED));
            markDirtyAndSync();
            return false;
        }

        List<ServerPlayer> players = resolveOnlinePlayers(lobby, serverLevel.getServer());
        if (players.isEmpty()) {
            freeReservation(instance.key());
            // Nobody to tell; kept for the status command.
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), false, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.NOBODY_ONLINE);
            return false;
        }

        RaidDifficulty difficulty = RaidDifficulty.from(lobby.selectedTier());

        // Register the run BEFORE startBattle so the lifecycle can wire its initial state.
        // spawnerDimension is the SPAWNER's level (which the controller's tick loop uses to
        // resolve where to tick the run); it may differ from the controller's dimension.
        RaidTierConfig resolvedTier = tierConfigs.getOrDefault(
            lobby.selectedTier(), RaidTierConfig.defaultFor(lobby.selectedTier()));
        RaidRun run = new RaidRun(
            lobby.lobbyId(),
            lobby.ownerName(),
            lobby.selectedTier(),
            resolvedTier,
            lobby.hardcoreEnabled(),
            instance.spawnerPos(),
            spawnerLevel.dimension(),
            serverLevel.getGameTime()
        );
        run.setRunModifiers(lobby.modifiers());
        run.rewardTable().take(activityId());
        net.ledok.arenas_ld.stats.RunStats startStats = runStats(run);
        if (!net.ledok.arenas_ld.util.RunRentals.beginRun(serverLevel.getServer(), startStats, this, lobby, players)) {
            // RunRentals told the party why; the status command still shows it.
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, Component.translatable("message.arenas_ld.start.refused.rental"));
            freeReservation(instance.key());
            startStats.discard(serverLevel.getServer());
            markDirtyAndSync();
            return false;
        }
        activeRuns.put(run.instanceKey(), run);
        net.ledok.arenas_ld.util.RunEffects.during(run.runModifiers(), () -> net.ledok.arenas_ld.stats.RunStats.during(startStats, () -> RaidRunLifecycle.startBattle(
            spawnerLevel,
            run,
            players,
            difficulty,
            lobby.hardcoreEnabled()
        )));
        if (run.bossUuid() == null && run.startButton() != net.ledok.arenas_ld.raid.run.RaidRun.START_WAITING) {
            activeRuns.remove(run.instanceKey());
            freeReservation(instance.key());
            net.ledok.arenas_ld.util.RunRentals.cancelRun(serverLevel.getServer(), startStats);
            startStats.discard(serverLevel.getServer());
            Component noBoss = Component.translatableWithFallback("message.arenas_ld.raid.invalid_boss", "The raid boss could not spawn.");
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, noBoss);
            notifyLobbyMembers(lobby, noBoss);
            markDirtyAndSync();
            return false;
        }

        for (ServerPlayer p : players) {
            BusyStateCompat.setBusy(p.getUUID(), BUSY_REASON);
        }

        Lobby running = lobby.withStatus(net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN);
        replaceLobby(running);
        // A member offline at launch is not in the run: they leave the lobby instead of being held in it until
        // the raid ends.
        for (UUID member : List.copyOf(running.members())) {
            if (!run.participants().containsKey(member)) {
                dropFromRunningLobby(run, member);
            }
        }

        // Close the controller screen for everyone who was in the lobby.
        net.ledok.arenas_ld.raid.packet.RaidCloseScreenPayload closePayload =
            new net.ledok.arenas_ld.raid.packet.RaidCloseScreenPayload(worldPosition);
        for (ServerPlayer p : players) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(p, closePayload);
        }

        adminSnapshotStale = true;
        markDirtyAndSync();
        return true;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Utilities
    // ─────────────────────────────────────────────────────────────────────────

    /*
     * Pending invites and join requests follow one rule on every controller (dungeon, raid, arena):
     * joining a lobby drops all of the player's invites and join requests here, since they are in a party now and
     * another owner accepting an old request would pull them out of it; leaving or being kicked drops only the
     * ones for that lobby, so an old invite can't walk a kicked player straight back in while invites from other
     * parties stay usable. Callers mark the controller dirty.
     */
    private void dropPendingOnJoin(UUID uuid) {
        pendingInvites.removeIf(invite -> invite.invitedUuid().equals(uuid));
        pendingJoinRequests.removeIf(req -> req.requesterUuid().equals(uuid));
    }

    private void dropPendingForLobby(UUID uuid, UUID lobbyId) {
        pendingInvites.removeIf(invite -> invite.lobbyId().equals(lobbyId) && invite.invitedUuid().equals(uuid));
        pendingJoinRequests.removeIf(req -> req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(uuid));
    }

    /**
     * The READY/FORMING badge after a member joins or goes, as the dungeon controller recomputes it: a newcomer
     * isn't ready yet, and the last unready member leaving makes the rest ready. Running and disbanded lobbies
     * keep their status. (Starting checks allReady() itself; this keeps what the lobby list shows true.)
     */
    private static Lobby withReadiness(Lobby lobby) {
        if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.DISBANDED) {
            return lobby;
        }
        return lobby.withStatus(lobby.allReady() ? net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.READY : net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.FORMING);
    }

    private void disbandLobby(Lobby lobby) {
        for (UUID memberUuid : lobby.members()) {
            offlineSinceTick.remove(memberUuid);
        }
        pendingInvites.removeIf(inv -> inv.lobbyId().equals(lobby.lobbyId()));
        pendingJoinRequests.removeIf(req -> req.lobbyId().equals(lobby.lobbyId()));
        queuedLobbyIds.remove(lobby.lobbyId());
        lobbies.remove(lobby);
        activeRuns.entrySet().removeIf(entry -> entry.getValue().lobbyId().equals(lobby.lobbyId()));
    }

    private @Nullable PendingInvite findInvite(UUID lobbyId, UUID invitedUuid) {
        for (PendingInvite inv : pendingInvites) {
            if (inv.lobbyId().equals(lobbyId) && inv.invitedUuid().equals(invitedUuid)) return inv;
        }
        return null;
    }

    private @Nullable PendingJoinRequest findJoinRequest(UUID lobbyId, UUID requesterUuid) {
        for (PendingJoinRequest req : pendingJoinRequests) {
            if (req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(requesterUuid)) return req;
        }
        return null;
    }

    private static Component formatDuration(int totalSeconds) {
        if (totalSeconds <= 0) {
            return Component.translatableWithFallback("message.arenas_ld.duration.soon", "soon");
        }
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;
        return minutes > 0
            ? Component.translatableWithFallback("message.arenas_ld.duration.minutes", "%s m %s s", minutes, seconds)
            : Component.translatableWithFallback("message.arenas_ld.duration.seconds", "%s s", seconds);
    }

    private List<ServerPlayer> resolveOnlinePlayers(Lobby lobby, net.minecraft.server.MinecraftServer server) {
        List<ServerPlayer> players = new ArrayList<>();
        for (UUID memberUuid : lobby.members()) {
            ServerPlayer p = server.getPlayerList().getPlayer(memberUuid);
            if (p != null) players.add(p);
        }
        return players;
    }

    public void notifyLobbyMembers(Lobby lobby, Component message) {
        if (!(level instanceof ServerLevel sl)) return;
        for (UUID memberUuid : lobby.members()) {
            ServerPlayer p = sl.getServer().getPlayerList().getPlayer(memberUuid);
            if (p != null) p.sendSystemMessage(message);
        }
    }

    /**
     * {@link #notifyLobbyMembers(Lobby, Component)} plus the same line in the footer of the members' open lobby screen
     * (4.47.0): a Start or Ready that didn't go through says why where it was clicked, not only in chat.
     */
    public void notifyLobbyMembers(Lobby lobby, Component message, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity severity) {
        notifyLobbyMembers(lobby, message);
        if (level instanceof ServerLevel sl) {
            net.ledok.arenas_ld.packet.LobbyNoticePayload.toMembers(sl.getServer(), lobby, message, severity);
        }
    }

    private void markDirtyAndSync() {
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  NBT persistence
    // ─────────────────────────────────────────────────────────────────────────

    /** This controller's own breakable blocks list (see {@link net.ledok.arenas_ld.util.RunBlockBreaking}). */
    @Override
    public net.ledok.arenas_ld.util.BreakableBlocks getBreakableBlocks() {
        return breakableBlocks;
    }

    @Override
    public void setBreakableBlocks(net.ledok.arenas_ld.util.BreakableBlocks blocks) {
        breakableBlocks = blocks == null ? net.ledok.arenas_ld.util.BreakableBlocks.DEFAULT : blocks;
        setChanged();
    }

    /** Rental mode and base loot rolls (see {@link net.ledok.arenas_ld.util.RunSettings}). */
    @Override
    public net.ledok.arenas_ld.util.RunSettings getRunSettings() {
        return runSettings;
    }

    @Override
    public void setRunSettings(net.ledok.arenas_ld.util.RunSettings settings) {
        runSettings = settings == null ? net.ledok.arenas_ld.util.RunSettings.DEFAULT : settings;
        setChanged();
    }


    /**
     * The State keys holding live run data rather than settings: while a failed save is kept (BrokenSave) these are
     * still saved from memory, so a run that ended isn't restored at the next boot and one started since isn't lost.
     * An instance entry's status and cooldown are runtime too (INSTANCE_RUNTIME).
     */
    private static final List<String> RUNTIME_STATE_KEYS = List.of("lobbies", "queuedLobbyIds", "pendingInvites", "pendingJoinRequests",
        "leaderboards", "pendingInstanceRemovals", "activeRuns", "pendingRemovalKeys");
    private static final java.util.function.BiConsumer<CompoundTag, CompoundTag> INSTANCE_RUNTIME =
        net.ledok.arenas_ld.util.BrokenSave.liveListFields("instances", List.of("spawnerPos", "dimension"),
            List.of("status", "cooldownTicksRemaining"),
            Map.of("status", net.minecraft.nbt.StringTag.valueOf(InstanceStatus.FREE.name()),
                "cooldownTicksRemaining", net.minecraft.nbt.IntTag.valueOf(0)));

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.saveAdditional(nbt, registryLookup);
        breakableBlocks.save(nbt);
        runSettings.save(nbt);

        List<InstanceEntry> instanceEntries = instanceEntries();

        List<InstanceRunEntry> runEntries = new ArrayList<>(activeRuns.size());
        for (RaidRun run : activeRuns.values()) {
            runEntries.add(new InstanceRunEntry(run.spawnerPos(), run));
        }

        State state = new State(
            new LifecycleTimings(disconnectGraceTicks, lobbyOfflineTimeoutTicks, respawnTimeTicks, deathTimePenaltyTicks),
            maxPartySize,
            inviteExpiryTicks,
            cooldownTicks,
            closeTimerSeconds,
            instanceEntries,
            new ArrayList<>(lobbies),
            new ArrayList<>(queuedLobbyIds),
            new ArrayList<>(pendingInvites),
            new ArrayList<>(pendingJoinRequests),
            new EnumMap<>(leaderboards),
            new EnumMap<>(tierConfigs),
            pendingInstanceRemovals.stream().map(net.ledok.arenas_ld.activity.InstanceKey::pos).toList(), // read by versions before keys
            runEntries,
            new ArrayList<>(pendingInstanceRemovals)
        );

        java.util.Optional<Tag> encoded = State.CODEC.encodeStart(NbtOps.INSTANCE, state)
            .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to save RaidController at {}: {}", worldPosition, err));
        // A save that failed to load keeps its settings; the runs, lobbies and instance states are saved from memory.
        if (!brokenSave.writeTo(nbt, "State", encoded, RUNTIME_STATE_KEYS, INSTANCE_RUNTIME)) {
            encoded.ifPresent(tag -> nbt.put("State", tag));
        }
        nbt.putString("RaidName", raidName);
        if (activityId != null) {
            nbt.putString("ActivityId", activityId.toString());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.loadAdditional(nbt, registryLookup);
        // The id first: the in-place reload below asks whether this is a pasted copy, which goes by the id.
        raidName = nbt.getString("RaidName");
        activityId = nbt.contains("ActivityId") ? ResourceLocation.tryParse(nbt.getString("ActivityId")) : null;
        loadedWithoutId = activityId == null;
        settingsLoadFailed = false;
        brokenSave.clear();
        breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.load(nbt);
        runSettings = net.ledok.arenas_ld.util.RunSettings.load(nbt);

        if (nbt.contains("State", Tag.TAG_COMPOUND)) {
            State.CODEC.parse(NbtOps.INSTANCE, nbt.get("State"))
                .resultOrPartial(err -> {
                    settingsLoadFailed = true;
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load RaidController at {}: {}", worldPosition, err);
                })
                .ifPresent(state -> {
                    brokenSave.markApplied();
                    disconnectGraceTicks = state.lifecycle().disconnectGraceTicks();
                    lobbyOfflineTimeoutTicks = state.lifecycle().lobbyOfflineTimeoutTicks();
                    respawnTimeTicks = state.lifecycle().respawnTimeTicks();
                    deathTimePenaltyTicks = state.lifecycle().deathTimePenaltyTicks();
                    maxPartySize = state.maxPartySize();
                    inviteExpiryTicks = state.inviteExpiryTicks();
                    cooldownTicks = state.cooldownTicks();
                    closeTimerSeconds = state.closeTimerSeconds();

                    instances.clear();
                    for (InstanceEntry ie : state.instances()) {
                        ResourceKey<Level> dim = parseDimension(ie.dimension());
                        InstanceStatus status;
                        try { status = InstanceStatus.valueOf(ie.status()); } catch (Exception e) { status = InstanceStatus.FREE; }
                        instances.add(new RaidInstanceState(ie.spawnerPos(), dim, status, ie.cooldownTicksRemaining()));
                    }

                    lobbies.clear();
                    lobbies.addAll(state.lobbies());

                    queuedLobbyIds.clear();
                    queuedLobbyIds.addAll(state.queuedLobbyIds());

                    pendingInvites.clear();
                    pendingInvites.addAll(state.pendingInvites());

                    pendingJoinRequests.clear();
                    pendingJoinRequests.addAll(state.pendingJoinRequests());

                    leaderboards.clear();
                    for (Map.Entry<DifficultyTier, List<LeaderboardEntry>> entry : state.leaderboards().entrySet()) {
                        leaderboards.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                    }
                    // Ensure all tiers exist
                    for (DifficultyTier tier : DifficultyTier.values()) {
                        leaderboards.putIfAbsent(tier, new ArrayList<>());
                    }

                    tierConfigs.clear();
                    tierConfigs.putAll(state.tierConfigs());
                    for (DifficultyTier tier : DifficultyTier.values()) {
                        tierConfigs.putIfAbsent(tier, RaidTierConfig.defaultFor(tier));
                    }

                    pendingInstanceRemovals.clear();
                    if (!state.pendingRemovalKeys().isEmpty()) {
                        pendingInstanceRemovals.addAll(state.pendingRemovalKeys());
                    } else {
                        // Saved by position only (before dimension-aware keys): the running
                        // instance(s) at that position.
                        for (BlockPos pos : state.pendingInstanceRemovals()) {
                            for (RaidInstanceState inst : instances) {
                                if (inst.spawnerPos().equals(pos)) pendingInstanceRemovals.add(inst.key());
                            }
                        }
                    }
                    // Before 4.9.0 a pending removal never ran: drop the flags left on instances
                    // that aren't running, rather than unlinking them out of the blue at some later run's end.
                    pendingInstanceRemovals.removeIf(key -> instances.stream()
                        .noneMatch(inst -> inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING));

                    activeRuns.clear();
                    for (InstanceRunEntry ire : state.activeRuns()) {
                        activeRuns.put(ire.run().instanceKey(), ire.run());
                    }
                    // A reload in place (level already set); a no-op at world boot, setLevel indexes then.
                    // Not for a pasted copy of a live controller (see setLevel).
                    if (!net.ledok.arenas_ld.activity.ActivityRegistry.isUnclaimedCopy(this)) {
                        net.ledok.arenas_ld.util.RunIndex.indexRuns(this);
                    }
                });
        }
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
        // Allowlist (ControllerSyncTag): clients get the instance list; runs, lobbies, invites, tier configs and
        // leaderboards stay on the server. The knobs go as their defaults, which the codec leaves out of the tag.
        State clientState = new State(
            LifecycleTimings.DEFAULT, DEFAULT_MAX_PARTY_SIZE, DEFAULT_INVITE_EXPIRY_TICKS, DEFAULT_COOLDOWN_TICKS,
            DEFAULT_CLOSE_TIMER_SECONDS, instanceEntries(), List.of(), List.of(), List.of(), List.of(), Map.of(),
            Map.of(), List.of(), List.of(), List.of());
        return net.ledok.arenas_ld.util.ControllerSyncTag.build(State.CODEC, clientState, "RaidName", raidName,
            activityId, worldPosition);
    }

    private List<InstanceEntry> instanceEntries() {
        List<InstanceEntry> entries = new ArrayList<>(instances.size());
        for (RaidInstanceState inst : instances) {
            entries.add(new InstanceEntry(
                inst.spawnerPos(),
                inst.dimension().location().toString(),
                inst.status().name(),
                inst.cooldownTicksRemaining()
            ));
        }
        return entries;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Screen factory
    // ─────────────────────────────────────────────────────────────────────────

    @Override
    public Component getDisplayName() {
        return Component.translatable("container.arenas_ld.raid_controller");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new RaidControllerScreenHandler(syncId, playerInventory, this);
    }

    @Override
    public RaidControllerData getScreenOpeningData(ServerPlayer player) {
        // 4.49.0: the viewer's XP level window per tier, for the lobby's difficulty card.
        net.ledok.arenas_ld.packet.XpWindowPayload.send(player, worldPosition, "raid",
            ordinal -> getTierConfig(DifficultyTier.values()[ordinal]).effectiveRunLevel());
        return buildDataFor(player);
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, RaidControllerData> openingDataCodec() {
        return RaidControllerData.STREAM_CODEC;
    }

    private RaidControllerData buildDataFor(ServerPlayer player) {
        UUID uuid = player.getUUID();

        // Visible lobbies: PUBLIC + FRIENDS (the owner's friends only) that are not IN_RUN or DISBANDED
        List<Lobby> visible = new ArrayList<>();
        for (Lobby lobby : lobbies) {
            if (lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.IN_RUN || lobby.status() == net.ledok.arenas_ld.dungeon.lobby.LobbyStatus.DISBANDED) continue;
            if (lobby.visibility() == net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility.PRIVATE) continue;
            if (lobby.visibility() == net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility.FRIENDS
                && !net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(player, lobby, pendingInvites)) continue;
            visible.add(lobby);
        }

        // Own lobby
        Optional<Lobby> ownLobby = Optional.ofNullable(getLobbyByMember(uuid));

        // My invites
        List<PendingInvite> myInvites = new ArrayList<>();
        for (PendingInvite inv : pendingInvites) {
            if (inv.invitedUuid().equals(uuid)) myInvites.add(inv);
        }

        // My join requests: requests I sent + requests to lobbies I own
        List<PendingJoinRequest> myJoinRequests = new ArrayList<>();
        for (PendingJoinRequest req : pendingJoinRequests) {
            if (req.requesterUuid().equals(uuid)) {
                myJoinRequests.add(req);
            } else {
                Lobby lobby = getLobbyById(req.lobbyId());
                if (lobby != null && lobby.isOwner(uuid)) {
                    myJoinRequests.add(req);
                }
            }
        }

        // Instances as flat data records
        List<RaidControllerData.RaidInstanceState> instanceData = new ArrayList<>();
        for (RaidInstanceState inst : instances) {
            instanceData.add(new RaidControllerData.RaidInstanceState(
                inst.spawnerPos(),
                inst.dimension().location().toString(),
                inst.status(),
                inst.cooldownTicksRemaining()
            ));
        }

        // Queue position (-1 = not in queue)
        int queuePosition = -1;
        if (ownLobby.isPresent()) {
            int idx = queuedLobbyIds.indexOf(ownLobby.get().lobbyId());
            if (idx >= 0) queuePosition = idx + 1; // 1-based
        }

        // Busy players (online only)
        Set<UUID> busyPlayers = new HashSet<>();
        if (level instanceof ServerLevel sl) {
            for (ServerPlayer online : sl.getServer().getPlayerList().getPlayers()) {
                if (BusyStateCompat.isBusy(online.getUUID())
                    && net.ledok.arenas_ld.util.InviteCandidates.visibleTo(player, online)) {
                    busyPlayers.add(online.getUUID());
                }
            }
        }

        // Top 10 per tier
        Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards = new EnumMap<>(DifficultyTier.class);
        for (DifficultyTier tier : DifficultyTier.values()) {
            List<LeaderboardEntry> entries = new ArrayList<>(leaderboards.getOrDefault(tier, List.of()));
            entries.sort(Comparator.comparingInt(LeaderboardEntry::timeSeconds));
            if (entries.size() > MAX_LEADERBOARD_ENTRIES) entries = entries.subList(0, MAX_LEADERBOARD_ENTRIES);
            topLeaderboards.put(tier, entries);
        }

        long serverTick = level != null ? level.getGameTime() : 0L;

        Set<DifficultyTier> enabledTiers = new HashSet<>();
        for (DifficultyTier tier : DifficultyTier.values()) {
            if (isTierEnabled(tier)) {
                enabledTiers.add(tier);
            }
        }

        // Only the summary goes out, not the tier config: that holds the reward commands, which players need not see.
        Map<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> tierSummaries = new EnumMap<>(DifficultyTier.class);
        for (DifficultyTier tier : DifficultyTier.values()) {
            tierSummaries.put(tier, net.ledok.arenas_ld.activity.TierSummary.of(getTierConfig(tier)));
        }

        java.util.Map<DifficultyTier, Component> locks = lockWatch.locksFor(player, this);
        return new RaidControllerData(
            worldPosition,
            visible,
            ownLobby,
            myInvites,
            myJoinRequests,
            instanceData,
            queuePosition,
            getEstimatedWaitSeconds(),
            getMaxPartySize(),
            getRespawnTimeTicks(),
            serverTick,
            busyPlayers,
            topLeaderboards,
            enabledTiers,
            locks,
            net.ledok.arenas_ld.activity.EntryGates.metRequirements(player, this, locks),
            net.ledok.arenas_ld.rewards.RewardModifiers.lobbyLine(activityId, ownLobby.map(Lobby::modifiers).orElse(java.util.Set.of())),
            net.ledok.arenas_ld.rewards.RunModifierOption.forType("raid"),
            runSettings,
            tierSummaries
        );
    }

    /** Build the admin-screen snapshot. Includes everything needed by RaidControllerAdminScreen. */
    public net.ledok.arenas_ld.raid.screen.RaidControllerAdminData buildAdminData() {
        List<net.ledok.arenas_ld.raid.screen.RaidControllerAdminData.InstanceEntry> instanceEntries = new ArrayList<>();
        for (RaidInstanceState inst : instances) {
            instanceEntries.add(new net.ledok.arenas_ld.raid.screen.RaidControllerAdminData.InstanceEntry(
                inst.spawnerPos(),
                inst.dimension().location().toString(),
                inst.status(),
                inst.cooldownTicksRemaining()
            ));
        }

        // Running instances: spawnerPos → (tier, ownerName).
        Map<BlockPos, net.ledok.arenas_ld.raid.screen.RaidControllerAdminData.InstanceRun> running = new HashMap<>();
        for (Map.Entry<net.ledok.arenas_ld.activity.InstanceKey, RaidRun> entry : activeRuns.entrySet()) {
            RaidRun run = entry.getValue();
            Lobby lobby = getLobbyById(run.lobbyId());
            String owner = lobby != null ? lobby.ownerName() : run.ownerName();
            running.put(entry.getKey().pos(), new net.ledok.arenas_ld.raid.screen.RaidControllerAdminData.InstanceRun(run.tier(), owner == null ? "" : owner));
        }

        List<String> knownLootTableIds = new ArrayList<>();
        if (level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            net.minecraft.server.MinecraftServer server = serverLevel.getServer();
            if (server != null) {
                try {
                    server.reloadableRegistries().lookup()
                        .lookup(Registries.LOOT_TABLE)
                        .ifPresent(getter -> {
                            if (getter instanceof net.minecraft.core.HolderLookup.RegistryLookup<?> reg) {
                                reg.listElementIds().forEach(key -> knownLootTableIds.add(key.location().toString()));
                            }
                        });
                } catch (Exception ignored) {}
                knownLootTableIds.sort(null);
            }
        }

        return new net.ledok.arenas_ld.raid.screen.RaidControllerAdminData(
            worldPosition,
            level != null ? level.dimension() : Level.OVERWORLD,
            instanceEntries,
            pendingInstanceRemovals.stream().map(net.ledok.arenas_ld.activity.InstanceKey::pos).collect(java.util.stream.Collectors.toCollection(HashSet::new)),
            cooldownTicks,
            closeTimerSeconds,
            getMaxPartySize(),
            getRespawnTimeTicks(),
            inviteExpiryTicks,
            deathTimePenaltyTicks,
            raidName,
            new EnumMap<>(tierConfigs),
            running,
            knownLootTableIds,
            activityId == null ? "" : activityId.toString(),
            net.ledok.arenas_ld.activity.AdminScreens.lastEditor(this),
            breakableBlocks,
            runSettings
        );
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private static ResourceKey<Level> parseDimension(String id) {
        if (id == null || id.isBlank()) return Level.OVERWORLD;
        try {
            return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(id));
        } catch (Exception e) {
            return Level.OVERWORLD;
        }
    }
    @Override
    public boolean createLobbyFor(ServerPlayer player) {
        return createLobby(player);
    }

    @Override
    public @org.jetbrains.annotations.Nullable Component applyLobbySettings(ServerPlayer owner,
            @org.jetbrains.annotations.Nullable DifficultyTier tier, java.util.Set<String> modifiers,
            net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility visibility, int minLevel) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null) {
            return Component.translatable("message.arenas_ld.lobby.settings.no_lobby");
        }
        Component problem = net.ledok.arenas_ld.activity.LobbySettingsApply.problem(owner, this, lobby, tier, modifiers);
        if (problem != null) {
            return problem;
        }
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(owner.server, lobby,
            net.ledok.arenas_ld.activity.LobbySettingsApply.build(lobby, tier, modifiers, visibility, minLevel)));
        markDirtyAndSync();
        return null;
    }

    @Override
    public int runLevel(@org.jetbrains.annotations.Nullable DifficultyTier tier) {
        var config = tier == null ? null : tierConfigs.get(tier);
        return config == null ? -1 : config.effectiveRunLevel();
    }

    @Override
    public List<String> rewardLootTables(@org.jetbrains.annotations.Nullable DifficultyTier tier) {
        List<String> out = new ArrayList<>();
        // The activity's data-driven reward table (4.47.0) pays too, and may replace a tier's own table.
        var table = net.ledok.arenas_ld.rewards.RewardTables.forActivity(activityId());
        for (var entry : tierConfigs.entrySet()) {
            if (tier != null && entry.getKey() != tier) {
                continue;
            }
            boolean replaced = table != null && table.replacesTierLoot(entry.getKey());
            if (!replaced && !entry.getValue().perPlayerLootTable().isBlank()) {
                out.add(entry.getValue().perPlayerLootTable());
            }
            // Loot handed out by the tier's reward commands ("loot give @p loot <table>") counts too.
            out.addAll(net.ledok.arenas_ld.activity.LootPreview.tablesInCommands(entry.getValue().rewardCommands()));
        }
        if (table != null) {
            for (String id : table.lootTables(tier)) {
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    @Override
    public java.util.List<PendingInvite> pendingInvites() {
        return Collections.unmodifiableList(pendingInvites);
    }
}
