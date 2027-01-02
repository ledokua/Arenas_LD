package net.ledok.arenas_ld.arena.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.AdminScreens;
import net.ledok.arenas_ld.activity.LobbyScreens;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.packet.ArenaControllerAdminSnapshotPayload;
import net.ledok.arenas_ld.arena.packet.ArenaControllerSnapshotPayload;
import net.ledok.arenas_ld.arena.run.ArenaPhase;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.arena.screen.ArenaControllerAdminData;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyStatus;
import net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.ledok.arenas_ld.util.InstanceStatus;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

/**
 * Controller for the wave-survival arena. Mirrors
 * {@link net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity}: owns the lobby model,
 * the pool of arena instances, the launch queue, and the in-progress {@link ArenaRun}s it drives
 * through {@link ArenaRunLifecycle}. Unlike the raid/dungeon controllers there are no difficulty
 * tiers — difficulty comes from per-wave scaling. Adds a {@code maxWave} ceiling and a configurable
 * non-linear reward curve used by the end-of-run summary.
 */
public class ArenaControllerBlockEntity extends BlockEntity
    implements ExtendedMenuProvider<net.ledok.arenas_ld.arena.screen.ArenaControllerData>,
    net.ledok.arenas_ld.activity.ActivityHost, net.ledok.arenas_ld.util.BreakableBlocks.Holder,
    net.ledok.arenas_ld.util.BrokenSave.Holder {

    public record ControllerKey(BlockPos pos, ResourceKey<Level> dimension) {}

    public record ArenaInstanceState(BlockPos spawnerPos, ResourceKey<Level> dimension,
                                     InstanceStatus status, int cooldownTicksRemaining) {
        public net.ledok.arenas_ld.activity.InstanceKey key() { return new net.ledok.arenas_ld.activity.InstanceKey(dimension, spawnerPos); }

        public ArenaInstanceState withStatus(InstanceStatus s, int cd) {
            return new ArenaInstanceState(spawnerPos, dimension, s, cd);
        }
    }

    private static final String BUSY_REASON = "arenas_ld:arena";
    private static final int DEFAULT_RESPAWN_TIME_TICKS = 6000;
    private static final int DEFAULT_MAX_PARTY_SIZE = 10;
    private static final int DEFAULT_INVITE_EXPIRY_TICKS = 30 * 20;
    private static final int DEFAULT_COOLDOWN_TICKS = 5 * 60 * 20;
    private static final int DEFAULT_CLOSE_TIMER_SECONDS = 30;
    private static final int DEFAULT_DEATH_TIME_PENALTY_TICKS = 10 * 20;
    private static final int DEFAULT_DISCONNECT_GRACE_TICKS = 5 * 60 * 20;
    private static final int DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS = 5 * 60 * 20;
    private static final int DEFAULT_MAX_WAVE = -1;
    private static final double DEFAULT_CURRENCY_BASE = 1.0;
    private static final double DEFAULT_CURRENCY_EXP = 1.5;
    private static final double DEFAULT_XP_BASE = 1.0;
    private static final double DEFAULT_XP_EXP = 1.5;
    private static final int MAX_LEADERBOARD_ENTRIES = 10;
    /** Fraction of base HP added per player beyond the first (0 = disabled). Was a hardcoded 0.10. */
    private static final double DEFAULT_HP_SCALE_PER_PLAYER = 0.10;
    /** Fraction of (party-scaled) base HP added per wave beyond the first (0 = disabled). */
    private static final double DEFAULT_HP_SCALE_PER_WAVE = 0.0;

    private static final Set<ControllerKey> CONTROLLERS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public static Set<ControllerKey> getControllers() {
        return CONTROLLERS;
    }

    // ── State ──────────────────────────────────────────────────────────────
    private final List<ArenaInstanceState> instances = new ArrayList<>();
    private final List<Lobby> lobbies = new ArrayList<>();
    private final List<UUID> queuedLobbyIds = new ArrayList<>();
    private final List<PendingInvite> pendingInvites = new ArrayList<>();
    private final List<PendingJoinRequest> pendingJoinRequests = new ArrayList<>();
    private final Map<net.ledok.arenas_ld.activity.InstanceKey, ArenaRun> activeRuns = new HashMap<>();
    private final Map<UUID, Long> offlineSinceTick = new HashMap<>();
    /** Single leaderboard keyed by deepest wave reached (higher is better). */
    private final List<LeaderboardEntry> leaderboard = new ArrayList<>();
    private final Set<net.ledok.arenas_ld.activity.InstanceKey> pendingInstanceRemovals = new HashSet<>();

    private int respawnTimeTicks = DEFAULT_RESPAWN_TIME_TICKS;
    private int maxPartySize = DEFAULT_MAX_PARTY_SIZE;
    private int inviteExpiryTicks = DEFAULT_INVITE_EXPIRY_TICKS;
    private int cooldownTicks = DEFAULT_COOLDOWN_TICKS;
    private int closeTimerSeconds = DEFAULT_CLOSE_TIMER_SECONDS;
    private int deathTimePenaltyTicks = DEFAULT_DEATH_TIME_PENALTY_TICKS;
    private int disconnectGraceTicks = DEFAULT_DISCONNECT_GRACE_TICKS;
    private int lobbyOfflineTimeoutTicks = DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS;
    private int maxWave = DEFAULT_MAX_WAVE;
    private double rewardCurrencyBase = DEFAULT_CURRENCY_BASE;
    private double rewardCurrencyExp = DEFAULT_CURRENCY_EXP;
    private double rewardXpBase = DEFAULT_XP_BASE;
    private double rewardXpExp = DEFAULT_XP_EXP;
    private double hpScalePerPlayer = DEFAULT_HP_SCALE_PER_PLAYER;
    private double hpScalePerWave = DEFAULT_HP_SCALE_PER_WAVE;

    private transient boolean chunkForceLoaded = false;
    /** Audit L22: when this controller's chunk is marked unsaved for its runs. */
    private final transient net.ledok.arenas_ld.util.RunSaveCadence saveCadence = new net.ledok.arenas_ld.util.RunSaveCadence();

    /** Display name for the hub and chat (arenas had none before the API). */
    private String arenaName = "";
    /** Stable API id (e.g. {@code arenas_ld:colosseum}); assigned on the first server tick when missing. */
    private @Nullable ResourceLocation activityId;
    /** Whether this controller registered with the activity index this session. Transient. */
    private transient boolean activityAttached = false;
    /** Loaded from a save without an activity id (pre-API controller). Transient. */
    private transient boolean loadedWithoutId = false;
    /** The saved State failed to parse at the last load: settings snapshots skip it (see SettingsSnapshots). */
    private transient boolean settingsLoadFailed = false;
    /** The State tag that failed to parse at the last load, written back unchanged until dealt with (see BrokenSave). */
    private final transient net.ledok.arenas_ld.util.BrokenSave brokenSave = new net.ledok.arenas_ld.util.BrokenSave();
    /** State changed since the open lobby and admin screens last got a snapshot. Transient. */
    private transient boolean viewersDirty = false;
    private transient long lastViewerPushTick = -1000L;
    /** Minimum ticks between snapshot pushes (instance cooldowns change every tick). */
    private static final int VIEWER_PUSH_INTERVAL_TICKS = 4;

    public ArenaControllerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.ARENA_CONTROLLER_BLOCK_ENTITY, pos, state);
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
        for (ArenaRun run : new java.util.ArrayList<>(activeRuns.values())) {
            int calls = 0;
            // First call: a running run is lost (or won/lost already and closing); second: closed.
            while (activeRuns.get(run.instanceKey()) == run && calls++ < 2) {
                net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.forceEnd(own, this, run);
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

    // ── Tick ──────────────────────────────────────────────────────────────
    public static void tick(Level level, BlockPos pos, BlockState state, ArenaControllerBlockEntity be) {
        if (level.isClientSide || !(level instanceof ServerLevel serverLevel)) return;
        be.ensureChunkForceLoaded(serverLevel);
        if (!be.activityAttached) {
            be.activityAttached = true;
            net.ledok.arenas_ld.activity.ActivityRegistry.attach(be);
        }
        be.tickCooldowns(serverLevel);
        be.tickLobbies(serverLevel);
        be.tickActiveRuns(serverLevel);
        be.reconcileInstances(serverLevel);
        if (!be.queuedLobbyIds.isEmpty() && serverLevel.getGameTime() % 20 == 0) be.promoteNextQueuedLobby();
        if (serverLevel.getGameTime() % 20 == 0) be.tickQueueDiagnostics(serverLevel);
        be.pushViewersIfDirty(serverLevel);
    }

    /**
     * Sends the snapshots to open lobby and admin screens, at most every few ticks. Covers run
     * starts and ends and instance cooldowns (dirty once a second while one counts down).
     */
    private void pushViewersIfDirty(ServerLevel serverLevel) {
        long now = serverLevel.getGameTime();
        if (!viewersDirty || now - lastViewerPushTick < VIEWER_PUSH_INTERVAL_TICKS) return;
        pushViewers();
    }

    /** Sends both snapshots now: each lobby viewer their own view, every admin viewer the same one. */
    private void pushViewers() {
        viewersDirty = false;
        if (level != null) lastViewerPushTick = level.getGameTime();
        for (ServerPlayer viewer : LobbyScreens.viewers(this)) {
            ArenasNetwork.sendToPlayer(viewer, new ArenaControllerSnapshotPayload(getScreenOpeningData(viewer)));
        }
        sendAdminSnapshot();
    }

    /** Sends the admin snapshot to the ops whose admin screen shows this controller; built only if there is one. */
    public void sendAdminSnapshot() {
        List<ServerPlayer> viewers = AdminScreens.viewers(this);
        if (viewers.isEmpty()) return;
        ArenaControllerAdminSnapshotPayload payload = new ArenaControllerAdminSnapshotPayload(buildAdminData());
        for (ServerPlayer viewer : viewers) {
            ArenasNetwork.sendToPlayer(viewer, payload);
        }
    }

    private void ensureChunkForceLoaded(ServerLevel serverLevel) {
        if (chunkForceLoaded) return;
        net.ledok.arenas_ld.util.ControllerChunks.hold(serverLevel, worldPosition);
        chunkForceLoaded = true;
    }

    private void tickActiveRuns(ServerLevel controllerLevel) {
        if (activeRuns.isEmpty()) return;
        MinecraftServer server = controllerLevel.getServer();
        for (ArenaRun run : new ArrayList<>(activeRuns.values())) {
            ServerLevel spawnerLevel = server.getLevel(run.spawnerDimension());
            if (spawnerLevel == null) continue;
            // 4.60.4 (audit H2): a failing tick is logged and, if it keeps failing, the run is ended, instead of
            // crashing the server (and again after every restart).
            net.ledok.arenas_ld.util.RunTickGuard.tick("arena", run, run.spawnerPos().toShortString() + " in "
                + run.spawnerDimension().location(), () -> {
                // The run's picked modifiers: mobs spawned this tick get them, its players keep them.
                net.ledok.arenas_ld.util.RunEffects.refresh(spawnerLevel.getServer(), run.runModifiers(), run.participants());
                net.ledok.arenas_ld.util.RunEffects.during(run.runModifiers(), () -> ArenaRunLifecycle.tick(spawnerLevel, this, run));
            }, () -> {
                if (activeRuns.get(run.instanceKey()) == run) {
                    ArenaRunLifecycle.forceEnd(controllerLevel, this, run);
                }
            });
        }
        // Run state (timers, phases, participants, return points) changes every tick, yet nothing
        // else marks this chunk unsaved; without this, a restart can bring back stale run state
        // (a player who left listed as ACTIVE, a finished run as RUNNING). Audit L22: marked when that
        // state changes or once a minute (not every tick: each save serializes the runs' stats), and
        // saved at once when a run ends (L17: a crash must not replay the payout); see RunSaveCadence.
        saveCadence.afterTick(controllerLevel, worldPosition, saveSignature());
    }

    /** What a restart must keep of the runs (audit L22, {@link net.ledok.arenas_ld.util.RunSaveCadence}). */
    private net.ledok.arenas_ld.util.RunSaveCadence.Signature saveSignature() {
        var signature = new net.ledok.arenas_ld.util.RunSaveCadence.Signature();
        for (ArenaRun run : activeRuns.values()) {
            signature.run(run.phase(), run.outcome(), run.outcome() != net.ledok.arenas_ld.arena.run.ArenaOutcome.IN_PROGRESS,
                run.participants(), run.downedPlayers(), run.disconnectedAt(), run.currentWave());
        }
        return signature;
    }

    private net.ledok.arenas_ld.util.BreakableBlocks breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.DEFAULT;

    @Override
    public net.ledok.arenas_ld.util.BreakableBlocks getBreakableBlocks() { return breakableBlocks; }

    @Override
    public void setBreakableBlocks(net.ledok.arenas_ld.util.BreakableBlocks blocks) {
        breakableBlocks = blocks;
        markDirtyAndSync();
    }

    // ── Accessors ──────────────────────────────────────────────────────────
    public List<ArenaInstanceState> getInstances() { return Collections.unmodifiableList(instances); }
    public List<Lobby> getLobbies() { return Collections.unmodifiableList(lobbies); }
    public List<UUID> getQueuedLobbyIds() { return Collections.unmodifiableList(queuedLobbyIds); }
    public List<PendingInvite> getPendingInvites() { return Collections.unmodifiableList(pendingInvites); }
    public List<PendingJoinRequest> getPendingJoinRequests() { return Collections.unmodifiableList(pendingJoinRequests); }
    /** In-progress runs, keyed by instance (spawner dimension and position). */
    public Map<net.ledok.arenas_ld.activity.InstanceKey, ArenaRun> getActiveRuns() { return Collections.unmodifiableMap(activeRuns); }
    public Set<net.ledok.arenas_ld.activity.InstanceKey> getPendingInstanceRemovals() { return Collections.unmodifiableSet(pendingInstanceRemovals); }
    public List<LeaderboardEntry> getLeaderboard() { return Collections.unmodifiableList(leaderboard); }

    public int getRespawnTimeTicks() { return Math.max(0, respawnTimeTicks); }
    public void setRespawnTimeTicks(int t) { this.respawnTimeTicks = Math.max(0, t); markDirtyAndSync(); }
    public int getMaxPartySize() { return Math.max(1, Math.min(20, maxPartySize)); }
    public void setMaxPartySize(int s) { this.maxPartySize = Math.max(1, Math.min(20, s)); markDirtyAndSync(); }
    public int getInviteExpiryTicks() { return inviteExpiryTicks; }
    public boolean setInviteExpiryTicks(int t) { if (t <= 0) return false; inviteExpiryTicks = t; markDirtyAndSync(); return true; }
    public int getCooldownTicks() { return cooldownTicks; }
    public boolean setCooldownTicks(int t) { if (t < 0) return false; cooldownTicks = t; markDirtyAndSync(); return true; }
    public int getCloseTimerSeconds() { return closeTimerSeconds; }
    public boolean setCloseTimerSeconds(int s) { if (s <= 0) return false; closeTimerSeconds = s; markDirtyAndSync(); return true; }
    public int getDeathTimePenaltyTicks() { return deathTimePenaltyTicks; }
    public boolean setDeathTimePenaltyTicks(int t) { if (t < 0) return false; deathTimePenaltyTicks = t; markDirtyAndSync(); return true; }
    public int getDisconnectGraceTicks() { return disconnectGraceTicks; }
    public boolean setDisconnectGraceTicks(int t) { if (t < 0) return false; disconnectGraceTicks = t; markDirtyAndSync(); return true; }
    public int getLobbyOfflineTimeoutTicks() { return lobbyOfflineTimeoutTicks; }
    public boolean setLobbyOfflineTimeoutTicks(int t) { if (t < 0) return false; lobbyOfflineTimeoutTicks = t; markDirtyAndSync(); return true; }
    public double getHpScalePerPlayer() { return hpScalePerPlayer; }
    /** Fraction of base HP added per player beyond the first (0 disables the scaling). */
    public boolean setHpScalePerPlayer(double scale) { if (scale < 0.0 || scale > 100.0) return false; hpScalePerPlayer = scale; markDirtyAndSync(); return true; }
    /** Mob HP multiplier for a party of the given size: {@code 1 + (players - 1) * scale}. */
    public double resolvePartyHealthMultiplier(int partySize) {
        return 1.0 + Math.max(0, partySize - 1) * hpScalePerPlayer;
    }
    public double getHpScalePerWave() { return hpScalePerWave; }
    /** Fraction of (party-scaled) base HP added per wave beyond the first (0 disables). */
    public boolean setHpScalePerWave(double scale) { if (scale < 0.0 || scale > 100.0) return false; hpScalePerWave = scale; markDirtyAndSync(); return true; }
    /** Mob HP multiplier for the given wave: {@code 1 + (wave - 1) * scale}. Applied on top of the party multiplier. */
    public double resolveWaveHealthMultiplier(int wave) {
        return 1.0 + Math.max(0, wave - 1) * hpScalePerWave;
    }
    /** Wave ceiling; {@code -1} = endless until wipe or wave-timer expiry. */
    public int getMaxWave() { return maxWave; }
    public void setMaxWave(int w) { this.maxWave = w < 0 ? -1 : w; markDirtyAndSync(); }

    public String getArenaName() { return arenaName; }
    public void setArenaName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() > 48) trimmed = trimmed.substring(0, 48);
        if (arenaName.equals(trimmed)) return;
        arenaName = trimmed;
        markDirtyAndSync();
        refreshActivity();
    }

    // ── Activity (public API) ──────────────────────────────────────────────
    @Override
    public net.ledok.arenas_ld.api.ArenasApi.ActivityType activityType() {
        return net.ledok.arenas_ld.api.ArenasApi.ActivityType.ARENA;
    }
    @Override public @Nullable ResourceLocation activityId() { return activityId; }
    @Override public boolean loadedWithoutId() { return loadedWithoutId; }
    @Override public boolean settingsLoadFailed() { return settingsLoadFailed; }
    @Override public void clearSettingsLoadFailed() {
        settingsLoadFailed = false;
        brokenSave.clear(); // what it holds now is the truth: save it from here on
    }
    @Override public void storeActivityId(ResourceLocation id) { activityId = id; markDirtyAndSync(); }
    @Override public String activityName() { return arenaName; }
    @Override public void setActivityName(String name) { setArenaName(name); }
    @Override
    public void clearCopiedState(@Nullable net.ledok.arenas_ld.activity.ActivityHost original) {
        activeRuns.clear();
        // A copy never indexes its copied runs (ActivityRegistry.isUnclaimedCopy), but a hint set before that
        // check (an older entry, a manual index) may still name this block: point the players back at the original.
        if (original instanceof ArenaControllerBlockEntity originalController) {
            net.ledok.arenas_ld.util.RunIndex.indexRuns(originalController);
        }
        instances.clear();
        pendingInstanceRemovals.clear();
        leaderboard.clear();
        lobbies.clear();
        queuedLobbyIds.clear();
        pendingInvites.clear();
        pendingJoinRequests.clear();
        offlineSinceTick.clear();
        markDirtyAndSync();
    }

    /** Arenas have no difficulty tiers. */
    @Override public List<DifficultyTier> enabledTiers() { return List.of(); }

    /** From memory only: never touches a spawner or a chunk. */
    @Override
    public LiveStatus liveStatus() {
        long now = level != null ? level.getGameTime() : 0L;
        List<ArenasApi.InstanceStatus> instanceStatuses = new ArrayList<>(instances.size());
        for (ArenaInstanceState inst : instances) {
            ArenasApi.InstanceState state = switch (inst.status()) {
                case FREE -> ArenasApi.InstanceState.FREE;
                case RUNNING -> ArenasApi.InstanceState.RUNNING;
                case COOLDOWN -> ArenasApi.InstanceState.COOLDOWN;
            };
            int cooldownLeft = state == ArenasApi.InstanceState.COOLDOWN ? Math.max(0, inst.cooldownTicksRemaining()) : 0;
            instanceStatuses.add(new ArenasApi.InstanceStatus(new ArenasApi.InstanceRef(inst.dimension(), inst.spawnerPos()),
                state, cooldownLeft, isPendingRemoval(inst)));
        }
        List<ArenasApi.RunStatus> runs = new ArrayList<>();
        for (ArenaRun run : activeRuns.values()) {
            if (run.phase() != ArenaPhase.DONE) runs.add(ArenaRunLifecycle.runStatus(run, now));
        }
        int openLobbies = 0;
        int queuedLobbies = 0;
        int waitingPlayers = 0;
        for (Lobby lobby : lobbies) {
            if (lobby.status() != LobbyStatus.FORMING && lobby.status() != LobbyStatus.READY) continue;
            openLobbies++;
            waitingPlayers += lobby.members().size();
            if (queuedLobbyIds.contains(lobby.lobbyId())) queuedLobbies++;
        }
        return new LiveStatus(instanceStatuses, runs, openLobbies, queuedLobbies, waitingPlayers);
    }

    private boolean isPendingRemoval(ArenaInstanceState inst) {
        return pendingInstanceRemovals.contains(inst.key());
    }

    @Override
    public int resetCooldowns(@Nullable ArenasApi.InstanceRef instance) {
        int reset = 0;
        for (int i = 0; i < instances.size(); i++) {
            ArenaInstanceState inst = instances.get(i);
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
        if (!(level instanceof ServerLevel serverLevel)) return 0;
        int ended = 0;
        // A copy: ending a run removes it from the map, and the queue may launch the next one.
        for (ArenaRun run : new ArrayList<>(activeRuns.values())) {
            if (instance != null && !(run.spawnerPos().equals(instance.pos())
                && run.spawnerDimension().equals(instance.dimension()))) continue;
            if (activeRuns.get(run.instanceKey()) != run) continue; // closed by an earlier one
            if (ArenaRunLifecycle.forceEnd(serverLevel, this, run)) ended++;
        }
        return ended;
    }

    @Override
    public int leaderboardEntryCount() {
        return leaderboard.size();
    }

    @Override
    public int clearLeaderboards() {
        int removed = leaderboard.size();
        leaderboard.clear();
        syncViewers();
        return removed;
    }

    @Override
    public void syncViewers() {
        markDirtyAndSync();
        pushViewers();
    }

    private void refreshActivity() {
        if (activityAttached) net.ledok.arenas_ld.activity.ActivityRegistry.refresh(this);
    }

    public double getRewardCurrencyBase() { return rewardCurrencyBase; }
    public double getRewardCurrencyExp() { return rewardCurrencyExp; }
    public double getRewardXpBase() { return rewardXpBase; }
    public double getRewardXpExp() { return rewardXpExp; }
    public void setRewardCurve(double currencyBase, double currencyExp, double xpBase, double xpExp) {
        this.rewardCurrencyBase = Math.max(0, currencyBase);
        this.rewardCurrencyExp = Math.max(0, currencyExp);
        this.rewardXpBase = Math.max(0, xpBase);
        this.rewardXpExp = Math.max(0, xpExp);
        markDirtyAndSync();
    }

    /** Total reward over {@code waves} completed using {@code base * Σ_{w=1..waves} w^exp}. */
    public long computeCurrencyReward(int waves) { return Math.round(rewardCurrencyBase * powerSum(waves, rewardCurrencyExp)); }
    public int computeXpReward(int waves) { return (int) Math.round(rewardXpBase * powerSum(waves, rewardXpExp)); }

    private static double powerSum(int waves, double exp) {
        double total = 0;
        for (int w = 1; w <= waves; w++) total += Math.pow(w, exp);
        return total;
    }

    // ── Instance management ──────────────────────────────────────────────────
    public boolean addInstance(BlockPos spawnerPos, ResourceKey<Level> dimension) {
        if (spawnerPos == null || dimension == null) return false;
        for (ArenaInstanceState inst : instances) {
            if (inst.spawnerPos().equals(spawnerPos) && inst.dimension().equals(dimension)) return false;
        }
        instances.add(new ArenaInstanceState(spawnerPos, dimension, InstanceStatus.FREE, 0));
        markDirtyAndSync();
        net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this); // instance links are part of the snapshot
        return true;
    }

    public boolean removeInstance(BlockPos spawnerPos, ResourceKey<Level> dimension) {
        for (Iterator<ArenaInstanceState> it = instances.iterator(); it.hasNext(); ) {
            ArenaInstanceState inst = it.next();
            if (inst.spawnerPos().equals(spawnerPos) && inst.dimension().equals(dimension)) {
                if (inst.status() == InstanceStatus.RUNNING) {
                    if (!pendingInstanceRemovals.remove(inst.key())) pendingInstanceRemovals.add(inst.key());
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
            ArenaInstanceState inst = instances.get(from);
            if (!inst.spawnerPos().equals(spawnerPos) || !inst.dimension().equals(dimension)) continue;
            int to = from + Integer.signum(direction);
            if (to == from || to < 0 || to >= instances.size()) return false;
            instances.add(to, instances.remove(from));
            markDirtyAndSync();
            return true;
        }
        return false;
    }

    /** Instances held by a lobby's start countdown (lobby id → instance), not saved: free but not offered. */
    private final java.util.Map<UUID, net.ledok.arenas_ld.activity.InstanceKey> preparing = new java.util.HashMap<>();

    @Override
    public boolean holdsInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        return activeRuns.containsKey(key) || preparing.containsValue(key) || instances.stream()
            .anyMatch(inst -> inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING);
    }

    private boolean isFree(ArenaInstanceState inst) {
        return inst.status() == InstanceStatus.FREE && !isPreparingInstance(inst)
            && !net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeldByOther(this, inst.key());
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
            ArenaInstanceState inst = instances.get(i);
            if (inst.status() != InstanceStatus.RUNNING || activeRuns.containsKey(inst.key())
                || activeRuns.keySet().stream().anyMatch(key -> key.pos().equals(inst.spawnerPos()))) {
                continue;
            }
            ArenasLdMod.LOGGER.warn("Arena controller at {}: instance {} in {} was RUNNING with no run; freed.",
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
            promoteNextQueuedLobby();
            markDirtyAndSync();
        }
    }

    private boolean isPreparingInstance(ArenaInstanceState inst) {
        return preparing.containsValue(inst.key());
    }

    /** Reserves this instance (RUNNING) if it is still free; null if not. */
    private @Nullable ArenaInstanceState reserveInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        for (int i = 0; i < instances.size(); i++) {
            ArenaInstanceState inst = instances.get(i);
            if (inst.key().equals(key) && isFree(inst)) {
                ArenaInstanceState running = inst.withStatus(InstanceStatus.RUNNING, 0);
                instances.set(i, running);
                return running;
            }
        }
        return null;
    }

    private @Nullable ArenaInstanceState reserveFreeInstance() {
        for (int i = 0; i < instances.size(); i++) {
            ArenaInstanceState inst = instances.get(i);
            if (isFree(inst)) {
                ArenaInstanceState running = inst.withStatus(InstanceStatus.RUNNING, 0);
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
            ArenaInstanceState inst = instances.get(i);
            if (inst.key().equals(key) && inst.status() == InstanceStatus.RUNNING) {
                int cooldown = net.ledok.arenas_ld.util.CooldownClock.aligned(Math.max(0, cooldownTicks), level,
                    level != null && cooldownsCountedAt == level.getGameTime());
                InstanceStatus next = cooldown > 0 ? InstanceStatus.COOLDOWN : InstanceStatus.FREE;
                instances.set(i, inst.withStatus(next, cooldown));
                return;
            }
        }
    }

    // ── Lobby lookups ──────────────────────────────────────────────────────
    public @Nullable Lobby getLobbyById(UUID lobbyId) {
        if (lobbyId == null) return null;
        for (Lobby lobby : lobbies) if (lobby.lobbyId().equals(lobbyId)) return lobby;
        return null;
    }

    private int indexOfLobby(UUID lobbyId) {
        for (int i = 0; i < lobbies.size(); i++) if (lobbies.get(i).lobbyId().equals(lobbyId)) return i;
        return -1;
    }

    private void replaceLobby(Lobby updated) {
        int idx = indexOfLobby(updated.lobbyId());
        if (idx >= 0) lobbies.set(idx, updated);
    }

    public @Nullable Lobby getLobbyByMember(UUID playerUuid) {
        if (playerUuid == null) return null;
        for (Lobby lobby : lobbies) if (lobby.isMember(playerUuid)) return lobby;
        return null;
    }

    // ── Lobby operations ──────────────────────────────────────────────────────
    public boolean createLobby(ServerPlayer player) {
        UUID uuid = player.getUUID();
        String name = player.getGameProfile().getName();
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, null)) return false;
        // Another lobby (here or elsewhere) is left now that this one can be made.
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, null)) return false;
        Set<UUID> members = new HashSet<>();
        members.add(uuid);
        Map<UUID, String> memberNames = new HashMap<>();
        memberNames.put(uuid, name);
        lobbies.add(new Lobby(
            UUID.randomUUID(), uuid, name, members, memberNames,
            Set.of(), DifficultyTier.NORMAL, false,
            LobbyVisibility.PUBLIC, LobbyStatus.FORMING,
            level != null ? level.getGameTime() : 0L));
        markDirtyAndSync();
        return true;
    }

    public boolean leaveLobby(ServerPlayer player) {
        return leaveLobby(player.getUUID(), true);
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
        notifyLobbyMembers(lobby, Component.translatableWithFallback("message.arenas_ld.lobby.left_queue",
                "Your lobby left the queue. The party stays together."),
            net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
        markDirtyAndSync();
        return true;
    }

    public boolean leaveLobby(UUID uuid) {
        return leaveLobby(uuid, false);
    }

    private boolean leaveLobby(UUID uuid, boolean notify) {
        Lobby lobby = getLobbyByMember(uuid);
        if (lobby == null) return false;
        if (lobby.status() == LobbyStatus.IN_RUN) {
            if (notify && level instanceof ServerLevel sl) {
                ServerPlayer p = sl.getServer().getPlayerList().getPlayer(uuid);
                if (p != null) p.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.cannot_leave_running",
                "You can't leave the lobby while its run is in progress."));
            }
            return false;
        }
        if (lobby.isOwner(uuid)) {
            if (lobby.members().size() <= 1) {
                disbandLobby(lobby);
            } else {
                UUID newOwner = net.ledok.arenas_ld.activity.LobbyOffline.nextOwner(level instanceof ServerLevel sl ? sl.getServer() : null, lobby, uuid);
                Lobby updated = withReadiness(lobby.withMemberRemoved(uuid).withOwner(newOwner));
                replaceLobby(updated);
                if (notify) notifyLobbyMembers(updated, Component.translatable("message.arenas_ld.lobby_owner_transferred"));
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

    public boolean invitePlayer(ServerPlayer inviter, UUID inviteeUuid) {
        Lobby lobby = getLobbyByMember(inviter.getUUID());
        if (lobby == null || !lobby.isOwner(inviter.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.isFull(getMaxPartySize())) return false;
        if (!(level instanceof ServerLevel sl)) return false;
        ServerPlayer target = sl.getServer().getPlayerList().getPlayer(inviteeUuid);
        if (target == null || target.getUUID().equals(inviter.getUUID())) return false;
        // Busy elsewhere (a duel, the tutorial), as the dungeon and raid controllers check.
        if (BusyStateCompat.isBusy(target.getUUID())) return false;
        if (lobby.isMember(target.getUUID())) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.inviteAllowed(inviter, inviteeUuid, this)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(sl.getServer(), inviter, inviteeUuid, this, null, false)) return false;
        for (PendingInvite invite : pendingInvites) {
            if (invite.lobbyId().equals(lobby.lobbyId()) && invite.invitedUuid().equals(target.getUUID())) return false;
        }
        long expiry = (level != null ? level.getGameTime() : 0L) + inviteExpiryTicks;
        pendingInvites.add(new PendingInvite(lobby.lobbyId(), target.getUUID(), inviter.getUUID(),
            expiry, lobby.selectedTier(), inviter.getGameProfile().getName()));
        markDirtyAndSync();
        return true;
    }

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
        if (lobby == null || lobby.status() == LobbyStatus.IN_RUN) {
            pendingInvites.remove(invite);
            markDirtyAndSync();
            return false;
        }
        if (lobby.isMember(uuid) || lobby.isFull(getMaxPartySize())) return false;
        if ((level != null ? level.getGameTime() : Long.MAX_VALUE) > invite.expiresAtTick()) {
            pendingInvites.remove(invite);
            markDirtyAndSync();
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, null)) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, lobbyId)) return false;
        lobby = getLobbyById(lobbyId);
        if (lobby == null) return false;
        dropPendingOnJoin(uuid);
        replaceLobby(withReadiness(lobby.withMemberAdded(uuid, player.getGameProfile().getName())));
        markDirtyAndSync();
        return true;
    }

    public boolean declineInvite(ServerPlayer player, UUID lobbyId) {
        PendingInvite invite = findInvite(lobbyId, player.getUUID());
        if (invite == null) return false;
        pendingInvites.remove(invite);
        markDirtyAndSync();
        return true;
    }

    public boolean kickFromLobby(ServerPlayer owner, UUID targetUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || owner.getUUID().equals(targetUuid) || !lobby.isMember(targetUuid)) return false;
        net.ledok.arenas_ld.packet.LobbyRemovedPayload.kicked(owner.server, targetUuid, activityId(), lobby.lobbyId());
        replaceLobby(withReadiness(lobby.withMemberRemoved(targetUuid)));
        dropPendingForLobby(targetUuid, lobby.lobbyId());
        offlineSinceTick.remove(targetUuid);
        BusyStateCompat.clearBusy(targetUuid, BUSY_REASON);
        markDirtyAndSync();
        return true;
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
        if (on && !net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("arena").containsKey(id)) return false;
        if (on && net.ledok.arenas_ld.rewards.RunModifierCatalog.refusePick(player, id, lobby.modifiers())) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withModifier(id, on, net.ledok.arenas_ld.rewards.RunModifierCatalog.sameGroup(id))));
        markDirtyAndSync();
        return true;
    }

    public boolean setVisibility(ServerPlayer player, LobbyVisibility visibility) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID()) || lobby.status() == LobbyStatus.IN_RUN) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withVisibility(visibility)));
        markDirtyAndSync();
        return true;
    }

    public boolean toggleReady(ServerPlayer player) {
        UUID uuid = player.getUUID();
        Lobby lobby = getLobbyByMember(uuid);
        if (lobby == null || lobby.status() == LobbyStatus.IN_RUN) return false;
        Lobby updated = lobby.readyMembers().contains(uuid) ? lobby.withUnready(uuid) : lobby.withReady(uuid);
        if (updated.allReady()) updated = updated.withStatus(LobbyStatus.READY);
        else if (updated.status() == LobbyStatus.READY) updated = updated.withStatus(LobbyStatus.FORMING);
        replaceLobby(updated);
        markDirtyAndSync();
        return true;
    }

    public boolean joinLobby(ServerPlayer player, UUID lobbyId) {
        UUID uuid = player.getUUID();
        // Busy elsewhere (a duel, the tutorial), as the dungeon controller checks.
        if (BusyStateCompat.isBusy(uuid)) return false;
        Lobby lobby = getLobbyById(lobbyId);
        if (lobby == null || lobby.isMember(uuid) || lobby.visibility() != LobbyVisibility.PUBLIC) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(getMaxPartySize())) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, null)) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(player, lobby)) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, uuid, lobbyId)) return false;
        lobby = getLobbyById(lobbyId);
        if (lobby == null) return false;
        replaceLobby(withReadiness(lobby.withMemberAdded(uuid, player.getGameProfile().getName())));
        dropPendingOnJoin(uuid);
        markDirtyAndSync();
        return true;
    }

    public boolean requestJoin(ServerPlayer player, UUID lobbyId) {
        UUID uuid = player.getUUID();
        Lobby lobby = getLobbyById(lobbyId);
        if (lobby == null || lobby.isMember(uuid) || lobby.visibility() != LobbyVisibility.FRIENDS) return false;
        // Friends-only means friends only: a modified client can ask for any lobby id it saw or guessed.
        if (!net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(player, lobby, pendingInvites)) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(getMaxPartySize())) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, null)) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(player, lobby)) return false;
        for (PendingJoinRequest req : pendingJoinRequests) {
            if (req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(uuid)) return false;
        }
        long expiry = (level != null ? level.getGameTime() : 0L) + inviteExpiryTicks;
        pendingJoinRequests.add(new PendingJoinRequest(lobbyId, uuid, player.getGameProfile().getName(), expiry, lobby.selectedTier()));
        markDirtyAndSync();
        return true;
    }

    public boolean acceptJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;
        PendingJoinRequest req = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (req == null) return false;
        pendingJoinRequests.remove(req);
        if (lobby.isMember(requesterUuid) || lobby.isFull(getMaxPartySize())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        // The requester got busy elsewhere (a duel, the tutorial) since asking, as the other controllers check.
        if (BusyStateCompat.isBusy(requesterUuid)) {
            markDirtyAndSync();
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(owner.server, owner, requesterUuid, this, null, true)) {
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
        replaceLobby(withReadiness(lobby.withMemberAdded(requesterUuid, requesterName)));
        dropPendingOnJoin(requesterUuid);
        markDirtyAndSync();
        return true;
    }

    public boolean declineJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Lobby lobby = getLobbyByMember(owner.getUUID());
        if (lobby == null || !lobby.isOwner(owner.getUUID())) return false;
        PendingJoinRequest req = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (req == null) return false;
        pendingJoinRequests.remove(req);
        markDirtyAndSync();
        return true;
    }

    public boolean startRun(ServerPlayer player) {
        Lobby lobby = getLobbyByMember(player.getUUID());
        if (lobby == null || !lobby.isOwner(player.getUUID())) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.only_owner_can_start_dungeon"));
            return false;
        }
        if (lobby.status() == LobbyStatus.IN_RUN || !(level instanceof ServerLevel serverLevel)) return false;
        if (net.ledok.arenas_ld.util.RunPreparation.isPreparing(lobby.lobbyId())) return false;
        net.minecraft.network.chat.Component deadLine = net.ledok.arenas_ld.util.RunPreparation.deadMember(serverLevel.getServer(), lobby);
        if (deadLine != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, deadLine);
            notifyLobbyMembers(lobby, deadLine, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }
        // A member who got busy elsewhere after joining (a duel, the tutorial) would be teleported out of it.
        String busy = net.ledok.arenas_ld.util.RunPreparation.busyMember(lobby);
        if (busy != null) {
            Component busyLine = Component.translatableWithFallback("message.arenas_ld.lobby.member_busy",
                "Can't start: %s is busy with another activity.", busy);
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, busyLine);
            notifyLobbyMembers(lobby, busyLine, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }
        Component refusal = net.ledok.arenas_ld.activity.EntryGates.partyRefusal(serverLevel.getServer(), lobby, this, null);
        if (refusal != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, refusal);
            notifyLobbyMembers(lobby, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return false;
        }

        ArenaInstanceState freeInst = reserveFreeInstance();
        if (freeInst == null) {
            if (!queuedLobbyIds.contains(lobby.lobbyId())) {
                queuedLobbyIds.add(lobby.lobbyId());
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby_queued"), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            }
            markDirtyAndSync();
            return false;
        }
        return prepareOrLaunch(serverLevel, lobby, freeInst);
    }

    /** Puts the players on the leaderboard with the wave they reached; only their best counts. */
    public void recordBoard(int wavesReached, List<String> playerNames) {
        if (playerNames != null && wavesReached > 0) {
            long now = System.currentTimeMillis();
            for (String name : playerNames) {
                if (name == null || name.isBlank()) continue;
                // Keep each player's best (deepest) wave only.
                leaderboard.removeIf(e -> e.playerName().equals(name) && e.timeSeconds() <= wavesReached);
                boolean alreadyBetter = leaderboard.stream().anyMatch(e -> e.playerName().equals(name));
                if (!alreadyBetter) leaderboard.add(new LeaderboardEntry(name, wavesReached, now));
            }
            leaderboard.sort(Comparator.comparingInt(LeaderboardEntry::timeSeconds).reversed());
            if (leaderboard.size() > MAX_LEADERBOARD_ENTRIES) {
                leaderboard.subList(MAX_LEADERBOARD_ENTRIES, leaderboard.size()).clear();
            }
        }
        setChanged();
    }

    // ── Run end notification (called by ArenaRunLifecycle) ─────────────────────
    public void onArenaEnded(net.ledok.arenas_ld.activity.InstanceKey key, int wavesReached, List<String> playerNames) {
        recordBoard(wavesReached, playerNames);

        ArenaRun endingRun = activeRuns.get(key);
        UUID lobbyId = endingRun != null ? endingRun.lobbyId() : null;
        if (lobbyId != null) {
            Lobby lobby = getLobbyById(lobbyId);
            if (lobby != null) {
                for (UUID memberUuid : lobby.members()) BusyStateCompat.clearBusy(memberUuid, BUSY_REASON);
                lobbies.remove(lobby);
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

        if (pendingInstanceRemovals.remove(key)) {
            // This instance only: the same position in another dimension is another instance.
            instances.removeIf(inst -> inst.key().equals(key));
            net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
        } else if (endingRun != null && endingRun.practice()) {
            freeReservedInstance(key);
        } else {
            releaseInstance(key);
        }
        activeRuns.remove(key);
        if (endingRun != null) {
            net.ledok.arenas_ld.util.RunIndex.forgetRun(net.ledok.arenas_ld.util.RunIndex.Mode.ARENA, key, endingRun.participants().keySet());
        }
        promoteNextQueuedLobby();
        markDirtyAndSync();
    }

    // ── Tick helpers ──────────────────────────────────────────────────────────
    /** A staff reset cut a cooldown to one tick: count down on the next tick, not the next step. Transient. */
    private transient boolean cooldownResetPending = false;
    /** Game tick the cooldowns were last counted on (see {@link net.ledok.arenas_ld.util.CooldownClock#aligned}). Transient. */
    private transient long cooldownsCountedAt = Long.MIN_VALUE;

    /**
     * Counts instance cooldowns down. Only an instance coming free is sent to clients as a block
     * update; open lobby screens get the countdown once a second (they show whole seconds), instead
     * of the whole controller being resent to every nearby player each tick.
     */
    private void tickCooldowns(ServerLevel level) {
        // One-second steps (see CooldownClock): no record per cooling instance per tick.
        boolean step = net.ledok.arenas_ld.util.CooldownClock.isStep(level);
        cooldownsCountedAt = level.getGameTime();
        if (!step && !cooldownResetPending) return;
        cooldownResetPending = false;
        boolean counting = false;
        boolean freed = false;
        for (int i = 0; i < instances.size(); i++) {
            ArenaInstanceState inst = instances.get(i);
            if (inst.status() != InstanceStatus.COOLDOWN) continue;
            int remaining = net.ledok.arenas_ld.util.CooldownClock.advance(inst.cooldownTicksRemaining(), step);
            InstanceStatus next = remaining > 0 ? InstanceStatus.COOLDOWN : InstanceStatus.FREE;
            instances.set(i, inst.withStatus(next, remaining));
            counting = true;
            freed |= next == InstanceStatus.FREE;
        }
        if (!counting) {
            return;
        }
        if (freed) {
            promoteNextQueuedLobby();
            markDirtyAndSync();
        } else {
            // Not marked dirty: a save between steps keeps the older remaining time (at worst a
            // little more cooldown after a crash) instead of a chunk rewrite while one cools.
            viewersDirty = true;
        }
    }

    private void tickLobbies(ServerLevel serverLevel) {
        long now = serverLevel.getGameTime();
        boolean changed = false;
        changed |= pendingInvites.removeIf(inv -> now > inv.expiresAtTick());
        changed |= pendingJoinRequests.removeIf(req -> now > req.expiresAtTick());

        List<UUID> toDisband = new ArrayList<>();
        for (Lobby lobby : List.copyOf(lobbies)) {
            if (lobby.status() == LobbyStatus.IN_RUN) {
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
        for (UUID lobbyId : toDisband) {
            Lobby lobby = getLobbyById(lobbyId);
            if (lobby != null) { disbandLobby(lobby); changed = true; }
        }
        if (changed) markDirtyAndSync();
    }

    /**
     * Once a second, after the queue had its chance to launch: why it still waits
     * ({@link net.ledok.arenas_ld.activity.StartDiagnostics#queueTick}). An arena's queue launches on its own, so a free slot here is a
     * countdown about to begin.
     */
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
        for (ArenaInstanceState inst : instances) {
            slots.add(pendingInstanceRemovals.contains(inst.key()) ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.REMOVING
                : inst.status() == InstanceStatus.RUNNING ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.RUNNING
                : inst.status() == InstanceStatus.COOLDOWN ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.COOLDOWN
                : isFree(inst) ? net.ledok.arenas_ld.activity.StartDiagnostics.Slot.FREE
                : net.ledok.arenas_ld.activity.StartDiagnostics.Slot.HELD); // a countdown or another activity
        }
        net.ledok.arenas_ld.activity.StartDiagnostics.queueTick(this, serverLevel, queued, slots);
    }

    private void promoteNextQueuedLobby() {
        if (queuedLobbyIds.isEmpty() || !hasAnyFreeInstance() || !(level instanceof ServerLevel serverLevel)) return;
        UUID nextLobbyId = queuedLobbyIds.get(0);
        Lobby lobby = getLobbyById(nextLobbyId);
        if (lobby == null) {
            queuedLobbyIds.remove(0);
            promoteNextQueuedLobby();
            return;
        }
        // The queue launches on its own, so the party is re-checked here (levels may have changed).
        Component refusal = net.ledok.arenas_ld.activity.EntryGates.partyRefusal(serverLevel.getServer(), lobby, this, null);
        if (refusal != null) {
            queuedLobbyIds.remove(0);
            notifyLobbyMembers(lobby, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            markDirtyAndSync();
            promoteNextQueuedLobby();
            return;
        }
        if (net.ledok.arenas_ld.util.RunPreparation.isPreparing(lobby.lobbyId())) return;
        ArenaInstanceState freeInst = reserveFreeInstance();
        if (freeInst == null) return;
        queuedLobbyIds.remove(0);
        prepareOrLaunch(serverLevel, lobby, freeInst);
    }

    /**
     * Launches on the reserved instance, or first runs the start countdown
     * ({@link net.ledok.arenas_ld.util.RunPreparation}): the instance goes back to free but is held for this lobby, its
     * chunks load, and the arena launches when the countdown ends. A party change, an offline member or a gone lobby
     * cancels it.
     */
    private boolean prepareOrLaunch(ServerLevel serverLevel, Lobby lobby, ArenaInstanceState reserved) {
        ServerLevel spawnerLevel = serverLevel.getServer().getLevel(reserved.dimension());
        if (!net.ledok.arenas_ld.util.RunPreparation.enabled() || spawnerLevel == null) {
            return launchOnInstance(serverLevel, lobby, reserved);
        }
        net.ledok.arenas_ld.activity.InstanceKey key = reserved.key();
        freeReservedInstance(key);
        UUID lobbyId = lobby.lobbyId();
        java.util.Set<UUID> party = new java.util.HashSet<>(lobby.members());
        preparing.put(lobbyId, key);
        boolean began = net.ledok.arenas_ld.util.RunPreparation.begin(serverLevel.getServer(), lobbyId,
            net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.preloadChunks(spawnerLevel, reserved.spawnerPos(),
                net.ledok.arenas_ld.util.RunPreparation.radius()),
            new net.ledok.arenas_ld.util.RunPreparation.Hooks() {
                @Override
                public java.util.Collection<UUID> members() {
                    return party;
                }

                @Override
                public String activity() {
                    return String.valueOf(ArenaControllerBlockEntity.this.activityId());
                }

                @Override
                public java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrival() {
                    return net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.arrivalChunks(spawnerLevel, reserved.spawnerPos());
                }

                @Override
                public @Nullable Component problem(net.minecraft.server.MinecraftServer server) {
                    if (isRemoved()) {
                        return Component.translatableWithFallback("message.arenas_ld.run.prepare.gone", "the lobby is gone");
                    }
                    return net.ledok.arenas_ld.util.RunPreparation.partyProblem(server, getLobbyById(lobbyId), party, false);
                }

                @Override
                public void launch(net.minecraft.server.MinecraftServer server) {
                    preparing.remove(lobbyId);
                    Lobby current = getLobbyById(lobbyId);
                    Component refusal = current == null ? null
                        : net.ledok.arenas_ld.activity.EntryGates.partyRefusal(server, current, ArenaControllerBlockEntity.this, null);
                    if (current == null || refusal != null) {
                        if (current != null) notifyLobbyMembers(current, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
                        markDirtyAndSync();
                        return;
                    }
                    ArenaInstanceState inst = reserveInstance(key);
                    if (inst == null) {
                        inst = reserveFreeInstance();
                    }
                    if (inst == null) {
                        notifyLobbyMembers(current, Component.translatableWithFallback("message.arenas_ld.run.prepare.no_instance",
                            "No free instance any more; press start again."), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
                        markDirtyAndSync();
                        return;
                    }
                    launchOnInstance(serverLevel, current, inst);
                }

                @Override
                public void cancelled(net.minecraft.server.MinecraftServer server, Component reason) {
                    preparing.remove(lobbyId);
                    markDirtyAndSync();
                }

                @Override
                public void closeScreens(net.minecraft.server.MinecraftServer server) {
                    for (UUID member : party) {
                        ServerPlayer player = server.getPlayerList().getPlayer(member);
                        if (player != null && player.containerMenu instanceof net.ledok.arenas_ld.arena.screen.ArenaControllerScreenHandler) {
                            player.closeContainer();
                        }
                    }
                }
            });
        if (!began) {
            preparing.remove(lobbyId);
            ArenaInstanceState inst = reserveInstance(key);
            return inst != null && launchOnInstance(serverLevel, lobby, inst);
        }
        markDirtyAndSync();
        return true;
    }

    /** Starts a single wave for the builder, through the same reservation and combat loop. */
    public boolean testWave(ServerPlayer player, net.ledok.arenas_ld.activity.InstanceKey key, int wave) {
        if (!player.hasPermissions(2) || !(level instanceof ServerLevel serverLevel)
            || BusyStateCompat.isBusy(player.getUUID())
            || net.ledok.arenas_ld.util.RunItemRestrictions.isPlayerInRun(player)
            || (maxWave > 0 && wave > maxWave)) return false;
        ServerLevel spawnerLevel = player.server.getLevel(key.dimension());
        if (wave < 1 || spawnerLevel == null
            || !(spawnerLevel.getBlockEntity(key.pos()) instanceof ArenaSpawnerBlockEntity spawner)
            || !ArenaRunLifecycle.hasValidWave(spawnerLevel, spawner, wave)) return false;
        ArenaInstanceState instance = reserveInstance(key);
        if (instance == null) return false;
        ArenaRun run = new ArenaRun(UUID.randomUUID(), player.getScoreboardName(), false, key.pos(), key.dimension(),
            wave, serverLevel.getGameTime());
        run.preparePracticeWave(wave);
        activeRuns.put(key, run);
        BusyStateCompat.setBusy(player.getUUID(), BUSY_REASON);
        ArenaRunLifecycle.beginRun(spawnerLevel, this, run, List.of(player));
        markDirtyAndSync();
        return true;
    }

    private boolean launchOnInstance(ServerLevel serverLevel, Lobby lobby, ArenaInstanceState instance) {
        ServerLevel spawnerLevel = serverLevel.getServer().getLevel(instance.dimension());
        if (spawnerLevel == null || !(spawnerLevel.getBlockEntity(instance.spawnerPos()) instanceof ArenaSpawnerBlockEntity)) {
            freeReservedInstance(instance.key());
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.SPAWNER_MISSING);
            return false;
        }
        List<ServerPlayer> players = resolveOnlinePlayers(lobby, serverLevel.getServer());
        if (players.isEmpty()) {
            freeReservedInstance(instance.key());
            // Nobody to tell; kept for the status command.
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), false, net.ledok.arenas_ld.activity.StartDiagnostics.Reason.NOBODY_ONLINE);
            return false;
        }

        ArenaRun run = new ArenaRun(
            lobby.lobbyId(),
            lobby.ownerName(),
            lobby.hardcoreEnabled(),
            instance.spawnerPos(),
            spawnerLevel.dimension(),
            maxWave,
            serverLevel.getGameTime());
        run.setRunModifiers(lobby.modifiers());
        activeRuns.put(run.instanceKey(), run);

        net.ledok.arenas_ld.util.RunEffects.during(run.runModifiers(), () -> ArenaRunLifecycle.beginRun(spawnerLevel, this, run, players));
        for (ServerPlayer p : players) BusyStateCompat.setBusy(p.getUUID(), BUSY_REASON);
        Lobby running = lobby.withStatus(LobbyStatus.IN_RUN);
        replaceLobby(running);
        // 4.61.0 (audit M10): a member offline at launch is not in the run: they leave the lobby instead of being
        // held in it until the arena ends (as raids do).
        for (UUID member : List.copyOf(running.members())) {
            if (!run.participants().containsKey(member)) {
                dropFromRunningLobby(run, member);
            }
        }
        markDirtyAndSync();
        return true;
    }

    /**
     * 4.61.0 (audit M10): a player who is out of this controller's running arena for good (a forfeit with /exit,
     * a hardcore knock-out, offline past the disconnect grace, offline at launch) leaves its IN_RUN lobby, as in
     * raids. Otherwise the lobby keeps them until the arena ends, and every lobby (dungeon, raid, arena) refuses them
     * as "already in a party" all that time. Ownership goes to a member still in the run. The last member is kept:
     * the lobby must not be empty while the run is going, and a run nobody is left in ends at once, which frees them.
     */
    public void dropFromRunningLobby(ArenaRun run, UUID member) {
        Lobby lobby = getLobbyById(run.lobbyId());
        if (lobby == null || !lobby.isMember(member) || lobby.members().size() <= 1) return;
        Lobby updated = lobby.withMemberRemoved(member);
        if (lobby.isOwner(member)) {
            Set<UUID> inRun = run.activeParticipantUuids();
            UUID newOwner = updated.members().stream().filter(inRun::contains).findFirst().orElse(updated.ownerUuid());
            updated = updated.withOwner(newOwner);
        }
        replaceLobby(updated);
        offlineSinceTick.remove(member);
        markDirtyAndSync();
    }

    private void freeReservedInstance(net.ledok.arenas_ld.activity.InstanceKey key) {
        for (int i = 0; i < instances.size(); i++) {
            if (instances.get(i).key().equals(key)) {
                instances.set(i, instances.get(i).withStatus(InstanceStatus.FREE, 0));
                break;
            }
        }
    }

    // ── Utilities ──────────────────────────────────────────────────────────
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

    /** The READY/FORMING badge after a member joins or goes, as the dungeon and raid controllers recompute it;
     *  running and disbanded lobbies keep their status. */
    private static Lobby withReadiness(Lobby lobby) {
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return lobby;
        return lobby.withStatus(lobby.allReady() ? LobbyStatus.READY : LobbyStatus.FORMING);
    }

    private void disbandLobby(Lobby lobby) {
        for (UUID memberUuid : lobby.members()) offlineSinceTick.remove(memberUuid);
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

    private List<ServerPlayer> resolveOnlinePlayers(Lobby lobby, MinecraftServer server) {
        List<ServerPlayer> players = new ArrayList<>();
        for (UUID memberUuid : lobby.members()) {
            ServerPlayer p = server.getPlayerList().getPlayer(memberUuid);
            if (p != null) players.add(p);
        }
        return players;
    }

    private void notifyLobbyMembers(Lobby lobby, Component message) {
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
    private void notifyLobbyMembers(Lobby lobby, Component message, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity severity) {
        notifyLobbyMembers(lobby, message);
        if (level instanceof ServerLevel sl) {
            net.ledok.arenas_ld.packet.LobbyNoticePayload.toMembers(sl.getServer(), lobby, message, severity);
        }
    }

    public void markDirtyAndSync() {
        viewersDirty = true;
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    // ── Persistence ──────────────────────────────────────────────────────────
    private record LifecycleTimings(int disconnectGraceTicks, int lobbyOfflineTimeoutTicks,
                                    int respawnTimeTicks, int deathTimePenaltyTicks,
                                    double hpScalePerPlayer, double hpScalePerWave) {
        static final LifecycleTimings DEFAULT = new LifecycleTimings(
            DEFAULT_DISCONNECT_GRACE_TICKS, DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS,
            DEFAULT_RESPAWN_TIME_TICKS, DEFAULT_DEATH_TIME_PENALTY_TICKS,
            DEFAULT_HP_SCALE_PER_PLAYER, DEFAULT_HP_SCALE_PER_WAVE);
        static final Codec<LifecycleTimings> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("disconnectGraceTicks", DEFAULT_DISCONNECT_GRACE_TICKS).forGetter(LifecycleTimings::disconnectGraceTicks),
            Codec.INT.lenientOptionalFieldOf("lobbyOfflineTimeoutTicks", DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS).forGetter(LifecycleTimings::lobbyOfflineTimeoutTicks),
            Codec.INT.lenientOptionalFieldOf("respawnTimeTicks", DEFAULT_RESPAWN_TIME_TICKS).forGetter(LifecycleTimings::respawnTimeTicks),
            Codec.INT.lenientOptionalFieldOf("deathTimePenaltyTicks", DEFAULT_DEATH_TIME_PENALTY_TICKS).forGetter(LifecycleTimings::deathTimePenaltyTicks),
            Codec.DOUBLE.lenientOptionalFieldOf("hpScalePerPlayer", DEFAULT_HP_SCALE_PER_PLAYER).forGetter(LifecycleTimings::hpScalePerPlayer),
            Codec.DOUBLE.lenientOptionalFieldOf("hpScalePerWave", DEFAULT_HP_SCALE_PER_WAVE).forGetter(LifecycleTimings::hpScalePerWave)
        ).apply(i, LifecycleTimings::new));
    }

    private record RewardCurve(double currencyBase, double currencyExp, double xpBase, double xpExp) {
        static final RewardCurve DEFAULT = new RewardCurve(DEFAULT_CURRENCY_BASE, DEFAULT_CURRENCY_EXP, DEFAULT_XP_BASE, DEFAULT_XP_EXP);
        static final Codec<RewardCurve> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.DOUBLE.lenientOptionalFieldOf("currencyBase", DEFAULT_CURRENCY_BASE).forGetter(RewardCurve::currencyBase),
            Codec.DOUBLE.lenientOptionalFieldOf("currencyExp", DEFAULT_CURRENCY_EXP).forGetter(RewardCurve::currencyExp),
            Codec.DOUBLE.lenientOptionalFieldOf("xpBase", DEFAULT_XP_BASE).forGetter(RewardCurve::xpBase),
            Codec.DOUBLE.lenientOptionalFieldOf("xpExp", DEFAULT_XP_EXP).forGetter(RewardCurve::xpExp)
        ).apply(i, RewardCurve::new));
    }

    private record InstanceEntry(BlockPos spawnerPos, String dimension, String status, int cooldownTicksRemaining) {
        static final Codec<InstanceEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(InstanceEntry::spawnerPos),
            Codec.STRING.fieldOf("dimension").forGetter(InstanceEntry::dimension),
            Codec.STRING.fieldOf("status").forGetter(InstanceEntry::status),
            Codec.INT.fieldOf("cooldownTicksRemaining").forGetter(InstanceEntry::cooldownTicksRemaining)
        ).apply(i, InstanceEntry::new));
    }

    private record InstanceRunEntry(BlockPos spawnerPos, ArenaRun run) {
        static final Codec<InstanceRunEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("spawnerPos").forGetter(InstanceRunEntry::spawnerPos),
            ArenaRun.CODEC.fieldOf("run").forGetter(InstanceRunEntry::run)
        ).apply(i, InstanceRunEntry::new));
    }

    private record State(
        LifecycleTimings lifecycle,
        int maxPartySize,
        int inviteExpiryTicks,
        int cooldownTicks,
        int closeTimerSeconds,
        int maxWave,
        RewardCurve rewardCurve,
        List<InstanceEntry> instances,
        List<Lobby> lobbies,
        List<UUID> queuedLobbyIds,
        List<PendingInvite> pendingInvites,
        List<PendingJoinRequest> pendingJoinRequests,
        List<LeaderboardEntry> leaderboard,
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
            Codec.INT.lenientOptionalFieldOf("maxWave", DEFAULT_MAX_WAVE).forGetter(State::maxWave),
            RewardCurve.CODEC.lenientOptionalFieldOf("rewardCurve", RewardCurve.DEFAULT).forGetter(State::rewardCurve),
            InstanceEntry.CODEC.listOf().optionalFieldOf("instances", List.of()).forGetter(State::instances),
            Lobby.CODEC.listOf().optionalFieldOf("lobbies", List.of()).forGetter(State::lobbies),
            UUIDUtil.CODEC.listOf().optionalFieldOf("queuedLobbyIds", List.of()).forGetter(State::queuedLobbyIds),
            PendingInvite.CODEC.listOf().optionalFieldOf("pendingInvites", List.of()).forGetter(State::pendingInvites),
            PendingJoinRequest.CODEC.listOf().optionalFieldOf("pendingJoinRequests", List.of()).forGetter(State::pendingJoinRequests),
            LeaderboardEntry.CODEC.listOf().optionalFieldOf("leaderboard", List.of()).forGetter(State::leaderboard),
            BlockPos.CODEC.listOf().optionalFieldOf("pendingInstanceRemovals", List.of()).forGetter(State::pendingInstanceRemovals),
            InstanceRunEntry.CODEC.listOf().optionalFieldOf("activeRuns", List.of()).forGetter(State::activeRuns),
            net.ledok.arenas_ld.activity.InstanceKey.CODEC.listOf().optionalFieldOf("pendingRemovalKeys", List.of()).forGetter(State::pendingRemovalKeys)
        ).apply(i, State::new));
    }


    /**
     * The State keys holding live run data rather than settings: while a failed save is kept (BrokenSave) these are
     * still saved from memory, so a run that ended isn't restored at the next boot and one started since isn't lost.
     * An instance entry's status and cooldown are runtime too (INSTANCE_RUNTIME).
     */
    private static final List<String> RUNTIME_STATE_KEYS = List.of("lobbies", "queuedLobbyIds", "pendingInvites", "pendingJoinRequests",
        "leaderboard", "pendingInstanceRemovals", "activeRuns", "pendingRemovalKeys");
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
        List<InstanceEntry> instanceEntries = instanceEntries();
        List<InstanceRunEntry> runEntries = new ArrayList<>(activeRuns.size());
        for (ArenaRun run : activeRuns.values()) {
            runEntries.add(new InstanceRunEntry(run.spawnerPos(), run));
        }
        State state = new State(
            new LifecycleTimings(disconnectGraceTicks, lobbyOfflineTimeoutTicks, respawnTimeTicks, deathTimePenaltyTicks, hpScalePerPlayer, hpScalePerWave),
            maxPartySize, inviteExpiryTicks, cooldownTicks, closeTimerSeconds, maxWave,
            new RewardCurve(rewardCurrencyBase, rewardCurrencyExp, rewardXpBase, rewardXpExp),
            instanceEntries, new ArrayList<>(lobbies), new ArrayList<>(queuedLobbyIds),
            new ArrayList<>(pendingInvites), new ArrayList<>(pendingJoinRequests),
            new ArrayList<>(leaderboard),
            pendingInstanceRemovals.stream().map(net.ledok.arenas_ld.activity.InstanceKey::pos).toList(), // read by versions before keys
            runEntries, new ArrayList<>(pendingInstanceRemovals));
        java.util.Optional<Tag> encoded = State.CODEC.encodeStart(NbtOps.INSTANCE, state)
            .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to save ArenaController at {}: {}", worldPosition, err));
        // A save that failed to load keeps its settings; the runs, lobbies and instance states are saved from memory.
        if (!brokenSave.writeTo(nbt, "State", encoded, RUNTIME_STATE_KEYS, INSTANCE_RUNTIME)) {
            encoded.ifPresent(tag -> nbt.put("State", tag));
        }
        nbt.putString("ArenaName", arenaName);
        if (activityId != null) nbt.putString("ActivityId", activityId.toString());
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.loadAdditional(nbt, registryLookup);
        settingsLoadFailed = false;
        brokenSave.clear();
        breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.load(nbt);
        arenaName = nbt.getString("ArenaName");
        activityId = nbt.contains("ActivityId") ? ResourceLocation.tryParse(nbt.getString("ActivityId")) : null;
        loadedWithoutId = activityId == null;
        if (!nbt.contains("State", Tag.TAG_COMPOUND)) return;
        State.CODEC.parse(NbtOps.INSTANCE, nbt.get("State"))
            .resultOrPartial(err -> {
                settingsLoadFailed = true;
                brokenSave.keep(this, nbt.get("State"), err);
                ArenasLdMod.LOGGER.error("Failed to load ArenaController at {}: {}", worldPosition, err);
            })
            .ifPresent(state -> {
                brokenSave.markApplied();
                disconnectGraceTicks = state.lifecycle().disconnectGraceTicks();
                lobbyOfflineTimeoutTicks = state.lifecycle().lobbyOfflineTimeoutTicks();
                respawnTimeTicks = state.lifecycle().respawnTimeTicks();
                deathTimePenaltyTicks = state.lifecycle().deathTimePenaltyTicks();
                hpScalePerPlayer = state.lifecycle().hpScalePerPlayer();
                hpScalePerWave = state.lifecycle().hpScalePerWave();
                maxPartySize = state.maxPartySize();
                inviteExpiryTicks = state.inviteExpiryTicks();
                cooldownTicks = state.cooldownTicks();
                closeTimerSeconds = state.closeTimerSeconds();
                maxWave = state.maxWave();
                rewardCurrencyBase = state.rewardCurve().currencyBase();
                rewardCurrencyExp = state.rewardCurve().currencyExp();
                rewardXpBase = state.rewardCurve().xpBase();
                rewardXpExp = state.rewardCurve().xpExp();

                instances.clear();
                for (InstanceEntry ie : state.instances()) {
                    InstanceStatus status;
                    try { status = InstanceStatus.valueOf(ie.status()); } catch (Exception e) { status = InstanceStatus.FREE; }
                    instances.add(new ArenaInstanceState(ie.spawnerPos(), parseDimension(ie.dimension()), status, ie.cooldownTicksRemaining()));
                }
                lobbies.clear(); lobbies.addAll(state.lobbies());
                queuedLobbyIds.clear(); queuedLobbyIds.addAll(state.queuedLobbyIds());
                pendingInvites.clear(); pendingInvites.addAll(state.pendingInvites());
                pendingJoinRequests.clear(); pendingJoinRequests.addAll(state.pendingJoinRequests());
                leaderboard.clear(); leaderboard.addAll(state.leaderboard());
                pendingInstanceRemovals.clear();
                if (!state.pendingRemovalKeys().isEmpty()) {
                    pendingInstanceRemovals.addAll(state.pendingRemovalKeys());
                } else {
                    // Saved by position only (before dimension-aware keys): the running instance(s) there.
                    for (BlockPos pos : state.pendingInstanceRemovals()) {
                        for (ArenaInstanceState inst : instances) {
                            if (inst.spawnerPos().equals(pos) && inst.status() == InstanceStatus.RUNNING) {
                                pendingInstanceRemovals.add(inst.key());
                            }
                        }
                    }
                }
                activeRuns.clear();
                for (InstanceRunEntry ire : state.activeRuns()) activeRuns.put(ire.run().instanceKey(), ire.run());
                // A reload in place (level already set); a no-op at world boot, setLevel indexes then.
                // Not for a pasted copy of a live controller (see setLevel).
                if (!net.ledok.arenas_ld.activity.ActivityRegistry.isUnclaimedCopy(this)) {
                    net.ledok.arenas_ld.util.RunIndex.indexRuns(this);
                }
            });
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
        // Allowlist (ControllerSyncTag): clients get the instance list; runs, lobbies, invites, the reward curve and
        // the leaderboard stay on the server. The knobs go as their defaults, which the codec leaves out of the tag.
        State clientState = new State(
            LifecycleTimings.DEFAULT, DEFAULT_MAX_PARTY_SIZE, DEFAULT_INVITE_EXPIRY_TICKS, DEFAULT_COOLDOWN_TICKS,
            DEFAULT_CLOSE_TIMER_SECONDS, DEFAULT_MAX_WAVE, RewardCurve.DEFAULT, instanceEntries(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        return net.ledok.arenas_ld.util.ControllerSyncTag.build(State.CODEC, clientState, "ArenaName", arenaName,
            activityId, worldPosition);
    }

    private List<InstanceEntry> instanceEntries() {
        List<InstanceEntry> entries = new ArrayList<>(instances.size());
        for (ArenaInstanceState inst : instances) {
            entries.add(new InstanceEntry(inst.spawnerPos(), inst.dimension().location().toString(),
                inst.status().name(), inst.cooldownTicksRemaining()));
        }
        return entries;
    }

    private static ResourceKey<Level> parseDimension(String id) {
        if (id == null || id.isBlank()) return Level.OVERWORLD;
        try {
            return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(id));
        } catch (Exception e) {
            return Level.OVERWORLD;
        }
    }

    // ── Screen factory (player lobby view) ──────────────────────────────────────
    @Override
    public Component getDisplayName() {
        return Component.translatable("container.arenas_ld.arena_controller");
    }

    @Nullable
    @Override
    public net.minecraft.world.inventory.AbstractContainerMenu createMenu(
            int syncId, net.minecraft.world.entity.player.Inventory inventory, net.minecraft.world.entity.player.Player player) {
        return new net.ledok.arenas_ld.arena.screen.ArenaControllerScreenHandler(syncId, inventory, this);
    }

    /** What one player's lobby screen shows: visible lobbies plus their own, their invites, the queue. */
    @Override
    public net.ledok.arenas_ld.arena.screen.ArenaControllerData getScreenOpeningData(ServerPlayer player) {
        UUID me = player.getUUID();
        Lobby own = getLobbyByMember(me);
        List<Lobby> shown = new ArrayList<>();
        Set<UUID> inLobby = new HashSet<>();
        Set<UUID> inRun = new HashSet<>();
        for (Lobby lobby : lobbies) {
            (lobby.status() == LobbyStatus.IN_RUN ? inRun : inLobby).addAll(lobby.members());
            if (lobby == own || (lobby.status() != LobbyStatus.DISBANDED && lobby.visibility() != LobbyVisibility.PRIVATE
                && (lobby.visibility() != LobbyVisibility.FRIENDS
                    || net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(player, lobby, pendingInvites)))) {
                shown.add(lobby);
            }
        }
        List<PendingInvite> myInvites = new ArrayList<>();
        for (PendingInvite invite : pendingInvites) {
            if (invite.invitedUuid().equals(me)) myInvites.add(invite);
        }
        List<PendingJoinRequest> myRequests = new ArrayList<>();
        if (own != null && own.isOwner(me)) {
            for (PendingJoinRequest req : pendingJoinRequests) {
                if (req.lobbyId().equals(own.lobbyId())) myRequests.add(req);
            }
        }
        int queuePosition = own == null ? 0 : queuedLobbyIds.indexOf(own.lobbyId()) + 1;
        List<net.ledok.arenas_ld.arena.screen.ArenaControllerData.InstanceView> instanceViews = new ArrayList<>();
        for (ArenaInstanceState inst : instances) {
            instanceViews.add(new net.ledok.arenas_ld.arena.screen.ArenaControllerData.InstanceView(
                inst.status(), inst.cooldownTicksRemaining()));
        }
        return new net.ledok.arenas_ld.arena.screen.ArenaControllerData(worldPosition, shown, queuePosition,
            instanceViews, List.copyOf(leaderboard), myInvites, myRequests, inLobby, inRun,
            getMaxPartySize(), maxWave, requirementLabel(player),
            net.ledok.arenas_ld.rewards.RewardModifiers.lobbyLine(activityId, own == null ? java.util.Set.of() : own.modifiers()),
            net.ledok.arenas_ld.rewards.RunModifierOption.forType("arena"));
    }

    /** The entry requirement label for the lobby screen (empty for none). */
    private Component requirementLabel(ServerPlayer player) {
        Component label = net.ledok.arenas_ld.activity.EntryGates.requirement(player, this, null);
        return label == null ? Component.empty() : label;
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, net.ledok.arenas_ld.arena.screen.ArenaControllerData> openingDataCodec() {
        return net.ledok.arenas_ld.arena.screen.ArenaControllerData.STREAM_CODEC;
    }

    // ── Admin screen ──────────────────────────────────────────────────────────
    /** Everything the admin screen shows: its opening data and every admin snapshot. */
    public ArenaControllerAdminData buildAdminData() {
        List<ArenaControllerAdminData.InstanceEntry> entries = new ArrayList<>(instances.size());
        for (ArenaInstanceState inst : instances) {
            entries.add(new ArenaControllerAdminData.InstanceEntry(inst.spawnerPos(), inst.dimension(),
                inst.status(), inst.cooldownTicksRemaining()));
        }
        return new ArenaControllerAdminData(worldPosition, level != null ? level.dimension() : Level.OVERWORLD,
            arenaName, activityId == null ? "" : activityId.toString(),
            getMaxPartySize(), maxWave, closeTimerSeconds, cooldownTicks, getRespawnTimeTicks(),
            inviteExpiryTicks, deathTimePenaltyTicks, hpScalePerPlayer, hpScalePerWave,
            rewardCurrencyBase, rewardCurrencyExp, rewardXpBase, rewardXpExp,
            entries, pendingInstanceRemovals.stream().map(net.ledok.arenas_ld.activity.InstanceKey::pos).collect(java.util.stream.Collectors.toUnmodifiableSet()), List.copyOf(leaderboard),
            breakableBlocks, AdminScreens.lastEditor(this));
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
    public List<String> rewardLootTables(@org.jetbrains.annotations.Nullable DifficultyTier tier) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (level instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            for (ArenaInstanceState instance : instances) {
                net.minecraft.server.level.ServerLevel spawnerLevel = serverLevel.getServer().getLevel(instance.dimension());
                if (spawnerLevel != null && spawnerLevel.isLoaded(instance.spawnerPos())
                    && spawnerLevel.getBlockEntity(instance.spawnerPos()) instanceof ArenaSpawnerBlockEntity spawner) {
                    for (var reward : spawner.getRewards()) {
                        if (!reward.lootTableId.isBlank()) {
                            out.add(reward.lootTableId);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    @Override
    public java.util.List<PendingInvite> pendingInvites() {
        return getPendingInvites();
    }
}
