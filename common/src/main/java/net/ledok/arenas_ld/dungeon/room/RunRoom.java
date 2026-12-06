package net.ledok.arenas_ld.dungeon.room;

import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.block.entity.PhaseBlockEntity;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * A room as a dungeon run sees it (4.53.0): a Room Controller block, or a room of a dungeon file. The run lifecycle
 * and the room graph only talk to this, never to the block, so both kinds run the same way. Every position is
 * absolute.
 */
public interface RunRoom {

    /** The room's identity in the run (its cleared set, the current room): the controller block, or a file room's
     *  stand-in position inside the room. Not named getBlockPos: a Minecraft method name would be remapped in
     *  BlockEntity (method_11016) but not here, leaving RoomControllerBlockEntity without it in the built jar
     *  (AbstractMethodError, live crash 2026-12-06). tools/check_remap.py checks every release jar for this. */
    BlockPos roomPos();

    /** The display name; may be blank. */
    String getRoomName();

    RoomObjectiveConfig getObjective();

    RoomRewardConfig getRoomReward();

    /** One block of each doorway (the whole connected phase-block group is the door). */
    List<BlockPos> getDoorPositions();

    List<BlockPos> getRespawnPositions();

    /** The respawn position closest to {@code near}, or null when the room has none. */
    @Nullable
    default BlockPos closestRespawnPos(BlockPos near) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : getRespawnPositions()) {
            double dist = pos.distSqr(near);
            if (dist < bestDist) {
                bestDist = dist;
                best = pos;
            }
        }
        return best;
    }

    @Nullable
    BlockPos getZoneCornerA();

    @Nullable
    BlockPos getZoneCornerB();

    // ---- The room's state (see RoomState) ----

    Set<UUID> getAliveMobs();

    Set<UUID> getBossMobs();

    boolean isActivated();

    boolean isCleared();

    int getWaveDisplay();

    int getTotalWaves();

    int getSurviveTicksRemaining();

    boolean isReachZoneActive();

    int getZoneInside();

    int getZoneRequired();

    void trackSpawnedMob(UUID uuid);

    void trackBossMob(UUID uuid);

    int activateOrClearIfEmpty(ServerLevel world, TierConfig tier, double partyHealthMultiplier);

    int activateOrAutoClear(ServerLevel world, TierConfig tier, double partyHealthMultiplier);

    List<UUID> tickWaveProgression(ServerLevel world, TierConfig tier, double partyHealthMultiplier);

    void tickReachZone(ServerLevel world, List<ServerPlayer> activePlayers);

    @Nullable
    UUID getProtectTargetUuid();

    boolean pollProtectTargetDied();

    int getProtectTargetHealthPercent(ServerLevel world);

    boolean pollWaveCountdownStarted();

    List<BlockPos> getFirstWaveSpawnPositions(ServerLevel world);

    List<BlockPos> getUpcomingWaveSpawnPositions(ServerLevel world);

    void refreshAliveMobs(ServerLevel world, BooleanSupplier entitiesSettledCheck);

    /** Despawns the room's mobs, back to idle, doors shut. */
    void reset(ServerLevel world);

    // ---- Doors ----

    /** Opens every door of the room fully (the linear path: doors there are plain exits). */
    default void openDoor(ServerLevel world) {
        for (BlockPos door : getDoorPositions()) {
            setDoorGroupState(world, door, false, false);
        }
    }

    /** Shuts every door of the room (lock-in and reset). */
    default void closeAllDoors(ServerLevel world) {
        for (BlockPos door : getDoorPositions()) {
            setDoorGroupState(world, door, true, false);
        }
    }

    /** Sets one whole door by any of its blocks: solid, open, or open and armed (orange). */
    default void setDoorGroupState(ServerLevel world, BlockPos doorAbsolute, boolean solid, boolean armed) {
        applyDoor(world, roomPos(), doorAbsolute, solid, armed);
    }

    /**
     * Sets a whole door. Loads the door's chunks if needed: these changes are one-off events (run start, lock-in,
     * clear, reset) that are never re-applied, so a door in a chunk that wasn't loaded yet would keep the previous
     * run's state for the whole run.
     */
    static void applyDoor(ServerLevel world, BlockPos room, BlockPos doorAbsolute, boolean solid, boolean armed) {
        if (!(world.getBlockState(doorAbsolute).getBlock() instanceof PhaseBlock)) {
            net.ledok.arenas_ld.ArenasLdMod.LOGGER.warn("Room at {}: door position {} is not a PhaseBlock (got {})",
                room, doorAbsolute, world.getBlockState(doorAbsolute).getBlock());
            return;
        }
        PhaseBlockEntity.applyToDoor(world, doorAbsolute, solid, armed, true);
    }
}
