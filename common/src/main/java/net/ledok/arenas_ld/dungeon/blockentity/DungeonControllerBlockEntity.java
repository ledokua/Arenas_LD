package net.ledok.arenas_ld.dungeon.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.activity.AdminScreens;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyStatus;
import net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonPhase;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.dungeon.packet.DungeonControllerAdminSnapshotPayload;
import net.ledok.arenas_ld.dungeon.screen.DungeonControllerAdminMenuProvider;
import net.ledok.arenas_ld.dungeon.screen.DungeonControllerData;
import net.ledok.arenas_ld.dungeon.screen.DungeonControllerScreenHandler;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;
import java.util.Optional;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class DungeonControllerBlockEntity extends BlockEntity
    implements ExtendedMenuProvider<DungeonControllerData>, net.ledok.arenas_ld.activity.ActivityHost,
    net.ledok.arenas_ld.util.BreakableBlocks.Holder, net.ledok.arenas_ld.util.RunSettings.Holder,
    net.ledok.arenas_ld.util.BrokenSave.Holder {
    private net.ledok.arenas_ld.util.BreakableBlocks breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.DEFAULT;
    private net.ledok.arenas_ld.util.RunSettings runSettings = net.ledok.arenas_ld.util.RunSettings.DEFAULT;
    private static final int DEFAULT_COOLDOWN_TICKS = 5 * 60 * 20;
    /** How long the front queued lobby keeps priority on a free instance before it rotates to the next. */
    private static final int QUEUE_PRIORITY_TIMEOUT_TICKS = 20 * 20;
    private static final int DEFAULT_CLOSE_TIMER_SECONDS = 30;
    private static final int DEFAULT_RESPAWN_TIME_TICKS = 40;
    private static final int DEFAULT_DEATH_TIME_PENALTY_TICKS = 10 * 20;
    private static final int DEFAULT_MAX_PARTY_SIZE = 4;
    private static final int DEFAULT_INVITE_EXPIRY_TICKS = 30 * 20;
    private static final int DEFAULT_DISCONNECT_GRACE_TICKS = 5 * 60 * 20;
    private static final int DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS = 5 * 60 * 20;
    private static final int MAX_LEADERBOARD_ENTRIES = 10;
    /** 0 = per-player HP scaling disabled; otherwise mob HP is multiplied by {@code players * scale}. */
    private static final double DEFAULT_HP_SCALE_PER_PLAYER = 0.0;
    /** 4.61.0 (audit M2): most pending invites one lobby may hold at once. */
    static final int MAX_PENDING_INVITES_PER_LOBBY = 16;

    private final List<BlockPos> instances = new ArrayList<>();
    /** Dimension each instance's DBS lives in. May differ from this controller's own dimension. */
    private final Map<BlockPos, ResourceKey<Level>> instanceDimensions = new HashMap<>();
    private final Map<DifficultyTier, TierConfig> tierConfigs = new EnumMap<>(DifficultyTier.class);
    private int cooldownTicks = DEFAULT_COOLDOWN_TICKS;
    private int closeTimerSeconds = DEFAULT_CLOSE_TIMER_SECONDS;
    private int respawnTimeTicks = DEFAULT_RESPAWN_TIME_TICKS;
    private int deathTimePenaltyTicks = DEFAULT_DEATH_TIME_PENALTY_TICKS;
    private int maxPartySize = DEFAULT_MAX_PARTY_SIZE;
    private int inviteExpiryTicks = DEFAULT_INVITE_EXPIRY_TICKS;
    private int disconnectGraceTicks = DEFAULT_DISCONNECT_GRACE_TICKS;
    private int lobbyOfflineTimeoutTicks = DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS;
    private double hpScalePerPlayer = DEFAULT_HP_SCALE_PER_PLAYER;
    private String dungeonName = "";
    /** Stable API id (e.g. {@code arenas_ld:crypt}); assigned on the first server tick when missing. */
    private @Nullable net.minecraft.resources.ResourceLocation activityId;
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
    private final Map<BlockPos, Integer> instanceCooldownTimers = new HashMap<>();
    /** A staff reset cut a cooldown to one tick: count down on the next tick, not the next step. Transient. */
    private transient boolean cooldownResetPending = false;
    /** Game tick the cooldowns were last counted on (see {@link net.ledok.arenas_ld.util.CooldownClock#aligned}). Transient. */
    private transient long cooldownsCountedAt = Long.MIN_VALUE;
    private final Set<BlockPos> pendingInstanceRemovals = new HashSet<>();
    private final Map<DifficultyTier, List<LeaderboardEntry>> leaderboards = new EnumMap<>(DifficultyTier.class);
    private final List<Lobby> lobbies = new ArrayList<>();
    /** Ordered queue of lobby IDs waiting for a free instance. */
    private final List<UUID> queuedLobbyIds = new ArrayList<>();
    /** While an instance is free: which queued lobby currently holds priority, and since when (server tick). Transient. */
    private UUID priorityFrontLobby = null;
    private long priorityFrontSinceTick = -1L;
    /** The front lobby was reminded that it is its turn. Transient. */
    private boolean frontReminded;
    /** Whether this controller's own chunk is force-loaded so it keeps ticking unattended. Transient. */
    private transient boolean chunkForceLoaded = false;
    /** Audit L22: when this controller's chunk is marked unsaved for its runs. */
    private final transient net.ledok.arenas_ld.util.RunSaveCadence saveCadence = new net.ledok.arenas_ld.util.RunSaveCadence();
    private final List<PendingInvite> pendingInvites = new ArrayList<>();
    private final List<PendingJoinRequest> pendingJoinRequests = new ArrayList<>();
    private final Map<UUID, Long> lobbyOfflineSinceTicks = new HashMap<>();
    private final Map<BlockPos, DungeonRun> activeRuns = new HashMap<>();

    public DungeonControllerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.DUNGEON_CONTROLLER_BLOCK_ENTITY, pos, state);
        initializeDefaults();
    }

    private void initializeDefaults() {
        tierConfigs.putIfAbsent(DifficultyTier.EASY, TierConfig.EASY_DEFAULT);
        tierConfigs.putIfAbsent(DifficultyTier.NORMAL, TierConfig.NORMAL_DEFAULT);
        tierConfigs.putIfAbsent(DifficultyTier.HARD, TierConfig.HARD_DEFAULT);
        tierConfigs.putIfAbsent(DifficultyTier.NIGHTMARE, TierConfig.NIGHTMARE_DEFAULT);
        for (DifficultyTier tier : DifficultyTier.values()) {
            leaderboards.putIfAbsent(tier, new ArrayList<>());
        }
    }

    public List<BlockPos> getInstances() {
        return Collections.unmodifiableList(instances);
    }

    public Map<DifficultyTier, TierConfig> getTierConfigs() {
        return Collections.unmodifiableMap(tierConfigs);
    }

    public int getCooldownTicks() {
        return cooldownTicks;
    }

    public int getCloseTimerSeconds() {
        return closeTimerSeconds;
    }

    public int getRespawnTimeTicks() {
        return respawnTimeTicks;
    }

    public int getDeathTimePenaltyTicks() {
        return deathTimePenaltyTicks;
    }

    public int getMaxPartySize() {
        return maxPartySize;
    }

    public int getInviteExpiryTicks() {
        return inviteExpiryTicks;
    }

    public int getDisconnectGraceTicks() {
        return disconnectGraceTicks;
    }

    public int getLobbyOfflineTimeoutTicks() {
        return lobbyOfflineTimeoutTicks;
    }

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

    public String getDungeonName() {
        return dungeonName;
    }

    public void setDungeonName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() > 48) {
            trimmed = trimmed.substring(0, 48);
        }
        if (this.dungeonName.equals(trimmed)) {
            return;
        }
        this.dungeonName = trimmed;
        markDirtyAndSync();
        refreshActivity();
    }

    // ── Activity (public API) ──────────────────────────────────────────────

    @Override
    public net.ledok.arenas_ld.api.ArenasApi.ActivityType activityType() {
        return net.ledok.arenas_ld.api.ArenasApi.ActivityType.DUNGEON;
    }

    @Override
    public @Nullable net.minecraft.resources.ResourceLocation activityId() {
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
    public void storeActivityId(net.minecraft.resources.ResourceLocation id) {
        this.activityId = id;
        markDirtyAndSync();
    }

    @Override
    public String activityName() {
        return dungeonName;
    }

    @Override
    public void setActivityName(String name) {
        setDungeonName(name);
    }

    @Override
    public void clearCopiedState(@Nullable net.ledok.arenas_ld.activity.ActivityHost original) {
        // Loading the copy registered its copied runs' players with the run manager, replacing the
        // original's live runs for them; hand those players back to the original's runs.
        for (DungeonRun copiedRun : activeRuns.values()) {
            for (UUID uuid : copiedRun.participants().keySet()) {
                if (ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(uuid) != copiedRun) {
                    continue;
                }
                ArenasLdMod.DUNGEON_MANAGER.unregisterParticipant(uuid);
                if (original instanceof DungeonControllerBlockEntity originalController) {
                    for (DungeonRun run : originalController.getActiveRuns().values()) {
                        RunParticipant participant = run.participants().get(uuid);
                        if (participant != null && participant.isEligibleForLoot()) {
                            ArenasLdMod.DUNGEON_MANAGER.registerParticipant(uuid, run);
                        }
                    }
                }
            }
        }
        activeRuns.clear();
        instances.clear();
        instanceDimensions.clear();
        instanceCooldownTimers.clear();
        pendingInstanceRemovals.clear();
        leaderboards.values().forEach(List::clear);
        lobbies.clear();
        queuedLobbyIds.clear();
        priorityFrontLobby = null;
        priorityFrontSinceTick = -1L;
        pendingInvites.clear();
        pendingJoinRequests.clear();
        lobbyOfflineSinceTicks.clear();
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

    private void refreshActivity() {
        if (activityAttached) {
            net.ledok.arenas_ld.activity.ActivityRegistry.refresh(this);
        }
    }

    @Override
    public LiveStatus liveStatus() {
        // Memory only; the run phase line reads a boss spawner only where its chunk is loaded.
        List<ArenasApi.InstanceStatus> instanceStatuses = new ArrayList<>(instances.size());
        for (BlockPos pos : instances) {
            ArenasApi.InstanceState state = ArenasApi.InstanceState.FREE;
            int cooldownLeft = 0;
            if (activeRuns.containsKey(pos)) {
                state = ArenasApi.InstanceState.RUNNING;
            } else if (instanceCooldownTimers.getOrDefault(pos, 0) > 0) {
                state = ArenasApi.InstanceState.COOLDOWN;
                cooldownLeft = instanceCooldownTimers.get(pos);
            }
            instanceStatuses.add(new ArenasApi.InstanceStatus(instanceRef(pos), state, cooldownLeft,
                pendingInstanceRemovals.contains(pos)));
        }

        List<ArenasApi.RunStatus> runs = new ArrayList<>();
        if (level instanceof ServerLevel serverLevel) {
            long now = serverLevel.getGameTime();
            // Runs in instance order; a run whose instance is missing from the list still shows.
            List<BlockPos> runOrder = new ArrayList<>(instances);
            for (BlockPos pos : activeRuns.keySet()) {
                if (!runOrder.contains(pos)) {
                    runOrder.add(pos);
                }
            }
            for (BlockPos pos : runOrder) {
                DungeonRun run = activeRuns.get(pos);
                if (run == null || run.phase() == DungeonPhase.DONE) {
                    continue; // DONE only survives in a corrupt save; forceEnd clears it
                }
                List<UUID> players = run.participants().values().stream()
                    .filter(p -> p.status() != RunParticipant.ParticipantStatus.REMOVED)
                    .map(RunParticipant::playerUuid)
                    .toList();
                boolean closing = run.phase() == DungeonPhase.CLOSING;
                long ticksLeft = Math.max(0, closing ? run.closeTimerTicks() : run.dungeonTimerTicks());
                ServerLevel runLevel = serverLevel.getServer().getLevel(run.dbsDimension());
                runs.add(new ArenasApi.RunStatus(instanceRef(pos), ActivityHost.difficultyId(run.tier()), players,
                    DungeonRunLifecycle.statusPhase(runLevel, run), Math.max(0L, now - run.startTick()),
                    ticksLeft, closing));
            }
        }

        // Dungeon lobbies are only ever FORMING or READY: a lobby goes away when its run starts.
        int openLobbies = 0;
        int waitingPlayers = 0;
        Set<UUID> openLobbyIds = new HashSet<>();
        for (Lobby lobby : lobbies) {
            if (lobby.status() == LobbyStatus.FORMING || lobby.status() == LobbyStatus.READY) {
                openLobbies++;
                waitingPlayers += lobby.members().size();
                openLobbyIds.add(lobby.lobbyId());
            }
        }
        // The queue can hold ids of lobbies that timed out; those don't count.
        int queuedLobbies = (int) queuedLobbyIds.stream().filter(openLobbyIds::contains).distinct().count();
        return new LiveStatus(instanceStatuses, runs, openLobbies, queuedLobbies, waitingPlayers);
    }

    /** An instance as the API names it: one per position, in its boss spawner's dimension. */
    private ArenasApi.InstanceRef instanceRef(BlockPos pos) {
        return new ArenasApi.InstanceRef(getInstanceDimension(pos), pos);
    }

    @Override
    public int forceEnd(@Nullable ArenasApi.InstanceRef instance) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return 0;
        }
        int ended = 0;
        // A copy: closing a run removes it from activeRuns.
        for (DungeonRun run : new ArrayList<>(activeRuns.values())) {
            BlockPos pos = run.dbsPos();
            if (instance != null && !(instance.pos().equals(pos) && instance.dimension().equals(getInstanceDimension(pos)))) {
                continue;
            }
            if (DungeonRunLifecycle.forceEnd(serverLevel.getServer(), this, run)) {
                ended++;
            }
        }
        if (ended > 0) {
            setChanged();
            broadcastPlayerSnapshots(); // queue positions and wait estimates moved
        }
        return ended;
    }

    /** The run's live stats, with what the details screen shows about it. */
    public net.ledok.arenas_ld.stats.RunStats runStats(DungeonRun run) {
        return run.runStats(() -> new net.ledok.arenas_ld.stats.RunDetailsSource(activityId(),
            net.ledok.arenas_ld.activity.ActivityRegistry.displayName(activityType(), activityName()), "dungeon", run.tier(),
            instanceRef(run.dbsPos()), run.hardcoreEnabled(), run.runModifiers(), run.startTick(),
            run.resolvedTierConfig().rewardCurrency(), run.resolvedTierConfig().skillExperiencePerWin(),
            switch (run.outcome()) {
                case IN_PROGRESS -> "";
                case WIN -> "win";
                case LOSS_ABANDONED -> "abandoned";
                case LOSS_FORCED, ENDED_BY_STAFF -> "forced";
                default -> "fail";
            },
            run.resolvedTierConfig().effectiveRunLevel(),
            Math.max(0, run.resolvedTierConfig().dungeonTimeSeconds()),
            runSettings.baseLootRolls()));
    }

    @Override
    public int resetCooldowns(@Nullable ArenasApi.InstanceRef instance) {
        int reset = 0;
        for (Map.Entry<BlockPos, Integer> entry : instanceCooldownTimers.entrySet()) {
            BlockPos pos = entry.getKey();
            if (entry.getValue() > 1 && (instance == null || instanceRef(pos).equals(instance))) {
                entry.setValue(1);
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
        broadcastPlayerSnapshots();
        syncAdminViewers();
    }

    /**
     * Sends the admin screens showing this controller ({@link AdminScreens#viewers}) its current
     * data. The data is the same for every viewer, so it is built once, and not at all when no
     * admin screen is open.
     */
    public void syncAdminViewers() {
        List<ServerPlayer> viewers = AdminScreens.viewers(this);
        if (viewers.isEmpty()) {
            return;
        }
        DungeonControllerAdminSnapshotPayload payload =
            new DungeonControllerAdminSnapshotPayload(DungeonControllerAdminMenuProvider.data(this));
        for (ServerPlayer viewer : viewers) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(viewer, payload);
        }
    }

    public Map<BlockPos, Integer> getInstanceCooldownTimers() {
        return Collections.unmodifiableMap(instanceCooldownTimers);
    }

    public Set<BlockPos> getPendingInstanceRemovals() {
        return Collections.unmodifiableSet(pendingInstanceRemovals);
    }

    public Map<DifficultyTier, List<LeaderboardEntry>> getLeaderboards() {
        Map<DifficultyTier, List<LeaderboardEntry>> copy = new EnumMap<>(DifficultyTier.class);
        for (Map.Entry<DifficultyTier, List<LeaderboardEntry>> entry : leaderboards.entrySet()) {
            copy.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    public List<Lobby> getLobbies() {
        return Collections.unmodifiableList(lobbies);
    }

    public List<PendingInvite> getPendingInvites() {
        return Collections.unmodifiableList(pendingInvites);
    }

    public List<PendingJoinRequest> getPendingJoinRequests() {
        return Collections.unmodifiableList(pendingJoinRequests);
    }

    public Map<BlockPos, DungeonRun> getActiveRuns() {
        return Collections.unmodifiableMap(activeRuns);
    }

    public void setTierConfig(DifficultyTier tier, TierConfig config) {
        tierConfigs.put(tier, config);
        setChanged();
        refreshActivity();
    }

    public boolean setCooldownTicks(int cooldownTicks) {
        if (cooldownTicks < 0) return false;
        this.cooldownTicks = cooldownTicks;
        setChanged();
        return true;
    }

    public boolean setCloseTimerSeconds(int closeTimerSeconds) {
        if (closeTimerSeconds <= 0) return false;
        this.closeTimerSeconds = closeTimerSeconds;
        setChanged();
        return true;
    }

    public boolean setRespawnTimeTicks(int ticks) {
        if (ticks < 0) return false;
        this.respawnTimeTicks = ticks;
        setChanged();
        return true;
    }

    public boolean setDeathTimePenaltyTicks(int ticks) {
        if (ticks < 0) return false;
        this.deathTimePenaltyTicks = ticks;
        setChanged();
        return true;
    }

    public boolean setMaxPartySize(int maxPartySize) {
        if (maxPartySize < 1 || maxPartySize > 16) return false;
        this.maxPartySize = maxPartySize;
        setChanged();
        return true;
    }

    public boolean setInviteExpiryTicks(int ticks) {
        if (ticks <= 0) return false;
        this.inviteExpiryTicks = ticks;
        setChanged();
        return true;
    }

    public boolean setDisconnectGraceTicks(int ticks) {
        if (ticks < 0) return false;
        this.disconnectGraceTicks = ticks;
        setChanged();
        return true;
    }

    public boolean setLobbyOfflineTimeoutTicks(int ticks) {
        if (ticks < 0) return false;
        this.lobbyOfflineTimeoutTicks = ticks;
        setChanged();
        return true;
    }

    public double getHpScalePerPlayer() {
        return hpScalePerPlayer;
    }

    /** Per-player mob HP scale factor: each player beyond the first adds {@code scale} × base HP. 0 disables. */
    public boolean setHpScalePerPlayer(double scale) {
        if (scale < 0.0 || scale > 100.0) return false;
        this.hpScalePerPlayer = scale;
        setChanged();
        return true;
    }

    /**
     * The mob HP multiplier for a party of the given size: {@code 1 + (players - 1) * scale}.
     * A solo party (or a disabled scale) always yields 1.0.
     */
    public double resolvePartyHealthMultiplier(int partySize) {
        if (hpScalePerPlayer <= 0.0) return 1.0;
        return 1.0 + Math.max(0, partySize - 1) * hpScalePerPlayer;
    }

    /** Mark dirty for saving and push a block update so clients (selection overlay) refresh. */
    private void markDirtyAndSync() {
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    public boolean addInstance(BlockPos pos, ResourceKey<Level> dimension) {
        if (instances.contains(pos)) return false;
        instances.add(pos);
        instanceDimensions.put(pos, dimension);
        markDirtyAndSync();
        net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this); // instance links are part of the snapshot
        return true;
    }

    /** The dimension the given instance's DBS lives in; falls back to this controller's own dimension. */
    public ResourceKey<Level> getInstanceDimension(BlockPos pos) {
        ResourceKey<Level> dim = instanceDimensions.get(pos);
        if (dim != null) return dim;
        return level instanceof ServerLevel serverLevel ? serverLevel.dimension() : Level.OVERWORLD;
    }

    public boolean removeInstance(BlockPos pos) {
        if (!instances.contains(pos)) return false;
        if (pendingInstanceRemovals.contains(pos)) {
            pendingInstanceRemovals.remove(pos);
            markDirtyAndSync();
            return true;
        }
        if (isInstanceInActiveRun(pos)) {
            pendingInstanceRemovals.add(pos);
            markDirtyAndSync();
            return true;
        }
        boolean removed = instances.remove(pos);
        if (removed) {
            instanceDimensions.remove(pos);
            markDirtyAndSync();
            net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
        }
        return removed;
    }

    /** Move an instance one slot up ({@code direction < 0}) or down ({@code direction > 0}) within the pool. */
    public boolean moveInstance(BlockPos pos, int direction) {
        int from = instances.indexOf(pos);
        if (from < 0) return false;
        int to = from + Integer.signum(direction);
        if (to == from || to < 0 || to >= instances.size()) return false;
        instances.add(to, instances.remove(from));
        markDirtyAndSync();
        return true;
    }

    private boolean isInstanceInActiveRun(BlockPos pos) {
        return activeRuns.containsKey(pos);
    }

    public void startInstanceCooldown(BlockPos pos) {
        instanceCooldownTimers.put(pos, net.ledok.arenas_ld.util.CooldownClock.aligned(cooldownTicks, level,
            level != null && cooldownsCountedAt == level.getGameTime()));
        setChanged();
    }

    void decrementInstanceCooldown(BlockPos pos) {
        Integer current = instanceCooldownTimers.get(pos);
        if (current == null) return;
        if (current <= 1) {
            instanceCooldownTimers.remove(pos);
        } else {
            instanceCooldownTimers.put(pos, current - 1);
        }
        setChanged();
    }

    void clearInstanceCooldown(BlockPos pos) {
        instanceCooldownTimers.remove(pos);
        setChanged();
    }

    /** Sends a system message to every online member of the lobby. */
    public void notifyLobbyMembers(Lobby lobby, net.minecraft.network.chat.Component message) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        for (UUID memberUuid : lobby.members()) {
            ServerPlayer player = serverLevel.getServer().getPlayerList().getPlayer(memberUuid);
            if (player != null) {
                player.sendSystemMessage(message);
            }
        }
    }

    /**
     * {@link #notifyLobbyMembers(Lobby, Component)} plus the same line in the footer of the members' open lobby screen
     * (4.47.0): a Start or Ready that didn't go through says why where it was clicked, not only in chat.
     */
    public void notifyLobbyMembers(Lobby lobby, net.minecraft.network.chat.Component message, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity severity) {
        notifyLobbyMembers(lobby, message);
        if (level instanceof ServerLevel serverLevel) {
            net.ledok.arenas_ld.packet.LobbyNoticePayload.toMembers(serverLevel.getServer(), lobby, message, severity);
        }
    }

    /**
     * Records a win time, keeping only each player's best time and the top {@value #MAX_LEADERBOARD_ENTRIES}, and
     * returns where it landed (4.47.0: the win line names a new best or the player's place).
     */
    public net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement addLeaderboardEntry(DifficultyTier tier, LeaderboardEntry entry) {
        List<LeaderboardEntry> list = leaderboards.computeIfAbsent(tier, unused -> new ArrayList<>());
        net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement placement =
            net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement.record(list, entry, MAX_LEADERBOARD_ENTRIES);
        setChanged();
        return placement;
    }

    /** {@code placement} with the rank read from this tier's board now, after every teammate of the win was recorded. */
    public net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement finalPlacement(DifficultyTier tier, String name,
                                                                              net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement placement) {
        return placement.rankedOn(leaderboards.getOrDefault(tier, List.of()), name);
    }

    void clearPendingRemoval(BlockPos pos) {
        pendingInstanceRemovals.remove(pos);
        setChanged();
    }

    public void executePendingRemoval(BlockPos pos) {
        pendingInstanceRemovals.remove(pos);
        instances.remove(pos);
        instanceDimensions.remove(pos);
        setChanged();
        net.ledok.arenas_ld.activity.SettingsSnapshots.changed(this);
    }

    void addLobby(Lobby lobby) {
        lobbyOfflineSinceTicks.remove(lobby.lobbyId());
        lobbies.add(lobby);
        setChanged();
    }

    void replaceLobby(Lobby lobby) {
        for (int i = 0; i < lobbies.size(); i++) {
            if (lobbies.get(i).lobbyId().equals(lobby.lobbyId())) {
                lobbyOfflineSinceTicks.remove(lobby.lobbyId());
                lobbies.set(i, lobby);
                setChanged();
                return;
            }
        }
    }

    void removeLobby(UUID lobbyId) {
        lobbyOfflineSinceTicks.remove(lobbyId);
        boolean removed = lobbies.removeIf(lobby -> lobby.lobbyId().equals(lobbyId));
        queuedLobbyIds.remove(lobbyId);
        removeJoinRequestsForLobby(lobbyId);
        if (removed) {
            setChanged();
        }
    }

    void addInvite(PendingInvite invite) {
        pendingInvites.add(invite);
        setChanged();
    }

    void removeInvite(UUID lobbyId, UUID invitedUuid) {
        boolean removed = pendingInvites.removeIf(invite ->
            invite.lobbyId().equals(lobbyId) && invite.invitedUuid().equals(invitedUuid));
        if (removed) {
            setChanged();
        }
    }

    void addJoinRequest(PendingJoinRequest request) {
        pendingJoinRequests.add(request);
        setChanged();
    }

    void removeJoinRequest(UUID lobbyId, UUID requesterUuid) {
        boolean removed = pendingJoinRequests.removeIf(req ->
            req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(requesterUuid));
        if (removed) {
            setChanged();
        }
    }

    private void removeJoinRequestsForPlayer(UUID requesterUuid) {
        if (pendingJoinRequests.removeIf(req -> req.requesterUuid().equals(requesterUuid))) {
            setChanged();
        }
    }

    private void removeJoinRequestsForLobby(UUID lobbyId) {
        if (pendingJoinRequests.removeIf(req -> req.lobbyId().equals(lobbyId))) {
            setChanged();
        }
    }

    public Optional<UUID> createLobby(ServerPlayer player) {
        UUID playerUuid = player.getUUID();
        // Busy (BusyLib, e.g. a tutorial, or a run): say why, like the raid and arena screens. Another lobby is
        // left below, once the new one can be made.
        if (BusyStateCompat.isBusy(playerUuid)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.already_in_party").withStyle(ChatFormatting.RED));
            return Optional.empty();
        }
        DifficultyTier defaultTier = defaultEnabledTier();
        if (defaultTier == null) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.lobby.no_tiers_enabled"));
            return Optional.empty();
        }
        defaultTier = firstEnterableTier(player, defaultTier);
        if (defaultTier == null) {
            return Optional.empty();
        }

        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, playerUuid, null)) {
            return Optional.empty();
        }
        UUID lobbyId = UUID.randomUUID();
        String playerName = player.getGameProfile().getName();
        Set<UUID> members = new HashSet<>();
        members.add(playerUuid);
        Map<UUID, String> memberNames = new HashMap<>();
        memberNames.put(playerUuid, playerName);
        Lobby lobby = new Lobby(
            lobbyId,
            playerUuid,
            playerName,
            members,
            memberNames,
            Set.of(),
            defaultTier,
            false,
            LobbyVisibility.PUBLIC,
            LobbyStatus.FORMING,
            player.serverLevel().getGameTime()
        );
        addLobby(lobby);
        return Optional.of(lobbyId);
    }

    public boolean invitePlayer(ServerPlayer inviter, UUID inviteeUuid) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(inviter.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(inviter.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN) return false;
        // 4.61.0 (audit M2): only an online player can be invited, as raids and arenas check; before, any UUID
        // got a saved invite.
        if (inviter.server.getPlayerList().getPlayer(inviteeUuid) == null) return false;
        if (BusyStateCompat.isBusy(inviteeUuid)) return false;
        if (lobby.isMember(inviteeUuid)) return false;
        if (lobby.isFull(maxPartySize)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.inviteAllowed(inviter, inviteeUuid, this)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(inviter.server, inviter, inviteeUuid, this, lobby.selectedTier(), false)) return false;

        long now = inviter.serverLevel().getGameTime();
        pendingInvites.removeIf(invite -> invite.expiresAtTick() <= now);
        // 4.61.0 (audit M2): a pending invite for this lobby and player is not sent again (each repeat used to
        // replace it and send the invitee two chat lines), and one lobby holds at most MAX_PENDING_INVITES_PER_LOBBY.
        int lobbyInvites = 0;
        for (PendingInvite existing : pendingInvites) {
            if (!existing.lobbyId().equals(lobby.lobbyId())) continue;
            if (existing.invitedUuid().equals(inviteeUuid)) return false;
            lobbyInvites++;
        }
        if (lobbyInvites >= MAX_PENDING_INVITES_PER_LOBBY) return false;
        PendingInvite invite = new PendingInvite(lobby.lobbyId(), inviteeUuid, inviter.getUUID(), now + inviteExpiryTicks, lobby.selectedTier(), lobby.ownerName());
        addInvite(invite);
        return true;
    }

    public boolean acceptInvite(ServerPlayer invitee, UUID lobbyId) {
        if (BusyStateCompat.isBusy(invitee.getUUID())) {
            invitee.sendSystemMessage(Component.translatable("message.arenas_ld.already_in_party").withStyle(net.minecraft.ChatFormatting.RED));
            return false;
        }
        long now = invitee.serverLevel().getGameTime();
        Optional<PendingInvite> inviteOpt = findInvite(lobbyId, invitee.getUUID());
        if (inviteOpt.isEmpty()) {
            invitee.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.invite_expired_or_not_found",
                "That invite has expired or no longer exists."));
            return false;
        }
        PendingInvite invite = inviteOpt.get();
        if (invite.expiresAtTick() < now) {
            removeInvite(lobbyId, invitee.getUUID());
            invitee.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.invite_expired_or_not_found",
                "That invite has expired or no longer exists."));
            return false;
        }
        Optional<Lobby> lobbyOpt = findLobbyById(lobbyId);
        if (lobbyOpt.isEmpty()) {
            removeInvite(lobbyId, invitee.getUUID());
            invitee.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.invite_expired_or_not_found",
                "That invite has expired or no longer exists."));
            return false;
        }
        Lobby lobby = lobbyOpt.get();
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.isFull(maxPartySize)) {
            invitee.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.lobby.full_or_started",
                "That lobby is full or its run has started."));
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(invitee, this, lobby.selectedTier())) return false;
        if (lobby.isMember(invitee.getUUID())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(invitee.server, invitee.getUUID(), lobbyId)) return false;
        lobby = findLobbyById(lobbyId).orElse(lobby);

        Lobby updated = lobby.withMemberAdded(invitee.getUUID(), invitee.getGameProfile().getName());
        updated = recomputeLobbyReadiness(updated);
        replaceLobby(updated);
        dropPendingOnJoin(invitee.getUUID());
        return true;
    }

    public boolean declineInvite(ServerPlayer invitee, UUID lobbyId) {
        Optional<PendingInvite> invite = findInvite(lobbyId, invitee.getUUID());
        if (invite.isEmpty()) return false;
        removeInvite(lobbyId, invitee.getUUID());
        return true;
    }

    public boolean requestJoin(ServerPlayer requester, UUID lobbyId) {
        UUID requesterUuid = requester.getUUID();
        if (BusyStateCompat.isBusy(requesterUuid)) return false;

        Optional<Lobby> lobbyOpt = findLobbyById(lobbyId);
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (lobby.visibility() != LobbyVisibility.FRIENDS || lobby.isMember(requesterUuid)) return false;
        // Friends-only means friends only: a modified client can ask for any lobby id it saw or guessed.
        if (!net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(requester, lobby, pendingInvites)) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(maxPartySize)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(requester, this, lobby.selectedTier())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(requester, lobby)) return false;

        long now = requester.serverLevel().getGameTime();
        pendingJoinRequests.removeIf(req -> req.expiresAtTick() <= now);
        if (pendingJoinRequests.stream().anyMatch(req ->
            req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(requesterUuid))) {
            return false;
        }

        PendingJoinRequest request = new PendingJoinRequest(
            lobbyId,
            requesterUuid,
            requester.getGameProfile().getName(),
            now + inviteExpiryTicks,
            lobby.selectedTier()
        );
        addJoinRequest(request);
        return true;
    }

    public boolean leaveLobby(ServerPlayer player) {
        return leaveLobby(player.getUUID());
    }

    @Override
    public boolean leaveLobby(UUID playerUuid) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(playerUuid);
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (lobby.status() == LobbyStatus.IN_RUN) return false;

        if (lobby.isOwner(playerUuid)) {
            Optional<Lobby> transferred = transferOrDissolve(lobby, playerUuid);
            if (transferred.isPresent()) {
                replaceLobby(recomputeLobbyReadiness(transferred.get()));
            } else {
                removeLobby(lobby.lobbyId());
            }
        } else {
            replaceLobby(recomputeLobbyReadiness(lobby.withMemberRemoved(playerUuid)));
        }
        dropPendingForLobby(playerUuid, lobby.lobbyId());
        return true;
    }

    public boolean kickFromLobby(ServerPlayer kicker, UUID targetUuid) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(kicker.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(kicker.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN) return false;
        if (kicker.getUUID().equals(targetUuid)) return false;
        if (!lobby.isMember(targetUuid)) return false;

        net.ledok.arenas_ld.packet.LobbyRemovedPayload.kicked(kicker.server, targetUuid, activityId(), lobby.lobbyId());
        replaceLobby(recomputeLobbyReadiness(lobby.withMemberRemoved(targetUuid)));
        dropPendingForLobby(targetUuid, lobby.lobbyId());
        return true;
    }

    /** Whether the builder left this tier selectable in the lobby. */
    private boolean isTierEnabled(DifficultyTier tier) {
        return tierConfigs.getOrDefault(tier, TierConfig.defaultFor(tier)).enabled();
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

    public boolean setLobbyTier(ServerPlayer player, DifficultyTier tier) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(player.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(player.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN) return false;
        if (!isTierEnabled(tier)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, tier)) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withTier(tier)));
        return true;
    }

    /**
     * Hardcore is the {@code hardcore_run} modifier: it goes through {@link #setLobbyModifier} so the config's
     * selectable list and {@code refusePick} apply to it too (a client could otherwise switch on a hardcore that
     * staff turned off for dungeons, and get its reward boost).
     */
    public boolean setLobbyHardcore(ServerPlayer player, boolean hardcore) {
        return setLobbyModifier(player, net.ledok.arenas_ld.rewards.RunModifierCatalog.HARDCORE, hardcore);
    }

    /** The owner switches run modifier {@code id} on or off (one of its exclusive group goes off). */
    public boolean setLobbyModifier(ServerPlayer player, String id, boolean on) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(player.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(player.getUUID()) || lobby.status() == LobbyStatus.IN_RUN) return false;
        if (on && !net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("dungeon").containsKey(id)) return false;
        if (on && net.ledok.arenas_ld.rewards.RunModifierCatalog.refusePick(player, id, lobby.modifiers())) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withModifier(id, on, net.ledok.arenas_ld.rewards.RunModifierCatalog.sameGroup(id))));
        return true;
    }

    public boolean setLobbyVisibility(ServerPlayer player, LobbyVisibility v) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(player.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(player.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN) return false;
        replaceLobby(net.ledok.arenas_ld.activity.LobbySettingsChange.apply(player.server, lobby, lobby.withVisibility(v)));
        return true;
    }

    public boolean toggleReady(ServerPlayer player) {
        UUID playerUuid = player.getUUID();
        Optional<Lobby> lobbyOpt = findLobbyByMember(playerUuid);
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (lobby.status() == LobbyStatus.IN_RUN) return false;
        if (!lobby.readyMembers().contains(playerUuid) && refuseReadyWithoutRental(player, lobby)) return false;

        Lobby updated = lobby.readyMembers().contains(playerUuid)
            ? lobby.withUnready(playerUuid)
            : lobby.withReady(playerUuid);
        replaceLobby(recomputeLobbyReadiness(updated));
        // No longer ready to start: out of the queue (a dungeon has no "Leave Queue"), so the others move up.
        if (!updated.allReady() && queuedLobbyIds.remove(lobby.lobbyId())) {
            if (lobby.lobbyId().equals(priorityFrontLobby)) {
                priorityFrontLobby = null;
                priorityFrontSinceTick = -1L;
            }
            notifyLobbyMembers(updated, Component.translatableWithFallback("message.arenas_ld.lobby.left_queue",
                "Your lobby left the queue. The party stays together."), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            setChanged();
        }
        return true;
    }

    /** "Rental kits only": a member can't get ready before picking a rental build (told why). */
    private boolean refuseReadyWithoutRental(ServerPlayer player, Lobby lobby) {
        if (!net.ledok.arenas_ld.util.RunRentals.required(this)
            || net.ledok.arenas_ld.util.RunRentals.hasPick(player.getUUID(), lobby)) {
            return false;
        }
        Component pickFirst = Component.translatable("message.arenas_ld.rental.pick_first")
            .withStyle(net.minecraft.ChatFormatting.RED);
        player.displayClientMessage(pickFirst, false);
        net.ledok.arenas_ld.packet.LobbyNoticePayload.send(player, lobby, pickFirst, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
        return true;
    }

    public Optional<BlockPos> startRun(ServerPlayer player) {
        return startRun(player, null, false);
    }

    /**
     * {@link #startRun(ServerPlayer)} with options: {@code preferred} is taken when it's free (the instance a start
     * countdown loaded); {@code checkOnly} does every check and the queueing but leaves the lobby in place (the
     * countdown's start).
     */
    public Optional<BlockPos> startRun(ServerPlayer player, @Nullable BlockPos preferred, boolean checkOnly) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(player.getUUID());
        if (lobbyOpt.isEmpty()) return Optional.empty();
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(player.getUUID())) return Optional.empty();
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return Optional.empty();
        if (net.ledok.arenas_ld.util.RunPreparation.isPreparing(lobby.lobbyId())) return Optional.empty();
        // These used to return quietly ("Start did nothing"): the party now hears why.
        if (lobby.members().size() > maxPartySize) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true,
                net.ledok.arenas_ld.activity.StartDiagnostics.Reason.PARTY_TOO_LARGE, lobby.members().size(), maxPartySize);
            return Optional.empty();
        }
        if (!lobby.allReady()) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true,
                net.ledok.arenas_ld.activity.StartDiagnostics.Reason.NOT_READY);
            return Optional.empty();
        }
        String offline = firstOfflineMember(player, lobby);
        if (offline != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.refuse(this, lobby, lobby.members(), true,
                net.ledok.arenas_ld.activity.StartDiagnostics.Reason.MEMBER_OFFLINE, offline);
            return Optional.empty();
        }
        net.minecraft.network.chat.Component deadLine = net.ledok.arenas_ld.util.RunPreparation.deadMember(player.server, lobby);
        if (deadLine != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, deadLine);
            notifyLobbyMembers(lobby, deadLine, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return Optional.empty();
        }
        // A member who got busy elsewhere after joining (a duel, the tutorial) would be teleported out of it.
        String busy = net.ledok.arenas_ld.util.RunPreparation.busyMember(lobby);
        if (busy != null) {
            Component busyLine = Component.translatableWithFallback("message.arenas_ld.lobby.member_busy",
                "Can't start: %s is busy with another activity.", busy);
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, busyLine);
            notifyLobbyMembers(lobby, busyLine, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return Optional.empty();
        }
        // The builder may have disabled the tier while the lobby was forming.
        if (!isTierEnabled(lobby.selectedTier())) {
            Component tierOff = Component.translatable("message.arenas_ld.lobby.tier_disabled");
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, tierOff);
            notifyLobbyMembers(lobby, tierOff, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return Optional.empty();
        }
        Component refusal = net.ledok.arenas_ld.activity.EntryGates.partyRefusal(player.server, lobby, this, lobby.selectedTier());
        if (refusal != null) {
            net.ledok.arenas_ld.activity.StartDiagnostics.record(this, refusal);
            notifyLobbyMembers(lobby, refusal, net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.ERROR);
            return Optional.empty();
        }

        boolean held = preferred != null && instanceAvailable(preferred);
        Optional<BlockPos> available = held ? Optional.of(preferred) : firstAvailableInstance();
        // A countdown that held its instance was first in line when it began: lobbies queued since wait behind it.
        boolean isFront = held || queuedLobbyIds.isEmpty() || queuedLobbyIds.get(0).equals(lobby.lobbyId());

        // No free instance, or other lobbies are ahead in line → queue this lobby and report.
        if (available.isEmpty() || !isFront) {
            if (!queuedLobbyIds.contains(lobby.lobbyId())) {
                queuedLobbyIds.add(lobby.lobbyId());
            }
            int position = queuedLobbyIds.indexOf(lobby.lobbyId()) + 1;
            if (available.isEmpty()) {
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby.queued",
                    position, formatDuration(getEstimatedWaitSeconds())), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            } else {
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby.queue_position", position), net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.INFO);
            }
            setChanged();
            return Optional.empty();
        }

        if (checkOnly) {
            return available;
        }
        holdForPreparation(lobby.lobbyId(), available.orElseThrow());
        return available;
    }

    /** Instances held by a lobby's start countdown (lobby id → instance), not saved: free but not offered. */
    private final Map<UUID, BlockPos> preparing = new HashMap<>();

    /** Holds {@code instancePos} for {@code lobbyId}'s start countdown (null lets go). */
    public void holdForPreparation(UUID lobbyId, @Nullable BlockPos instancePos) {
        if (instancePos == null) {
            preparing.remove(lobbyId);
        } else {
            preparing.put(lobbyId, instancePos.immutable());
        }
    }

    public void finishLaunch(UUID lobbyId, boolean started) {
        holdForPreparation(lobbyId, null);
        if (started) {
            queuedLobbyIds.remove(lobbyId);
            removeLobby(lobbyId);
        }
    }

    @Override
    public boolean holdsInstance(net.ledok.arenas_ld.activity.InstanceKey instance) {
        DungeonRun run = activeRuns.get(instance.pos());
        return (run != null && run.dbsDimension().equals(instance.dimension()))
            || (preparing.containsValue(instance.pos()) && getInstanceDimension(instance.pos()).equals(instance.dimension()));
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

    private boolean hasFreeInstance() {
        return firstAvailableInstance().isPresent();
    }

    /** Estimated ticks until the soonest instance becomes free (run remaining + cooldown, or current cooldown). */
    public int estimateWaitTicks() {
        int min = Integer.MAX_VALUE;
        for (BlockPos pos : instances) {
            if (pendingInstanceRemovals.contains(pos)) continue;
            int untilFree;
            DungeonRun run = activeRuns.get(pos);
            Integer cooldown = instanceCooldownTimers.get(pos);
            if (run != null) {
                int remaining = run.phase() == DungeonPhase.CLOSING ? run.closeTimerTicks() : run.dungeonTimerTicks();
                untilFree = Math.max(0, remaining) + cooldownTicks;
            } else if (cooldown != null && cooldown > 0) {
                untilFree = cooldown;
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

    /** 1-based queue position for the given player's lobby, or 0 if not queued. */
    public int getQueuePosition(UUID playerUuid) {
        Optional<Lobby> lobby = findLobbyByMember(playerUuid);
        if (lobby.isEmpty()) return 0;
        int idx = queuedLobbyIds.indexOf(lobby.get().lobbyId());
        return idx < 0 ? 0 : idx + 1;
    }

    /** Notifies the front queued lobby when an instance frees up (does not auto-start). */
    private void notifyFrontOfQueue() {
        if (queuedLobbyIds.isEmpty() || !hasFreeInstance() || !(level instanceof ServerLevel serverLevel)) {
            return;
        }
        // Drop stale heads (lobby disbanded/removed) before notifying.
        while (!queuedLobbyIds.isEmpty() && findLobbyById(queuedLobbyIds.get(0)).isEmpty()) {
            queuedLobbyIds.remove(0);
        }
        if (queuedLobbyIds.isEmpty()) {
            return;
        }
        Lobby front = findLobbyById(queuedLobbyIds.get(0)).orElse(null);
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
     * Per-tick queue priority management. While an instance is free, the front lobby has
     * {@link #QUEUE_PRIORITY_TIMEOUT_TICKS} to start; if it doesn't, priority rotates to the next
     * lobby (the laggard goes to the back). Notifications fire on each hand-off.
     */
    private void tickQueuePriority(ServerLevel serverLevel) {
        // Drop stale heads (disbanded/removed lobbies).
        while (!queuedLobbyIds.isEmpty() && findLobbyById(queuedLobbyIds.get(0)).isEmpty()) {
            queuedLobbyIds.remove(0);
            setChanged();
        }
        if (serverLevel.getGameTime() % 20 == 0) {
            tickQueueDiagnostics(serverLevel);
        }
        if (queuedLobbyIds.isEmpty() || !hasFreeInstance()) {
            priorityFrontLobby = null;
            priorityFrontSinceTick = -1L;
            return;
        }

        long now = serverLevel.getGameTime();
        UUID front = queuedLobbyIds.get(0);

        // A new lobby just gained priority (instance freed, or the previous front rotated/launched).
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

        // Timed out without starting.
        if (queuedLobbyIds.size() > 1) {
            UUID demoted = queuedLobbyIds.remove(0);
            queuedLobbyIds.add(demoted);
            findLobbyById(demoted).ifPresent(lobby ->
                notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.lobby.priority_lost").withStyle(net.minecraft.ChatFormatting.YELLOW),
                    net.ledok.arenas_ld.packet.LobbyNoticePayload.Severity.WARN));
            priorityFrontLobby = null; // next tick promotes + notifies the new front
            priorityFrontSinceTick = -1L;
            setChanged();
            broadcastPlayerSnapshots();
        } else {
            // Only one lobby waiting: reminded once, then it keeps its turn in silence.
            priorityFrontSinceTick = now;
            if (!frontReminded) {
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
        List<Lobby> queued = queuedLobbyIds.stream().distinct().map(this::findLobbyById)
            .flatMap(Optional::stream).toList();
        List<net.ledok.arenas_ld.activity.StartDiagnostics.Slot> slots = new ArrayList<>(instances.size());
        for (BlockPos pos : instances) {
            net.ledok.arenas_ld.activity.StartDiagnostics.Slot slot;
            if (pendingInstanceRemovals.contains(pos)) {
                slot = net.ledok.arenas_ld.activity.StartDiagnostics.Slot.REMOVING;
            } else if (isInstanceInActiveRun(pos)) {
                slot = net.ledok.arenas_ld.activity.StartDiagnostics.Slot.RUNNING;
            } else if (instanceCooldownTimers.getOrDefault(pos, 0) > 0) {
                slot = net.ledok.arenas_ld.activity.StartDiagnostics.Slot.COOLDOWN;
            } else if (!instanceAvailable(pos)) {
                slot = net.ledok.arenas_ld.activity.StartDiagnostics.Slot.HELD; // a countdown or another activity
            } else {
                slot = net.ledok.arenas_ld.activity.StartDiagnostics.Slot.FREE;
            }
            slots.add(slot);
        }
        net.ledok.arenas_ld.activity.StartDiagnostics.queueTick(this, serverLevel, queued, slots);
    }

    /** Pushes the player-facing controller snapshot to all online players (live queue/lobby UI). */
    private void broadcastPlayerSnapshots() {
        if (!(level instanceof ServerLevel serverLevel) || serverLevel.getServer() == null) {
            return;
        }
        for (ServerPlayer target : net.ledok.arenas_ld.activity.LobbyScreens.viewers(this)) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(target,
                new net.ledok.arenas_ld.dungeon.packet.DungeonControllerSnapshotPayload(getScreenOpeningData(target)));
        }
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

    public boolean joinLobby(ServerPlayer player, UUID lobbyId) {
        if (BusyStateCompat.isBusy(player.getUUID())) return false;
        Optional<Lobby> lobbyOpt = findLobbyById(lobbyId);
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (lobby.visibility() != LobbyVisibility.PUBLIC) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(maxPartySize)) return false;
        if (!net.ledok.arenas_ld.activity.EntryGates.allow(player, this, lobby.selectedTier())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyLevels.allow(player, lobby)) return false;
        if (lobby.isMember(player.getUUID())) return false;
        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(player.server, player.getUUID(), lobbyId)) return false;
        lobby = findLobbyById(lobbyId).orElse(lobby);

        Lobby updated = recomputeLobbyReadiness(lobby.withMemberAdded(player.getUUID(), player.getGameProfile().getName()));
        replaceLobby(updated);
        dropPendingOnJoin(player.getUUID());
        return true;
    }

    public boolean acceptJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(owner.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(owner.getUUID())) return false;
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) return false;
        if (lobby.isFull(maxPartySize)) return false;

        Optional<PendingJoinRequest> requestOpt = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (requestOpt.isEmpty()) return false;
        PendingJoinRequest request = requestOpt.get();
        long now = owner.serverLevel().getGameTime();
        if (request.expiresAtTick() < now) {
            removeJoinRequest(lobby.lobbyId(), requesterUuid);
            return false;
        }
        if (lobby.isMember(requesterUuid)) {
            removeJoinRequest(lobby.lobbyId(), requesterUuid);
            return false;
        }
        if (BusyStateCompat.isBusy(requesterUuid)) {
            removeJoinRequest(lobby.lobbyId(), requesterUuid);
            return false;
        }
        if (!net.ledok.arenas_ld.activity.EntryGates.allowOther(owner.server, owner, requesterUuid, this, lobby.selectedTier(), true)) {
            removeJoinRequest(lobby.lobbyId(), requesterUuid);
            return false;
        }

        if (!net.ledok.arenas_ld.activity.LobbyMembership.leaveOthers(owner.server, requesterUuid, lobby.lobbyId())) {
            removeJoinRequest(lobby.lobbyId(), requesterUuid);
            return false;
        }
        lobby = findLobbyById(lobby.lobbyId()).orElse(lobby);
        Lobby updated = lobby.withMemberAdded(requesterUuid, request.requesterName());
        updated = recomputeLobbyReadiness(updated);
        replaceLobby(updated);
        dropPendingOnJoin(requesterUuid);
        return true;
    }

    public boolean declineJoinRequest(ServerPlayer owner, UUID requesterUuid) {
        Optional<Lobby> lobbyOpt = findLobbyByMember(owner.getUUID());
        if (lobbyOpt.isEmpty()) return false;
        Lobby lobby = lobbyOpt.get();
        if (!lobby.isOwner(owner.getUUID())) return false;
        Optional<PendingJoinRequest> req = findJoinRequest(lobby.lobbyId(), requesterUuid);
        if (req.isEmpty()) return false;
        removeJoinRequest(lobby.lobbyId(), requesterUuid);
        return true;
    }

    /** The name of the first member who is offline, or null when everyone is online. */
    private static @Nullable String firstOfflineMember(ServerPlayer sourcePlayer, Lobby lobby) {
        for (UUID memberUuid : lobby.members()) {
            if (sourcePlayer.serverLevel().getServer().getPlayerList().getPlayer(memberUuid) == null) {
                return lobby.memberNames().getOrDefault(memberUuid, memberUuid.toString());
            }
        }
        return null;
    }

    private Optional<BlockPos> firstAvailableInstance() {
        for (BlockPos pos : instances) {
            if (instanceAvailable(pos)) {
                return Optional.of(pos);
            }
        }
        return Optional.empty();
    }

    private boolean instanceAvailable(BlockPos pos) {
        return instances.contains(pos) && !pendingInstanceRemovals.contains(pos)
            && instanceCooldownTimers.getOrDefault(pos, 0) <= 0 && !isInstanceInActiveRun(pos)
            && !preparing.containsValue(pos)
            && !net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeldByOther(this,
                new net.ledok.arenas_ld.activity.InstanceKey(getInstanceDimension(pos), pos));
    }

    private Lobby recomputeLobbyReadiness(Lobby lobby) {
        if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) {
            return lobby;
        }
        return lobby.withStatus(lobby.allReady() ? LobbyStatus.READY : LobbyStatus.FORMING);
    }

    private Optional<Lobby> transferOrDissolve(Lobby lobby, UUID leavingOwner) {
        Lobby withoutOwner = lobby.withMemberRemoved(leavingOwner);
        if (withoutOwner.members().isEmpty()) {
            return Optional.empty();
        }
        UUID newOwner = net.ledok.arenas_ld.activity.LobbyOffline.nextOwner(level instanceof ServerLevel sl ? sl.getServer() : null, lobby, leavingOwner);
        return Optional.of(withoutOwner.withOwner(newOwner));
    }

    private Optional<Lobby> findLobbyById(UUID lobbyId) {
        return lobbies.stream().filter(lobby -> lobby.lobbyId().equals(lobbyId)).findFirst();
    }

    private Optional<Lobby> findLobbyByMember(UUID playerUuid) {
        return lobbies.stream().filter(lobby -> lobby.isMember(playerUuid)).findFirst();
    }

    private Optional<PendingInvite> findInvite(UUID lobbyId, UUID invitedUuid) {
        return pendingInvites.stream()
            .filter(invite -> invite.lobbyId().equals(lobbyId) && invite.invitedUuid().equals(invitedUuid))
            .findFirst();
    }

    private Optional<PendingJoinRequest> findJoinRequest(UUID lobbyId, UUID requesterUuid) {
        return pendingJoinRequests.stream()
            .filter(req -> req.lobbyId().equals(lobbyId) && req.requesterUuid().equals(requesterUuid))
            .findFirst();
    }

    private void removeInvitesForPlayer(UUID invitedUuid) {
        List<PendingInvite> toRemove = pendingInvites.stream()
            .filter(invite -> invite.invitedUuid().equals(invitedUuid))
            .toList();
        for (PendingInvite invite : toRemove) {
            removeInvite(invite.lobbyId(), invite.invitedUuid());
        }
    }

    /*
     * Pending invites and join requests follow one rule on every controller (dungeon, raid, arena):
     * joining a lobby drops all of the player's invites and join requests here, since they are in a party now and
     * another owner accepting an old request would pull them out of it; leaving or being kicked drops only the
     * ones for that lobby, so an old invite can't walk a kicked player straight back in while invites from other
     * parties stay usable.
     */
    private void dropPendingOnJoin(UUID playerUuid) {
        removeInvitesForPlayer(playerUuid);
        removeJoinRequestsForPlayer(playerUuid);
    }

    private void dropPendingForLobby(UUID playerUuid, UUID lobbyId) {
        removeInvite(lobbyId, playerUuid);
        removeJoinRequest(lobbyId, playerUuid);
    }

    private boolean isLobbyVisibleTo(Lobby lobby, ServerPlayer player) {
        return switch (lobby.visibility()) {
            case PUBLIC -> true;
            // The owner's friends (relations provider), members and invited players; see friendsLobbyAdmits.
            case FRIENDS -> net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(player, lobby, pendingInvites);
            case PRIVATE -> lobby.isMember(player.getUUID());
        };
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.arenas_ld.dungeon_controller");
    }

    @Override
    public DungeonControllerData getScreenOpeningData(ServerPlayer player) {
        // 4.49.0: the viewer's XP level window per tier, for the lobby's difficulty card.
        net.ledok.arenas_ld.packet.XpWindowPayload.send(player, worldPosition, "dungeon", ordinal -> {
            DifficultyTier tier = DifficultyTier.values()[ordinal];
            return getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier)).effectiveRunLevel();
        });
        UUID playerUuid = player.getUUID();
        List<Lobby> visible = lobbies.stream()
            .filter(lobby -> lobby.status() != LobbyStatus.DISBANDED)
            .filter(lobby -> isLobbyVisibleTo(lobby, player))
            .toList();
        Optional<Lobby> own = lobbies.stream()
            .filter(lobby -> lobby.isMember(playerUuid))
            .findFirst();
        List<PendingInvite> myInvites = pendingInvites.stream()
            .filter(invite -> invite.invitedUuid().equals(playerUuid))
            .toList();
        Optional<Lobby> ownedLobby = lobbies.stream()
            .filter(lobby -> lobby.isOwner(playerUuid))
            .findFirst();
        List<PendingJoinRequest> myJoinRequests = pendingJoinRequests.stream()
            .filter(req -> req.requesterUuid().equals(playerUuid)
                || (ownedLobby.isPresent() && req.lobbyId().equals(ownedLobby.get().lobbyId())))
            .toList();
        Set<UUID> busyPlayers = new HashSet<>();
        if (player.getServer() != null) {
            for (ServerPlayer online : player.getServer().getPlayerList().getPlayers()) {
                if (BusyStateCompat.isBusy(online.getUUID())
                    && net.ledok.arenas_ld.util.InviteCandidates.visibleTo(player, online)) {
                    busyPlayers.add(online.getUUID());
                }
            }
        }
        Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards = new EnumMap<>(DifficultyTier.class);
        for (DifficultyTier tier : DifficultyTier.values()) {
            List<LeaderboardEntry> top = leaderboards.getOrDefault(tier, List.of()).stream()
                .sorted(java.util.Comparator.comparingInt(LeaderboardEntry::timeSeconds))
                .limit(10)
                .toList();
            topLeaderboards.put(tier, top);
        }
        Map<DifficultyTier, Component> locks = lockWatch.locksFor(player, this);
        return new DungeonControllerData(worldPosition, visible, own, myInvites, myJoinRequests, maxPartySize, tierConfigs, player.serverLevel().getGameTime(), busyPlayers, topLeaderboards, getQueuePosition(playerUuid), getEstimatedWaitSeconds(),
            locks, net.ledok.arenas_ld.activity.EntryGates.metRequirements(player, this, locks),
            net.ledok.arenas_ld.rewards.RewardModifiers.lobbyLine(activityId(), own.map(Lobby::modifiers).orElse(Set.of())),
            net.ledok.arenas_ld.rewards.RunModifierOption.forType("dungeon"), runSettings, hpScalePerPlayer);
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, DungeonControllerData> openingDataCodec() {
        return DungeonControllerData.STREAM_CODEC;
    }

    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new DungeonControllerScreenHandler(syncId, playerInventory, this);
    }

    public void startRun(BlockPos dbsPos, DungeonRun run) {
        activeRuns.put(dbsPos, run);
        setChanged();
    }

    public void removeRun(BlockPos dbsPos) {
        activeRuns.remove(dbsPos);
        setChanged();
    }

    public static void tick(Level world, BlockPos pos, BlockState state, DungeonControllerBlockEntity be) {
        if (world.isClientSide || !(world instanceof ServerLevel serverLevel)) {
            return;
        }

        be.ensureChunkForceLoaded(serverLevel);
        if (!be.activityAttached) {
            be.activityAttached = true;
            net.ledok.arenas_ld.activity.ActivityRegistry.attach(be);
        }

        // Cooldowns step once a second (see CooldownClock). Only an instance coming free marks the
        // controller dirty: a save between steps keeps the older remaining time, at worst a little
        // more cooldown after a crash, instead of a chunk rewrite every tick while one cools.
        boolean cooldownStep = net.ledok.arenas_ld.util.CooldownClock.isStep(serverLevel);
        be.cooldownsCountedAt = serverLevel.getGameTime();
        if (!be.instanceCooldownTimers.isEmpty() && (cooldownStep || be.cooldownResetPending)) {
            be.cooldownResetPending = false;
            boolean cooldownEnded = false;
            Iterator<Map.Entry<BlockPos, Integer>> cdIter = be.instanceCooldownTimers.entrySet().iterator();
            while (cdIter.hasNext()) {
                Map.Entry<BlockPos, Integer> entry = cdIter.next();
                int remaining = net.ledok.arenas_ld.util.CooldownClock.advance(entry.getValue(), cooldownStep);
                if (remaining <= 0) {
                    cdIter.remove();
                    cooldownEnded = true;
                } else {
                    entry.setValue(remaining);
                }
            }
            if (cooldownEnded) {
                be.setChanged();
                be.syncAdminViewers(); // an instance is free again
            }
        }
        be.tickQueuePriority(serverLevel);

        long currentTick = serverLevel.getGameTime();
        if (be.pendingInvites.removeIf(invite -> invite.expiresAtTick() <= currentTick)) {
            be.setChanged();
        }
        if (be.pendingJoinRequests.removeIf(req -> req.expiresAtTick() <= currentTick)) {
            be.setChanged();
        }

        be.tickLobbyTimeouts(serverLevel, currentTick);
        // A gate verdict can change on its own (a level-up): re-send those screens.
        for (ServerPlayer viewer : be.lockWatch.changedViewers(be, currentTick)) {
            net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(viewer,
                new net.ledok.arenas_ld.dungeon.packet.DungeonControllerSnapshotPayload(be.getScreenOpeningData(viewer)));
        }

        if (be.activeRuns.isEmpty()) {
            return;
        }
        for (DungeonRun run : new ArrayList<>(be.activeRuns.values())) {
            // The run's DBS may live in a different dimension than this controller; tick it there.
            ServerLevel runLevel = serverLevel.getServer().getLevel(run.dbsDimension());
            ServerLevel tickLevel = runLevel != null ? runLevel : serverLevel;
            // 4.60.4 (audit H2): a failing tick is logged and, if it keeps failing, the run is ended, instead of
            // crashing the server (and again after every restart).
            net.ledok.arenas_ld.util.RunTickGuard.tick("dungeon", run, run.dbsPos().toShortString() + " in "
                + run.dbsDimension().location(), () -> {
                // The run's picked modifiers: mobs spawned this tick get them, its players keep them.
                net.ledok.arenas_ld.util.RunEffects.refresh(serverLevel.getServer(), run.runModifiers(), run.participants());
                // Its live stats: its players carry them, mobs spawned this tick count for it.
                if (run.practice()) {
                    DungeonRunLifecycle.tick(tickLevel, be, run);
                    return;
                }
                net.ledok.arenas_ld.stats.RunStats stats = be.runStats(run);
                net.ledok.arenas_ld.util.RunRentals.tickRun(serverLevel.getServer(), stats);
                if (be.activeRuns.get(run.dbsPos()) != run) return;
                stats.tick(serverLevel.getServer());
                net.ledok.arenas_ld.util.RunEffects.during(run.runModifiers(),
                    () -> net.ledok.arenas_ld.stats.RunStats.during(stats, () -> DungeonRunLifecycle.tick(tickLevel, be, run)));
            }, () -> DungeonRunLifecycle.forceEnd(serverLevel.getServer(), be, run));
        }
        // Run state (timers, phases, participants, return points) changes every tick, yet nothing
        // else marks this chunk unsaved; without this, a restart can bring back stale run state
        // (a player who left listed as ACTIVE, a finished run as RUNNING). Audit L22: marked when that
        // state changes or once a minute (not every tick: each save serializes the runs' stats), and
        // saved at once when a run ends (L17: a crash must not replay the payout); see RunSaveCadence.
        be.saveCadence.afterTick(serverLevel, pos, be.saveSignature());
    }

    /** What a restart must keep of the runs (audit L22, {@link net.ledok.arenas_ld.util.RunSaveCadence}). */
    private net.ledok.arenas_ld.util.RunSaveCadence.Signature saveSignature() {
        var signature = new net.ledok.arenas_ld.util.RunSaveCadence.Signature();
        for (DungeonRun run : activeRuns.values()) {
            signature.run(run.phase(), run.outcome(), run.outcome() != net.ledok.arenas_ld.dungeon.run.DungeonOutcome.IN_PROGRESS,
                run.participants(), run.downedPlayers(), run.disconnectedAt(),
                run.currentRoomIndex(), run.currentRoomPos(), run.startButton(),
                run.proximity() == null ? 0 : run.proximity().saveHash());
        }
        return signature;
    }

    /**
     * Force-load this controller's own chunk (once per session) so its block-entity ticker keeps
     * driving active runs even when the whole party has teleported into a far-away instance and the
     * controller chunk would otherwise unload — which previously froze the run (no spawning, no timer,
     * no death routing) until a server restart.
     */
    private void ensureChunkForceLoaded(ServerLevel serverLevel) {
        if (chunkForceLoaded) return;
        net.ledok.arenas_ld.util.ControllerChunks.hold(serverLevel, worldPosition);
        chunkForceLoaded = true;
    }

    private void tickLobbyTimeouts(ServerLevel serverLevel, long currentTick) {
        // Kept per member. Entries of players who left, and a save's older ones (one per lobby), go.
        if (!lobbyOfflineSinceTicks.isEmpty()
            && lobbyOfflineSinceTicks.keySet().removeIf(id -> lobbies.stream().noneMatch(lobby -> lobby.isMember(id)))) {
            setChanged();
        }
        for (Lobby lobby : List.copyOf(lobbies)) {
            if (lobby.status() == LobbyStatus.IN_RUN || lobby.status() == LobbyStatus.DISBANDED) {
                if (lobbyOfflineSinceTicks.keySet().removeIf(lobby::isMember)) {
                    setChanged();
                }
                continue;
            }
            Lobby left = net.ledok.arenas_ld.activity.LobbyOffline.dropTimedOut(serverLevel.getServer(), lobby,
                lobbyOfflineSinceTicks, currentTick, lobbyOfflineTimeoutTicks);
            if (left == lobby) {
                continue;
            }
            if (left == null) {
                removeLobby(lobby.lobbyId());
                pendingInvites.removeIf(invite -> invite.lobbyId().equals(lobby.lobbyId()));
            } else {
                replaceLobby(recomputeLobbyReadiness(left));
                lobby.members().stream().filter(member -> !left.isMember(member))
                    .forEach(member -> dropPendingForLobby(member, lobby.lobbyId()));
            }
            setChanged();
        }
    }

    private record InstanceCooldown(BlockPos pos, int ticks) {
        static final Codec<InstanceCooldown> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("pos").forGetter(InstanceCooldown::pos),
            Codec.INT.fieldOf("ticks").forGetter(InstanceCooldown::ticks)
        ).apply(i, InstanceCooldown::new));
    }

    /**
     * One registered instance: its DBS position and the dimension that DBS lives in (which may differ
     * from the controller's).
     */
    private record InstanceEntry(BlockPos pos, ResourceKey<Level> dimension) {
        static final Codec<InstanceEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("pos").forGetter(InstanceEntry::pos),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("dimension").forGetter(InstanceEntry::dimension)
        ).apply(i, InstanceEntry::new));
    }

    private record InstanceRunEntry(BlockPos pos, DungeonRun run) {
        static final Codec<InstanceRunEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("pos").forGetter(InstanceRunEntry::pos),
            DungeonRun.CODEC.fieldOf("run").forGetter(InstanceRunEntry::run)
        ).apply(i, InstanceRunEntry::new));
    }

    /** Bundle of misc settings — kept together so the State codec stays under DFU's 16-field group() limit. */
    private record LifecycleTimings(
        int disconnectGraceTicks,
        int lobbyOfflineTimeoutTicks,
        int respawnTimeTicks,
        int deathTimePenaltyTicks,
        double hpScalePerPlayer
    ) {
        static final Codec<LifecycleTimings> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("disconnectGraceTicks", DEFAULT_DISCONNECT_GRACE_TICKS).forGetter(LifecycleTimings::disconnectGraceTicks),
            Codec.INT.lenientOptionalFieldOf("lobbyOfflineTimeoutTicks", DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS).forGetter(LifecycleTimings::lobbyOfflineTimeoutTicks),
            Codec.INT.lenientOptionalFieldOf("respawnTimeTicks", DEFAULT_RESPAWN_TIME_TICKS).forGetter(LifecycleTimings::respawnTimeTicks),
            Codec.INT.lenientOptionalFieldOf("deathTimePenaltyTicks", DEFAULT_DEATH_TIME_PENALTY_TICKS).forGetter(LifecycleTimings::deathTimePenaltyTicks),
            Codec.DOUBLE.lenientOptionalFieldOf("hpScalePerPlayer", DEFAULT_HP_SCALE_PER_PLAYER).forGetter(LifecycleTimings::hpScalePerPlayer)
        ).apply(i, LifecycleTimings::new));

        static final LifecycleTimings DEFAULT = new LifecycleTimings(
            DEFAULT_DISCONNECT_GRACE_TICKS, DEFAULT_LOBBY_OFFLINE_TIMEOUT_TICKS,
            DEFAULT_RESPAWN_TIME_TICKS, DEFAULT_DEATH_TIME_PENALTY_TICKS,
            DEFAULT_HP_SCALE_PER_PLAYER
        );
    }

    private record State(
        List<InstanceEntry> instances,
        Map<DifficultyTier, TierConfig> tierConfigs,
        int cooldownTicks,
        int closeTimerSeconds,
        int maxPartySize,
        int inviteExpiryTicks,
        LifecycleTimings lifecycle,
        List<InstanceCooldown> instanceCooldowns,
        List<InstanceRunEntry> activeRuns,
        List<BlockPos> pendingInstanceRemovals,
        Map<DifficultyTier, List<LeaderboardEntry>> leaderboards,
        List<Lobby> lobbies,
        List<PendingInvite> pendingInvites,
        Map<UUID, Long> lobbyOfflineSinceTicks,
        List<PendingJoinRequest> pendingJoinRequests,
        List<UUID> queuedLobbyIds
    ) {
        // Number and on/off knobs are lenient: a bad value falls back to its default instead of failing the whole
        // State. Lists, maps and ids stay strict, since a silent default there loses data (BrokenSave keeps those).
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            InstanceEntry.CODEC.listOf().fieldOf("instances").forGetter(State::instances),
            Codec.unboundedMap(DifficultyTier.CODEC, TierConfig.CODEC).fieldOf("tierConfigs").forGetter(State::tierConfigs),
            Codec.INT.fieldOf("cooldownTicks").forGetter(State::cooldownTicks),
            Codec.INT.fieldOf("closeTimerSeconds").forGetter(State::closeTimerSeconds),
            Codec.INT.fieldOf("maxPartySize").forGetter(State::maxPartySize),
            Codec.INT.fieldOf("inviteExpiryTicks").forGetter(State::inviteExpiryTicks),
            LifecycleTimings.CODEC.lenientOptionalFieldOf("lifecycle", LifecycleTimings.DEFAULT).forGetter(State::lifecycle),
            InstanceCooldown.CODEC.listOf().fieldOf("instanceCooldowns").forGetter(State::instanceCooldowns),
            InstanceRunEntry.CODEC.listOf().fieldOf("activeRuns").forGetter(State::activeRuns),
            BlockPos.CODEC.listOf().fieldOf("pendingInstanceRemovals").forGetter(State::pendingInstanceRemovals),
            Codec.unboundedMap(DifficultyTier.CODEC, LeaderboardEntry.CODEC.listOf()).fieldOf("leaderboards").forGetter(State::leaderboards),
            Lobby.CODEC.listOf().fieldOf("lobbies").forGetter(State::lobbies),
            PendingInvite.CODEC.listOf().fieldOf("pendingInvites").forGetter(State::pendingInvites),
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, Codec.LONG)
                .optionalFieldOf("lobbyOfflineSinceTicks", Map.of()).forGetter(State::lobbyOfflineSinceTicks),
            PendingJoinRequest.CODEC.listOf().optionalFieldOf("pendingJoinRequests", List.of()).forGetter(State::pendingJoinRequests),
            UUIDUtil.CODEC.listOf().optionalFieldOf("queuedLobbyIds", List.of()).forGetter(State::queuedLobbyIds)
        ).apply(i, State::new));
    }

    /**
     * The State keys holding live run data rather than settings: while a failed save is kept (BrokenSave) these are
     * still saved from memory, so a run that ended isn't restored at the next boot and one started since isn't lost.
     */
    private static final List<String> RUNTIME_STATE_KEYS = List.of("instanceCooldowns", "activeRuns",
        "pendingInstanceRemovals", "leaderboards", "lobbies", "pendingInvites", "lobbyOfflineSinceTicks",
        "pendingJoinRequests", "queuedLobbyIds");

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.saveAdditional(nbt, registries);
        List<InstanceCooldown> cooldowns = instanceCooldownTimers.entrySet().stream()
            .map(e -> new InstanceCooldown(e.getKey(), e.getValue()))
            .toList();
        List<InstanceRunEntry> runs = activeRuns.entrySet().stream()
            .map(e -> new InstanceRunEntry(e.getKey(), e.getValue()))
            .toList();
        State state = new State(
            instanceEntries(),
            tierConfigs,
            cooldownTicks,
            closeTimerSeconds,
            maxPartySize,
            inviteExpiryTicks,
            new LifecycleTimings(disconnectGraceTicks, lobbyOfflineTimeoutTicks, respawnTimeTicks, deathTimePenaltyTicks, hpScalePerPlayer),
            cooldowns,
            runs,
            new ArrayList<>(pendingInstanceRemovals),
            leaderboards,
            lobbies,
            pendingInvites,
            lobbyOfflineSinceTicks,
            pendingJoinRequests,
            new ArrayList<>(queuedLobbyIds)
        );
        java.util.Optional<net.minecraft.nbt.Tag> encoded = State.CODEC.encodeStart(NbtOps.INSTANCE, state)
            .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to save DungeonController at {}: {}", worldPosition, err));
        // A save that failed to load keeps its settings; the runs, lobbies and cooldowns are saved from memory.
        if (!brokenSave.writeTo(nbt, "State", encoded, RUNTIME_STATE_KEYS, null)) {
            encoded.ifPresent(tag -> nbt.put("State", tag));
        }
        nbt.putString("DungeonName", dungeonName);
        breakableBlocks.save(nbt);
        runSettings.save(nbt);
        if (activityId != null) {
            nbt.putString("ActivityId", activityId.toString());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.loadAdditional(nbt, registries);
        settingsLoadFailed = false;
        brokenSave.clear();
        if (nbt.contains("State")) {
            State.CODEC.parse(NbtOps.INSTANCE, nbt.get("State"))
                .resultOrPartial(err -> {
                    settingsLoadFailed = true;
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load DungeonController at {}: {}", worldPosition, err);
                })
                .ifPresent(state -> {
                    brokenSave.markApplied();
                    instances.clear();
                    instanceDimensions.clear();
                    for (InstanceEntry entry : state.instances()) {
                        instances.add(entry.pos());
                        instanceDimensions.put(entry.pos(), entry.dimension());
                    }
                    tierConfigs.clear();
                    tierConfigs.putAll(state.tierConfigs());
                    cooldownTicks = state.cooldownTicks();
                    closeTimerSeconds = state.closeTimerSeconds();
                    maxPartySize = state.maxPartySize();
                    inviteExpiryTicks = state.inviteExpiryTicks();
                    disconnectGraceTicks = state.lifecycle().disconnectGraceTicks();
                    lobbyOfflineTimeoutTicks = state.lifecycle().lobbyOfflineTimeoutTicks();
                    respawnTimeTicks = state.lifecycle().respawnTimeTicks();
                    deathTimePenaltyTicks = state.lifecycle().deathTimePenaltyTicks();
                    hpScalePerPlayer = state.lifecycle().hpScalePerPlayer();
                    instanceCooldownTimers.clear();
                    for (InstanceCooldown c : state.instanceCooldowns()) {
                        instanceCooldownTimers.put(c.pos(), c.ticks());
                    }
                    activeRuns.clear();
                    // On the integrated server the CLIENT-side copy of this BE also runs
                    // loadAdditional (sync packets), and both sides share the JVM-wide
                    // DUNGEON_MANAGER singleton. Registering from the client would overwrite
                    // the server's live run objects with dead deserialized copies (downed
                    // state never ticked, /exit failing). level is null during world-boot
                    // load, which is exactly the server-restart restore case we want.
                    boolean serverSide = level == null || !level.isClientSide;
                    for (InstanceRunEntry runEntry : state.activeRuns()) {
                        activeRuns.put(runEntry.pos(), runEntry.run());
                        if (!serverSide) {
                            continue;
                        }
                        // The manager's player->run map is in-memory only and is rebuilt from
                        // scratch each boot. Without this, after a server restart getRunForPlayer()
                        // returns null for everyone still in a run, so reconnect can't restore or
                        // eject them and they end up stranded inside the dungeon.
                        for (RunParticipant participant : runEntry.run().participants().values()) {
                            if (participant.isEligibleForLoot()) {
                                ArenasLdMod.DUNGEON_MANAGER.registerParticipant(
                                    participant.playerUuid(), runEntry.run());
                            }
                        }
                    }
                    pendingInstanceRemovals.clear();
                    pendingInstanceRemovals.addAll(state.pendingInstanceRemovals());
                    leaderboards.clear();
                    for (Map.Entry<DifficultyTier, List<LeaderboardEntry>> entry : state.leaderboards().entrySet()) {
                        leaderboards.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                    }
                    lobbies.clear();
                    lobbies.addAll(state.lobbies());
                    pendingInvites.clear();
                    pendingInvites.addAll(state.pendingInvites());
                    pendingJoinRequests.clear();
                    pendingJoinRequests.addAll(state.pendingJoinRequests());
                    lobbyOfflineSinceTicks.clear();
                    lobbyOfflineSinceTicks.putAll(state.lobbyOfflineSinceTicks());
                    queuedLobbyIds.clear();
                    queuedLobbyIds.addAll(state.queuedLobbyIds());
                    initializeDefaults();
                });
        } else {
            initializeDefaults();
        }
        dungeonName = nbt.getString("DungeonName");
        breakableBlocks = net.ledok.arenas_ld.util.BreakableBlocks.load(nbt);
        runSettings = net.ledok.arenas_ld.util.RunSettings.load(nbt);
        activityId = nbt.contains("ActivityId") ? net.minecraft.resources.ResourceLocation.tryParse(nbt.getString("ActivityId")) : null;
        loadedWithoutId = activityId == null;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
        // Allowlist (ControllerSyncTag): clients get the instance list; runs, lobbies, invites, tier configs and
        // leaderboards stay on the server. The plain number knobs are required State keys, so they go along.
        State clientState = new State(
            instanceEntries(), Map.of(), cooldownTicks, closeTimerSeconds, maxPartySize, inviteExpiryTicks,
            LifecycleTimings.DEFAULT, List.of(), List.of(), List.of(), Map.of(), List.of(), List.of(), Map.of(),
            List.of(), List.of());
        return net.ledok.arenas_ld.util.ControllerSyncTag.build(State.CODEC, clientState, "DungeonName", dungeonName,
            activityId, worldPosition);
    }

    private List<InstanceEntry> instanceEntries() {
        return instances.stream()
            .map(pos -> new InstanceEntry(pos, getInstanceDimension(pos)))
            .toList();
    }

    @Override
    public void clearRemoved() {
        super.clearRemoved();
        ArenasLdMod.DUNGEON_MANAGER.registerController(this);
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
        for (DungeonRun run : new java.util.ArrayList<>(activeRuns.values())) {
            int calls = 0;
            // First call: a running run is lost (or won/lost already and closing); second: closed.
            while (activeRuns.get(run.dbsPos()) == run && calls++ < 2) {
                net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle.forceEnd(server, this, run);
            }
        }
    }

    @Override
    public void setRemoved() {
        // The chunk stays force-loaded: this also runs when the chunk unloads (every clean stop).
        // Breaking the block lets go of it (DungeonControllerBlock.onRemove).
        super.setRemoved();
        ArenasLdMod.DUNGEON_MANAGER.unregisterController(this);
    }
    @Override
    public boolean createLobbyFor(ServerPlayer player) {
        return createLobby(player).isPresent();
    }

    @Override
    public @org.jetbrains.annotations.Nullable Component applyLobbySettings(ServerPlayer owner,
            @org.jetbrains.annotations.Nullable DifficultyTier tier, java.util.Set<String> modifiers,
            net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility visibility, int minLevel) {
        Lobby lobby = findLobbyByMember(owner.getUUID()).orElse(null);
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
        return getPendingInvites();
    }
}
