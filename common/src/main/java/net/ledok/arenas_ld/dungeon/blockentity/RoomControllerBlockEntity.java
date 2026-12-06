package net.ledok.arenas_ld.dungeon.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.dungeon.screen.RoomControllerData;
import net.ledok.arenas_ld.dungeon.screen.RoomControllerScreenHandler;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.Iterator;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class RoomControllerBlockEntity extends BlockEntity implements ExtendedMenuProvider<RoomControllerData>,
    net.ledok.arenas_ld.util.BrokenSave.Holder, net.ledok.arenas_ld.dungeon.room.RunRoom {

    // ---- Fields ----

    /** The State tag that failed to parse at the last load, written back unchanged until dealt with (see BrokenSave). */
    private final transient net.ledok.arenas_ld.util.BrokenSave brokenSave = new net.ledok.arenas_ld.util.BrokenSave();
    private final List<BlockPos> spawnerOffsets = new ArrayList<>();
    /** Doors: PhaseBlock groups by canonical anchor, direction-free. A door linked by this room
     *  and another room connects them in the {@code RoomGraph}; a door linked only here is a
     *  boundary door (the start room's spawn-side entrance, or a dead end). Legacy saves'
     *  separate entrance list is merged into this on load. */
    private final List<BlockPos> doorOffsets = new ArrayList<>();
    /** Respawn points for this room, relative to the controller. Rooms can be entered from any
     *  door, so several may be placed — entry and downed-player respawns pick the closest one. */
    private final List<BlockPos> respawnOffsets = new ArrayList<>();
    /** The room's run state and wave machine (4.51.0: moved to {@link net.ledok.arenas_ld.dungeon.room.RoomState}, shared with file rooms). */
    private final net.ledok.arenas_ld.dungeon.room.RoomState state = new net.ledok.arenas_ld.dungeon.room.RoomState(new Host());
    /** NBT key of the absolute position the room was saved at, to tell a pasted copy from the original. */
    private static final String SAVED_POS_KEY = "SavedPos";
    private String roomName = "";
    /** Reward granted to each eligible player when this room is cleared. EMPTY = nothing. */
    private RoomRewardConfig roomReward = RoomRewardConfig.EMPTY;
    /** How this room clears. DEFAULT (kill everything) matches pre-objective behavior. */
    private RoomObjectiveConfig objective = RoomObjectiveConfig.DEFAULT;

    // ---- Construction ----

    public RoomControllerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.ROOM_CONTROLLER_BLOCK_ENTITY, pos, state);
    }

    // ---- Getters ----

    public List<BlockPos> getSpawnerPositions() {
        List<BlockPos> absoluteSpawners = new ArrayList<>(spawnerOffsets.size());
        for (BlockPos spawnerOffset : spawnerOffsets) {
            absoluteSpawners.add(worldPosition.offset(spawnerOffset));
        }
        return Collections.unmodifiableList(absoluteSpawners);
    }

    public List<BlockPos> getSpawnerOffsets() {
        return Collections.unmodifiableList(spawnerOffsets);
    }

    public List<BlockPos> getDoorPositions() {
        List<BlockPos> absolute = new ArrayList<>(doorOffsets.size());
        for (BlockPos doorOffset : doorOffsets) {
            absolute.add(worldPosition.offset(doorOffset));
        }
        return Collections.unmodifiableList(absolute);
    }

    public List<BlockPos> getDoorOffsets() {
        return Collections.unmodifiableList(doorOffsets);
    }

    public List<BlockPos> getRespawnPointOffsets() {
        return Collections.unmodifiableList(respawnOffsets);
    }

    public List<BlockPos> getRespawnPositions() {
        List<BlockPos> absolute = new ArrayList<>(respawnOffsets.size());
        for (BlockPos offset : respawnOffsets) {
            absolute.add(worldPosition.offset(offset));
        }
        return Collections.unmodifiableList(absolute);
    }

    /** The respawn position closest to {@code near} (squared block distance), or null if none set. */
    @Nullable
    public BlockPos closestRespawnPos(BlockPos near) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos offset : respawnOffsets) {
            BlockPos absolute = worldPosition.offset(offset);
            double dist = absolute.distSqr(near);
            if (dist < bestDist) {
                bestDist = dist;
                best = absolute;
            }
        }
        return best;
    }

    public Set<UUID> getAliveMobs() {
        return state.aliveMobs();
    }

    /** Live boss-flagged mobs of the current wave (empty when the wave has none). */
    public Set<UUID> getBossMobs() {
        return state.bossMobs();
    }

    public boolean isActivated() {
        return state.activated();
    }

    public boolean isCleared() {
        return state.cleared();
    }

    /** 1-based number of the wave currently in progress, for display. Always 1 for legacy/single-wave rooms. */
    public int getWaveDisplay() {
        return state.waveDisplay();
    }

    /** Total number of waves this room activated with. 1 for legacy/single-wave rooms. */
    public int getTotalWaves() {
        return state.totalWaves();
    }

    /** SURVIVE countdown in ticks, or -1 when no timer is running. */
    public int getSurviveTicksRemaining() {
        return state.surviveTicksRemaining();
    }

    /** Whether this room runs as a REACH_ZONE room now (its zone is set and it's going). */
    public boolean isReachZoneActive() {
        return state.zoneLooping();
    }

    /** REACH_ZONE: active players in the zone at the last check. */
    public int getZoneInside() {
        return state.zoneInside();
    }

    /** REACH_ZONE: active players needed in the zone at once. */
    public int getZoneRequired() {
        return state.zoneRequired();
    }

    /** Designer-facing name for this room, used for the ARMED hint and the DBS rooms list. May be blank. */
    public String getRoomName() {
        return roomName;
    }

    // ---- Admin / Linker operations ----

    /** setChanged() only marks the chunk dirty for saving; linker/admin edits also need to reach
     *  tracking clients immediately so SelectionOverlayRenderer reflects them without a chunk re-track. */
    private void markDirtyAndSync() {
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    public void setRoomName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() > 48) {
            trimmed = trimmed.substring(0, 48);
        }
        if (!this.roomName.equals(trimmed)) {
            this.roomName = trimmed;
            markDirtyAndSync();
        }
    }

    public RoomRewardConfig getRoomReward() {
        return roomReward;
    }

    public void setRoomReward(RoomRewardConfig reward) {
        RoomRewardConfig sanitized = reward == null ? RoomRewardConfig.EMPTY : reward;
        if (!this.roomReward.equals(sanitized)) {
            this.roomReward = sanitized;
            markDirtyAndSync();
        }
    }

    public RoomObjectiveConfig getObjective() {
        return objective;
    }

    public void setObjective(RoomObjectiveConfig newObjective) {
        RoomObjectiveConfig sanitized = newObjective == null ? RoomObjectiveConfig.DEFAULT : newObjective;
        if (!this.objective.equals(sanitized)) {
            this.objective = sanitized;
            markDirtyAndSync();
        }
    }

    /**
     * Takes another room's setup (Dungeon Tool copy-settings mode): the objective (type, timings, protect mob and
     * its attributes, mob cap), the door lock-in share and the clear reward. Left alone: everything positional
     * (linked spawners, doors, respawn points, the protect position, the goal zone corners) and all runtime state
     * (alive mobs, waves, activation, timers). The room name is copied only with {@code withName} (sneak-click).
     * Live instances are not refused (LeDok 2026-11-28): this does not reset or re-arm a live room, so a paste
     * onto a room with a run on it takes effect from its next wave, like any other edit.
     */
    public net.ledok.arenas_ld.util.ConfigCopy copyConfigFrom(RoomControllerBlockEntity source, boolean withName) {
        net.ledok.arenas_ld.util.ConfigCopy copy = new net.ledok.arenas_ld.util.ConfigCopy();
        RoomObjectiveConfig from = source.objective;
        copy.compare("objective", withoutPlaceAndEntry(objective), withoutPlaceAndEntry(from));
        copy.compare("entry_percent", objective.entryPercent(), from.entryPercent());
        RoomObjectiveConfig merged = new RoomObjectiveConfig(from.type(), from.surviveSeconds(),
            from.surviveWaveIntervalSeconds(), from.protectMobId(), from.protectStationary(), objective.protectOffset(),
            List.copyOf(from.protectAttributes()), from.entryPercent(), objective.zoneCornerA(), objective.zoneCornerB(),
            from.maxAliveMobs(), from.autoStart());
        copy.compare("reward", roomReward, source.roomReward);
        this.objective = merged;
        this.roomReward = source.roomReward;
        if (withName) {
            copy.compare("name", roomName, source.roomName);
            this.roomName = source.roomName;
        }
        if (copy.any()) {
            markDirtyAndSync();
        }
        return copy;
    }

    /** An objective with its positions and entry share blanked, to compare only the copied settings. */
    private static RoomObjectiveConfig withoutPlaceAndEntry(RoomObjectiveConfig cfg) {
        return new RoomObjectiveConfig(cfg.type(), cfg.surviveSeconds(), cfg.surviveWaveIntervalSeconds(),
            cfg.protectMobId(), cfg.protectStationary(), Optional.empty(), cfg.protectAttributes(),
            RoomObjectiveConfig.DEFAULT_ENTRY_PERCENT, Optional.empty(), Optional.empty(), cfg.maxAliveMobs(),
            cfg.autoStart());
    }

    /** Absolute PROTECT target spawn position, or {@code null} if none is configured. */
    @Nullable
    public BlockPos getProtectPos() {
        return objective.protectOffset().map(worldPosition::offset).orElse(null);
    }

    /** Sets (or clears, with {@code null}) the PROTECT target spawn position from an absolute position. */
    public void setProtectPos(@Nullable BlockPos absolutePos) {
        setObjective(objective.withProtectOffset(
            Optional.ofNullable(absolutePos).map(pos -> pos.subtract(worldPosition))));
    }

    /**
     * Sets the goal zone from two absolute corners (blocks, inclusive); nulls clear it. A single corner (the
     * other null) is kept while the builder picks the second one.
     */
    public void setZone(@Nullable BlockPos absoluteA, @Nullable BlockPos absoluteB) {
        setObjective(objective.withZone(
            Optional.ofNullable(absoluteA).map(pos -> pos.subtract(worldPosition)),
            Optional.ofNullable(absoluteB).map(pos -> pos.subtract(worldPosition))));
    }

    /** Absolute first zone corner, or null. */
    @Nullable
    public BlockPos getZoneCornerA() {
        return objective.zoneCornerA().map(worldPosition::offset).orElse(null);
    }

    /** Absolute second zone corner, or null. */
    @Nullable
    public BlockPos getZoneCornerB() {
        return objective.zoneCornerB().map(worldPosition::offset).orElse(null);
    }

    /** The goal zone as a box covering both corner blocks, or null when it isn't fully set. */
    @Nullable
    public net.minecraft.world.phys.AABB getZoneBox() {
        BlockPos a = getZoneCornerA();
        BlockPos b = getZoneCornerB();
        if (a == null || b == null) {
            return null;
        }
        return new net.minecraft.world.phys.AABB(
            Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
            Math.max(a.getX(), b.getX()) + 1, Math.max(a.getY(), b.getY()) + 1, Math.max(a.getZ(), b.getZ()) + 1);
    }

    /** Returns true if the spawner was added (false if already present). */
    public boolean addSpawner(BlockPos absolutePos) {
        BlockPos spawnerOffset = absolutePos.subtract(worldPosition);
        if (spawnerOffsets.contains(spawnerOffset)) {
            return false;
        }
        spawnerOffsets.add(spawnerOffset);
        markDirtyAndSync();
        return true;
    }

    /** Toggles the spawner link, like doors: returns true when now linked, false when unlinked. */
    public boolean toggleSpawner(BlockPos absolutePos) {
        if (removeSpawner(absolutePos)) {
            return false;
        }
        addSpawner(absolutePos);
        return true;
    }

    /** Returns true if the spawner was removed (false if not present). */
    public boolean removeSpawner(BlockPos absolutePos) {
        BlockPos spawnerOffset = absolutePos.subtract(worldPosition);
        boolean removed = spawnerOffsets.remove(spawnerOffset);
        if (removed) {
            markDirtyAndSync();
        }
        return removed;
    }

    public void clearSpawners() {
        if (!spawnerOffsets.isEmpty()) {
            spawnerOffsets.clear();
            markDirtyAndSync();
        }
    }

    /** Toggles the exit door containing this phase block; returns true when it is now linked. */
    public boolean toggleDoor(BlockPos absolutePos) {
        return toggleDoorAnchor(doorOffsets, absolutePos);
    }

    /**
     * Doors are stored by their group's canonical anchor, not the block the builder clicked:
     * the clicked phase block is flood-filled to its whole connected door and
     * {@link RoomGraph#canonicalAnchor} picks the representative. Clicking any block of the door —
     * from this room or the one on the other side — therefore resolves to the same stored position.
     * Clicking a block of an already-linked door unlinks the whole door (entries from older saves
     * that stored the clicked block instead of the anchor are matched through the group too).
     */
    private boolean toggleDoorAnchor(List<BlockPos> offsets, BlockPos absolutePos) {
        Set<BlockPos> group = level != null
            ? RoomGraph.expandDoorGroup(level, absolutePos)
            : Set.of(absolutePos);
        boolean wasLinked = offsets.removeIf(offset -> group.contains(worldPosition.offset(offset)));
        if (!wasLinked) {
            offsets.add(RoomGraph.canonicalAnchor(group).subtract(worldPosition));
        }
        markDirtyAndSync();
        return !wasLinked;
    }

    /** Returns true if the door was removed (false if not present). */
    public boolean removeDoor(BlockPos absolutePos) {
        BlockPos doorOffset = absolutePos.subtract(worldPosition);
        boolean removed = doorOffsets.remove(doorOffset);
        if (removed) {
            markDirtyAndSync();
        }
        return removed;
    }

    public void clearDoors() {
        if (!doorOffsets.isEmpty()) {
            doorOffsets.clear();
            markDirtyAndSync();
        }
    }

    /** Returns true if the respawn point was added (false if already present). */
    public boolean addRespawnPointOffset(BlockPos offset) {
        if (respawnOffsets.contains(offset)) {
            return false;
        }
        respawnOffsets.add(offset);
        markDirtyAndSync();
        return true;
    }

    /** Returns true if the respawn point was removed (false if not present). */
    public boolean removeRespawnPointOffset(BlockPos offset) {
        boolean removed = respawnOffsets.remove(offset);
        if (removed) {
            markDirtyAndSync();
        }
        return removed;
    }

    public void clearRespawnPoints() {
        if (!respawnOffsets.isEmpty()) {
            respawnOffsets.clear();
            markDirtyAndSync();
        }
    }

    /**
     * Replaces all respawn points with {@code offsets} (offsets from this controller, duplicates dropped) in one
     * sync: the room copy/paste and its undo (4.48.0).
     */
    public void setRespawnPointOffsets(List<BlockPos> offsets) {
        List<BlockPos> unique = new ArrayList<>(new java.util.LinkedHashSet<>(offsets));
        if (!respawnOffsets.equals(unique)) {
            respawnOffsets.clear();
            for (BlockPos offset : unique) {
                respawnOffsets.add(offset.immutable());
            }
            markDirtyAndSync();
        }
    }

    // ---- Runtime operations: RoomState (4.51.0) ----
    // Package-private so only same-package code can flip activated/cleared flags.

    void markActivated() {
        state.markActivated();
    }

    void markCleared() {
        state.markCleared();
    }

    void clearRuntimeState() {
        state.resetFields();
        setChanged();
    }

    public void trackSpawnedMob(UUID uuid) {
        state.trackSpawnedMob(uuid);
    }

    /** Like {@link #trackSpawnedMob(UUID)}, but also marks the mob as a boss for {@link #refreshAliveMobs}. */
    public void trackBossMob(UUID uuid) {
        state.trackBossMob(uuid);
    }

    void untrackSpawnedMob(UUID uuid) {
        state.untrackSpawnedMob(uuid);
    }

    /** Spawns this room's first wave with the tier's health multiplier (see RoomState#activate). */
    public int activate(ServerLevel world, TierConfig tier) {
        return activate(world, tier, 1.0);
    }

    /** Like {@link #activate(ServerLevel, TierConfig)}, with the per-player HP multiplier on top. */
    public int activate(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.activate(world, tier, partyHealthMultiplier);
    }

    /** Linear runs: a room that can never spawn anything clears (see RoomState#activateOrClearIfEmpty). */
    public int activateOrClearIfEmpty(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.activateOrClearIfEmpty(world, tier, partyHealthMultiplier);
    }

    /** Lock-in rooms: a room that yields 0 mobs clears instead of deferring (see RoomState#activateOrAutoClear). */
    public int activateOrAutoClear(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.activateOrAutoClear(world, tier, partyHealthMultiplier);
    }

    /** Advances the wave machine once per tick; returns newly spawned mobs (see RoomState#tickWaveProgression). */
    public List<UUID> tickWaveProgression(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.tickWaveProgression(world, tier, partyHealthMultiplier);
    }

    /** REACH_ZONE: counts players in the zone and clears the room when enough are in. */
    public void tickReachZone(ServerLevel world, List<ServerPlayer> activePlayers) {
        state.tickReachZone(world, activePlayers);
    }

    /** UUID of the alive protect target, or {@code null}. The lifecycle uses it for team assignment. */
    @Nullable
    public UUID getProtectTargetUuid() {
        return state.protectTargetUuid();
    }

    /** True exactly once after the protect target is found dead; reading it resets the flag. */
    public boolean pollProtectTargetDied() {
        return state.pollProtectTargetDied();
    }

    /** Protect target health as 0–100, or -1 when no target is alive/tracked. */
    public int getProtectTargetHealthPercent(ServerLevel world) {
        return state.protectTargetHealthPercent(world);
    }

    /** True exactly once after a between-wave countdown starts; reading it resets the flag. */
    public boolean pollWaveCountdownStarted() {
        return state.pollWaveCountdownStarted();
    }

    /** Configured spawn positions of the given wave, for client-side telegraphing. */
    public List<BlockPos> getWaveSpawnPositions(ServerLevel world, int waveNumber) {
        return state.waveSpawnPositions(world, waveNumber);
    }

    /** Spawn positions of the first wave that will actually fire on activation. */
    public List<BlockPos> getFirstWaveSpawnPositions(ServerLevel world) {
        return state.firstWaveSpawnPositions(world);
    }

    /** Spawn positions of the next configured wave (see RoomState#upcomingWaveSpawnPositions). */
    public List<BlockPos> getUpcomingWaveSpawnPositions(ServerLevel world) {
        return state.upcomingWaveSpawnPositions(world);
    }

    /**
     * Despawn any alive mobs this room spawned, clear runtime state, close the door.
     * Idempotent: safe to call on a not-yet-activated or already-reset room.
     */
    public void reset(ServerLevel world) {
        state.reset(world);
        closeAllDoors(world);
    }

    /**
     * Open all of the room's doors fully (invisible). Legacy (linear) path: doors there are
     * plain "opens on clear" exits with no graph semantics.
     */
    public void openDoor(ServerLevel world) {
        for (BlockPos doorOffset : doorOffsets) {
            setDoorState(world, worldPosition.offset(doorOffset), false, false);
        }
    }

    /** Close every door of this room. Called on lock-in and reset. */
    public void closeAllDoors(ServerLevel world) {
        for (BlockPos doorOffset : doorOffsets) {
            setDoorState(world, worldPosition.offset(doorOffset), true, false);
        }
    }

    /**
     * Set one door's state by any block of its group (branching lifecycle decides open/armed
     * per door from the graph: partner cleared → invisible, partner pending → armed orange).
     */
    public void setDoorGroupState(ServerLevel world, BlockPos doorAbsolute, boolean solid, boolean armed) {
        setDoorState(world, doorAbsolute, solid, armed);
    }

    /**
     * Sets a whole door. Loads the door's chunks if needed: these changes are one-off events (run
     * start, lock-in, clear, reset) that are never re-applied, so a door in a chunk that wasn't
     * loaded yet — normal at run start, when the run's chunk tickets are still loading — used to
     * keep the previous run's state for the whole run.
     */
    private void setDoorState(ServerLevel world, BlockPos doorAbsolute, boolean solid, boolean armed) {
        BlockState state = world.getBlockState(doorAbsolute);
        if (!(state.getBlock() instanceof PhaseBlock)) {
            ArenasLdMod.LOGGER.warn(
                "RoomController at {}: door position {} is not a PhaseBlock (got {})",
                worldPosition, doorAbsolute, state.getBlock());
            return;
        }
        net.ledok.arenas_ld.block.entity.PhaseBlockEntity.applyToDoor(world, doorAbsolute, solid, armed, true);
    }

    /** Drops dead or gone mobs and clears the room when none are left (see RoomState#refreshAliveMobs). */
    public void refreshAliveMobs(ServerLevel world) {
        refreshAliveMobs(world, true);
    }

    /** @param entitiesSettled whether the run's chunks have their entities loaded */
    public void refreshAliveMobs(ServerLevel world, boolean entitiesSettled) {
        refreshAliveMobs(world, () -> entitiesSettled);
    }

    /** Like {@link #refreshAliveMobs(ServerLevel, boolean)}, asking about the chunks only when a lookup misses. */
    public void refreshAliveMobs(ServerLevel world, java.util.function.BooleanSupplier entitiesSettledCheck) {
        state.refreshAliveMobs(world, entitiesSettledCheck);
    }

    /** This block as its room state's host. */
    private final class Host implements net.ledok.arenas_ld.dungeon.room.RoomHost {
        @Override
        public BlockPos origin() {
            return worldPosition;
        }

        @Override
        public RoomObjectiveConfig objective() {
            return objective;
        }

        @Override
        public List<net.ledok.arenas_ld.dungeon.room.RoomSpawn> spawns(ServerLevel world) {
            List<net.ledok.arenas_ld.dungeon.room.RoomSpawn> spawns = new ArrayList<>(spawnerOffsets.size());
            for (BlockPos offset : spawnerOffsets) {
                spawns.add(BlockRoomSpawn.at(world, worldPosition.offset(offset)));
            }
            return spawns;
        }

        @Override
        @Nullable
        public BlockPos protectPos() {
            return getProtectPos();
        }

        @Override
        @Nullable
        public net.minecraft.world.phys.AABB zoneBox() {
            return getZoneBox();
        }

        @Override
        public boolean ownedBy(ServerLevel world, net.ledok.arenas_ld.dungeon.run.DungeonRun run) {
            return run.dbsDimension().equals(world.dimension())
                && world.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs
                && dbs.getRooms().contains(worldPosition);
        }

        @Override
        public void changed() {
            setChanged();
        }
    }

    // ---- NBT ----

    // Internal serialization record; never exposed outside the class.
    private record State(
        List<BlockPos> spawnerOffsets,
        List<BlockPos> doorOffsets,
        RespawnPoints respawnPoints,
        Set<UUID> aliveMobs,
        Set<UUID> bossMobs,
        boolean activated,
        boolean cleared,
        String roomName,
        List<Integer> waveNumbers,
        int currentWaveIndex,
        int nextWaveDelayTicks,
        boolean bossInCurrentWave,
        RoomRewardConfig roomReward,
        List<BlockPos> entranceOffsets,
        RoomObjectiveConfig objective,
        ObjectiveRuntime objectiveRuntime
    ) {
        // Number and on/off knobs are lenient: a bad value falls back to its default instead of failing the whole
        // State. Lists, maps and ids stay strict, since a silent default there loses data (BrokenSave keeps those).
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.listOf().fieldOf("spawnerOffsets").forGetter(State::spawnerOffsets),
            BlockPos.CODEC.listOf().optionalFieldOf("doorOffsets", List.of()).forGetter(State::doorOffsets),
            RespawnPoints.MAP_CODEC.forGetter(State::respawnPoints),
            UUIDUtil.CODEC.listOf()
                .xmap((List<UUID> list) -> (Set<UUID>) new HashSet<>(list),
                      (Set<UUID> set) -> new ArrayList<>(set))
                .fieldOf("aliveMobs").forGetter(State::aliveMobs),
            UUIDUtil.CODEC.listOf()
                .xmap((List<UUID> list) -> (Set<UUID>) new HashSet<>(list),
                      (Set<UUID> set) -> new ArrayList<>(set))
                .optionalFieldOf("bossMobs", Set.of()).forGetter(State::bossMobs),
            Codec.BOOL.fieldOf("activated").forGetter(State::activated),
            Codec.BOOL.fieldOf("cleared").forGetter(State::cleared),
            Codec.STRING.optionalFieldOf("roomName", "").forGetter(State::roomName),
            Codec.INT.listOf().optionalFieldOf("waveNumbers", List.of()).forGetter(State::waveNumbers),
            Codec.INT.lenientOptionalFieldOf("currentWaveIndex", 0).forGetter(State::currentWaveIndex),
            Codec.INT.lenientOptionalFieldOf("nextWaveDelayTicks", -1).forGetter(State::nextWaveDelayTicks),
            Codec.BOOL.lenientOptionalFieldOf("bossInCurrentWave", false).forGetter(State::bossInCurrentWave),
            RoomRewardConfig.CODEC.optionalFieldOf("roomReward", RoomRewardConfig.EMPTY).forGetter(State::roomReward),
            BlockPos.CODEC.listOf().optionalFieldOf("entranceOffsets", List.of()).forGetter(State::entranceOffsets),
            RoomObjectiveConfig.CODEC.optionalFieldOf("objective", RoomObjectiveConfig.DEFAULT).forGetter(State::objective),
            ObjectiveRuntime.CODEC.optionalFieldOf("objectiveRuntime", ObjectiveRuntime.EMPTY).forGetter(State::objectiveRuntime)
        ).apply(i, State::new));
    }

    /** Respawn points, nested as a flattened MapCodec because the State codec is at the 16-field
     *  cap: reads the pre-rework single "respawnOffset" alongside the list for old saves. */
    private record RespawnPoints(Optional<BlockPos> legacySingle, List<BlockPos> offsets) {
        static final com.mojang.serialization.MapCodec<RespawnPoints> MAP_CODEC =
            RecordCodecBuilder.mapCodec(i -> i.group(
                BlockPos.CODEC.optionalFieldOf("respawnOffset").forGetter(RespawnPoints::legacySingle),
                BlockPos.CODEC.listOf().optionalFieldOf("respawnOffsets", List.of()).forGetter(RespawnPoints::offsets)
            ).apply(i, RespawnPoints::new));
    }

    /** Objective and wave runtime state, nested because the State codec is at the 16-field cap. */
    private record ObjectiveRuntime(int surviveTicksRemaining, Optional<UUID> protectTargetUuid,
                                    int currentWaveSize, int zoneTicksElapsed) {
        static final ObjectiveRuntime EMPTY = new ObjectiveRuntime(-1, Optional.empty(), 0, 0);
        static final Codec<ObjectiveRuntime> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("surviveTicksRemaining", -1).forGetter(ObjectiveRuntime::surviveTicksRemaining),
            UUIDUtil.CODEC.optionalFieldOf("protectTargetUuid").forGetter(ObjectiveRuntime::protectTargetUuid),
            Codec.INT.lenientOptionalFieldOf("currentWaveSize", 0).forGetter(ObjectiveRuntime::currentWaveSize),
            Codec.INT.lenientOptionalFieldOf("zoneTicksElapsed", 0).forGetter(ObjectiveRuntime::zoneTicksElapsed)
        ).apply(i, ObjectiveRuntime::new));
    }

    /** The State keys holding the room's progress rather than its setup (see BrokenSave): saved from memory. */
    private static final List<String> RUNTIME_STATE_KEYS = List.of("aliveMobs", "bossMobs", "activated", "cleared",
        "currentWaveIndex", "nextWaveDelayTicks", "bossInCurrentWave", "objectiveRuntime");

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.saveAdditional(nbt, registries);
        net.ledok.arenas_ld.dungeon.room.RoomState.Saved run = this.state.save();
        State saved = new State(spawnerOffsets, doorOffsets,
            new RespawnPoints(Optional.empty(), respawnOffsets), run.aliveMobs(), run.bossMobs(), run.activated(),
            run.cleared(), roomName, run.waveNumbers(), run.currentWaveIndex(), run.nextWaveDelayTicks(),
            run.bossInCurrentWave(), roomReward,
            List.of() /* legacy entranceOffsets — merged into doorOffsets since the undirected-door rework */,
            objective, new ObjectiveRuntime(run.surviveTicksRemaining(), run.protectTargetUuid(),
                run.currentWaveSize(), run.zoneTicksElapsed()));
        java.util.Optional<net.minecraft.nbt.Tag> encoded = State.CODEC.encodeStart(NbtOps.INSTANCE, saved)
            .resultOrPartial(err -> ArenasLdMod.LOGGER.error(
                "Failed to save RoomController at {}: {}", worldPosition, err));
        // A save that failed to load keeps its settings; the room's progress is saved from memory, so it agrees with
        // the controller's run after a restart.
        if (!brokenSave.writeTo(nbt, "State", encoded, RUNTIME_STATE_KEYS, null)) {
            encoded.ifPresent(tag -> nbt.put("State", tag));
        }
        nbt.putLong(SAVED_POS_KEY, worldPosition.asLong());
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.loadAdditional(nbt, registries);
        brokenSave.clear();
        if (nbt.contains("State")) {
            State.CODEC.parse(NbtOps.INSTANCE, nbt.get("State"))
                .resultOrPartial(err -> {
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load RoomController at {}: {}", worldPosition, err);
                })
                .ifPresent(saved -> {
                    brokenSave.markApplied();
                    spawnerOffsets.clear();
                    spawnerOffsets.addAll(saved.spawnerOffsets());
                    doorOffsets.clear();
                    doorOffsets.addAll(saved.doorOffsets());
                    // Pre-rework saves kept entrance doors in a second list; doors are
                    // direction-free now, so fold them in (positions, not groups — group-level
                    // dedupe happens wherever doors are consumed).
                    for (BlockPos legacyEntrance : saved.entranceOffsets()) {
                        if (!doorOffsets.contains(legacyEntrance)) {
                            doorOffsets.add(legacyEntrance);
                        }
                    }
                    respawnOffsets.clear();
                    respawnOffsets.addAll(saved.respawnPoints().offsets());
                    saved.respawnPoints().legacySingle().ifPresent(legacy -> {
                        if (!respawnOffsets.contains(legacy)) {
                            respawnOffsets.add(legacy);
                        }
                    });
                    roomName = saved.roomName();
                    roomReward = saved.roomReward();
                    objective = saved.objective();
                    ObjectiveRuntime runtime = saved.objectiveRuntime();
                    this.state.load(new net.ledok.arenas_ld.dungeon.room.RoomState.Saved(saved.aliveMobs(),
                        saved.bossMobs(), saved.activated(), saved.cleared(), saved.waveNumbers(),
                        saved.currentWaveIndex(), saved.nextWaveDelayTicks(), saved.bossInCurrentWave(),
                        runtime.surviveTicksRemaining(), runtime.protectTargetUuid(), runtime.currentWaveSize(),
                        runtime.zoneTicksElapsed()));
                });
            // Saved somewhere else: a WorldEdit/Axiom paste of a live instance. Its mobs, protect target and
            // progress are the source room's, so the copy starts idle (nothing discarded: they aren't ours).
            if (nbt.contains(SAVED_POS_KEY, net.minecraft.nbt.Tag.TAG_LONG)
                    && nbt.getLong(SAVED_POS_KEY) != worldPosition.asLong()) {
                this.state.resetFields();
            }
        }
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
        return saveWithoutMetadata(registryLookup);
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.arenas_ld.room_controller");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new RoomControllerScreenHandler(syncId, playerInventory, this);
    }

    @Override
    public RoomControllerData getScreenOpeningData(ServerPlayer player) {
        return screenData(enumerateLootTables());
    }

    /**
     * The room screen's data without the loot table list (4.48.0): snapshots after an edit leave it out, and the
     * client keeps the list it got when the screen opened.
     */
    public RoomControllerData getSnapshotData() {
        return screenData(List.of());
    }

    private RoomControllerData screenData(List<String> lootTableIds) {
        List<RoomControllerData.SpawnerEntry> entries = new ArrayList<>();
        for (BlockPos absolutePos : getSpawnerPositions()) {
            // Never loads a chunk: the screen can be opened from anywhere (4.48.0), so a spawner in an unloaded
            // chunk is sent as "not loaded" instead of being loaded on the server thread (and not as a broken link).
            if (level == null || !net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, absolutePos)) {
                entries.add(new RoomControllerData.SpawnerEntry(absolutePos, 1, false, false, true));
                continue;
            }
            BlockEntity be = level.getBlockEntity(absolutePos);
            if (be instanceof MobSpawnerBlockEntity mobSpawner) {
                entries.add(new RoomControllerData.SpawnerEntry(
                    absolutePos, Math.max(1, mobSpawner.getEntityDefinition().wave()), false, false, false));
            } else if (be instanceof DungeonBossSpawnerBlockEntity bossSpawner) {
                entries.add(new RoomControllerData.SpawnerEntry(
                    absolutePos, Math.max(1, bossSpawner.getEntityDefinition().wave()), true, false, false));
            } else {
                // Loaded position without a spawner BE: a broken link.
                entries.add(new RoomControllerData.SpawnerEntry(absolutePos, 1, false, true, false));
            }
        }
        return new RoomControllerData(worldPosition, entries, getDoorPositions(),
            roomName, getRespawnPositions(), roomReward, objective, lootTableIds);
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, RoomControllerData> openingDataCodec() {
        return RoomControllerData.STREAM_CODEC;
    }

    /** Sorted loot table ids for the reward screen's autocomplete; empty when called client-side. */
    private List<String> enumerateLootTables() {
        if (!(level instanceof ServerLevel serverLevel) || serverLevel.getServer() == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try {
            serverLevel.getServer().reloadableRegistries().lookup()
                .lookup(net.minecraft.core.registries.Registries.LOOT_TABLE)
                .ifPresent(getter -> {
                    if (getter instanceof net.minecraft.core.HolderLookup.RegistryLookup<?> reg) {
                        reg.listElementIds().forEach(key -> ids.add(key.location().toString()));
                    }
                });
        } catch (Exception ignored) {
        }
        ids.sort(null);
        return ids;
    }

    /** RunRoom's position: this block (see RunRoom#roomPos for why it isn't named getBlockPos). */
    @Override
    public BlockPos roomPos() {
        return getBlockPos();
    }
}
