package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.dungeon.room.RoomHost;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.room.RoomSpawn;
import net.ledok.arenas_ld.dungeon.room.RoomState;
import net.ledok.arenas_ld.dungeon.room.RunRoom;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * One room of a dungeon file at one instance (4.53.0): the file's setup placed at the anchor, with the same wave
 * machine as a Room Controller block ({@link RoomState}). Its state is saved by the boss spawner (see
 * {@link FileDungeon}).
 */
public final class FileRoom implements RunRoom {
    private final String key;
    private final DungeonFile.Room room;
    private final BlockPos anchor;
    private final BlockPos pos;
    private final Runnable changed;
    private final List<RoomSpawn> spawns;
    private final RoomState state = new RoomState(new Host());

    FileRoom(String key, DungeonFile.Room room, BlockPos anchor, BlockPos pos, Runnable changed) {
        this.key = key;
        this.room = room;
        this.anchor = anchor;
        this.pos = pos;
        this.changed = changed;
        List<RoomSpawn> list = new ArrayList<>(room.spawns().size());
        for (int i = 0; i < room.spawns().size(); i++) {
            DungeonFile.Spawn spawn = room.spawns().get(i);
            list.add(new FileRoomSpawn(spawn, anchor.offset(spawn.at()), key, i));
        }
        this.spawns = List.copyOf(list);
    }

    /** The room's key in the file. */
    public String key() {
        return key;
    }

    public DungeonFile.Room fileRoom() {
        return room;
    }

    RoomState state() {
        return state;
    }

    /** 4.63.0: adopts a proximity encounter's pack as the room's one wave ({@link RoomState#adoptPack}). */
    public void adoptPack(java.util.Collection<UUID> mobs, java.util.Collection<UUID> bosses) {
        state.adoptPack(mobs, bosses);
    }

    private List<BlockPos> absolute(List<BlockPos> offsets) {
        return offsets.stream().map(anchor::offset).toList();
    }

    @Override
    public BlockPos roomPos() {
        return pos;
    }

    /** The same as {@link #roomPos()} (tests and callers that hold a FileRoom). */
    public BlockPos getBlockPos() {
        return pos;
    }

    /** The file's name, or the room's key when it has none. */
    @Override
    public String getRoomName() {
        return room.name().isBlank() ? key : room.name();
    }

    @Override
    public RoomObjectiveConfig getObjective() {
        return room.objective();
    }

    @Override
    public RoomRewardConfig getRoomReward() {
        return room.reward();
    }

    @Override
    public List<BlockPos> getDoorPositions() {
        return absolute(room.doors());
    }

    @Override
    public List<BlockPos> getRespawnPositions() {
        return absolute(room.respawns());
    }

    @Override
    @Nullable
    public BlockPos getZoneCornerA() {
        return room.objective().zoneCornerA().map(anchor::offset).orElse(null);
    }

    @Override
    @Nullable
    public BlockPos getZoneCornerB() {
        return room.objective().zoneCornerB().map(anchor::offset).orElse(null);
    }

    /** All spawn positions of the room's mobs, for the run's chunk tickets. */
    List<BlockPos> mobPositions() {
        List<BlockPos> out = new ArrayList<>();
        for (RoomSpawn spawn : spawns) {
            out.addAll(spawn.telegraph());
        }
        return out;
    }

    // ---- State ----

    @Override public Set<UUID> getAliveMobs() { return state.aliveMobs(); }
    @Override public Set<UUID> getBossMobs() { return state.bossMobs(); }
    @Override public boolean isActivated() { return state.activated(); }
    @Override public boolean isCleared() { return state.cleared(); }
    @Override public int getWaveDisplay() { return state.waveDisplay(); }
    @Override public int getTotalWaves() { return state.totalWaves(); }
    @Override public int getSurviveTicksRemaining() { return state.surviveTicksRemaining(); }
    @Override public boolean isReachZoneActive() { return state.zoneLooping(); }
    @Override public int getZoneInside() { return state.zoneInside(); }
    @Override public int getZoneRequired() { return state.zoneRequired(); }
    @Override public void trackSpawnedMob(UUID uuid) { state.trackSpawnedMob(uuid); }
    @Override public void trackBossMob(UUID uuid) { state.trackBossMob(uuid); }

    @Override
    public int activateOrClearIfEmpty(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.activateOrClearIfEmpty(world, tier, partyHealthMultiplier);
    }

    @Override
    public int activateOrAutoClear(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.activateOrAutoClear(world, tier, partyHealthMultiplier);
    }

    @Override
    public List<UUID> tickWaveProgression(ServerLevel world, TierConfig tier, double partyHealthMultiplier) {
        return state.tickWaveProgression(world, tier, partyHealthMultiplier);
    }

    @Override
    public void tickReachZone(ServerLevel world, List<ServerPlayer> activePlayers) {
        state.tickReachZone(world, activePlayers);
    }

    @Override @Nullable public UUID getProtectTargetUuid() { return state.protectTargetUuid(); }
    @Override public boolean pollProtectTargetDied() { return state.pollProtectTargetDied(); }
    @Override public int getProtectTargetHealthPercent(ServerLevel world) { return state.protectTargetHealthPercent(world); }
    @Override public boolean pollWaveCountdownStarted() { return state.pollWaveCountdownStarted(); }

    @Override
    public List<BlockPos> getFirstWaveSpawnPositions(ServerLevel world) {
        return state.firstWaveSpawnPositions(world);
    }

    @Override
    public List<BlockPos> getUpcomingWaveSpawnPositions(ServerLevel world) {
        return state.upcomingWaveSpawnPositions(world);
    }

    @Override
    public void refreshAliveMobs(ServerLevel world, BooleanSupplier entitiesSettledCheck) {
        state.refreshAliveMobs(world, entitiesSettledCheck);
    }

    @Override
    public void reset(ServerLevel world) {
        state.reset(world);
        closeAllDoors(world);
    }

    private final class Host implements RoomHost {
        @Override
        public BlockPos origin() {
            return pos;
        }

        @Override
        public RoomObjectiveConfig objective() {
            return room.objective();
        }

        @Override
        public List<RoomSpawn> spawns(ServerLevel world) {
            return spawns;
        }

        @Override
        @Nullable
        public BlockPos protectPos() {
            return room.objective().protectOffset().map(anchor::offset).orElse(null);
        }

        @Override
        @Nullable
        public AABB zoneBox() {
            BlockPos a = getZoneCornerA();
            BlockPos b = getZoneCornerB();
            if (a == null || b == null) {
                return null;
            }
            return new AABB(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
                Math.max(a.getX(), b.getX()) + 1, Math.max(a.getY(), b.getY()) + 1, Math.max(a.getZ(), b.getZ()) + 1);
        }

        @Override
        public boolean ownedBy(ServerLevel world, DungeonRun run) {
            return run.dbsDimension().equals(world.dimension()) && run.dbsPos().equals(anchor);
        }

        @Override
        public void changed() {
            changed.run();
        }
    }
}
