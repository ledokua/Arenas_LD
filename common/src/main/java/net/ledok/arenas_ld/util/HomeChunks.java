package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps the spot a run's player returns to loaded while they are in the run. A teleport doesn't wait for its target: the
 * player's next tick asks for the block under them and stops the whole server until that chunk is there (0.8-1.8 s on
 * the live server, 2027-01-01). With the chunk kept, every way home (exit timer, Exit Now, knocked out, ended by staff)
 * lands on a loaded one, and nobody has to wait for it.
 *
 * <p>One to four chunks per player, loaded but not ticking. The tickets run out by themselves
 * ({@link #TIMEOUT_TICKS}), so there is nothing to give back: a run that stops ticking stops holding them, and one
 * restored after a restart takes them again. Offline players' spots aren't held.
 */
public final class HomeChunks {
    /** How often a running run renews its tickets, and how long one lasts. */
    static final int REFRESH_TICKS = 100;
    static final int TIMEOUT_TICKS = 300;
    /** Blocks around a spot whose chunks count as "there": a player standing at a chunk's edge touches the next one. */
    private static final double REACH = 4.0;

    private static final TicketType<UUID> TYPE =
        TicketType.create("arenas_ld_home", Comparator.<UUID>naturalOrder(), TIMEOUT_TICKS);

    /** What is kept for a player, for the debug log only: where, and when it was last renewed. */
    private record Kept(ServerLevel level, Set<ChunkPos> chunks, int renewed) {
    }

    private static final Map<UUID, Kept> KEPT = new HashMap<>();

    private HomeChunks() {
    }

    /** Every tick of a run. */
    public static void tick(MinecraftServer server, Map<UUID, PlayerReturnPoint> returnPoints) {
        if (server.getTickCount() % REFRESH_TICKS == 0) {
            keep(server, returnPoints);
        }
    }

    /** At the start of a run, before the spots unload behind the players. */
    public static void keep(MinecraftServer server, Map<UUID, PlayerReturnPoint> returnPoints) {
        for (Map.Entry<UUID, PlayerReturnPoint> entry : returnPoints.entrySet()) {
            ServerLevel level = server.getLevel(entry.getValue().dimension());
            if (level == null || server.getPlayerList().getPlayer(entry.getKey()) == null) {
                continue;
            }
            Set<ChunkPos> chunks = around(entry.getValue().pos());
            Kept before = KEPT.put(entry.getKey(), new Kept(level, chunks, server.getTickCount()));
            if (before == null || before.level() != level || !before.chunks().equals(chunks)) {
                DebugLog.log("home chunks: {} kept in {} for player {} during the run", chunks, level.dimension().location(),
                    entry.getKey());
            }
            for (ChunkPos chunk : chunks) {
                // Distance 0: the chunk is loaded in full, nothing in it ticks.
                level.getChunkSource().addRegionTicket(TYPE, chunk, 0, entry.getKey());
            }
        }
    }

    /** Every server tick: forgets what no run renewed until its tickets ran out (and says so in the debug log). */
    public static void endTick(MinecraftServer server) {
        if (KEPT.isEmpty() || server.getTickCount() % 20 != 0) {
            return;
        }
        KEPT.entrySet().removeIf(entry -> {
            Kept kept = entry.getValue();
            int age = server.getTickCount() - kept.renewed();
            if (age >= 0 && age <= TIMEOUT_TICKS + 20) { // a second later, so the chunks had time to unload
                return false;
            }
            if (age >= 0 && DebugLog.enabled()) {
                DebugLog.log("home chunks: {} in {} for player {} let go, {} s after the last renewal; loaded now: {} of {}",
                    kept.chunks(), kept.level().dimension().location(), entry.getKey(), age / 20,
                    kept.chunks().stream().filter(chunk -> loaded(kept.level(), chunk)).count(), kept.chunks().size());
            }
            return true;
        });
    }

    public static void clear() {
        KEPT.clear();
    }

    /** For the game tests. */
    public static boolean isKept(UUID player) {
        return KEPT.containsKey(player);
    }

    /** The one to four chunks a player arriving at {@code pos} touches. */
    static Set<ChunkPos> around(Vec3 pos) {
        Set<ChunkPos> chunks = new LinkedHashSet<>();
        for (double dx : new double[] {-REACH, REACH}) {
            for (double dz : new double[] {-REACH, REACH}) {
                chunks.add(new ChunkPos(BlockPos.containing(pos.x + dx, pos.y, pos.z + dz)));
            }
        }
        return chunks;
    }

    /**
     * Whether the chunk is really there, so reading a block in it doesn't wait. {@code hasChunk} and {@code isLoaded}
     * don't tell: they are true as soon as anything asked for the chunk. Server thread only.
     */
    public static boolean loaded(ServerLevel level, ChunkPos chunk) {
        return level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null;
    }
}
