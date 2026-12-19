package net.ledok.arenas_ld.raid.file;

import net.ledok.arenas_ld.block.entity.PhaseBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Finds the legacy raid doors of one raid instance (4.56.0, {@code /arenasld raid doors}): main Phase Blocks made by
 * the old Linker (before May 2026) that watch this spawner and close while its raid runs. Nothing makes new ones; this
 * lists the old ones so their raids can be rebuilt without doors. Loads the chunks it searches: the command spreads
 * that over ticks ({@link #CHUNKS_PER_TICK} chunks a tick), so it can run with players online.
 */
public final class RaidLegacyDoors {
    /** Chunks searched each way from the spawner by default (96 blocks, like the stray-boss sweep). */
    public static final int DEFAULT_RADIUS = 6;
    public static final int MAX_RADIUS = 16;

    private RaidLegacyDoors() {
    }

    /** One legacy door: its main block and how many phase blocks the door has. */
    public record Door(BlockPos main, int blocks) {
    }

    public static List<Door> find(ServerLevel level, BlockPos spawner, int radiusChunks) {
        List<Door> doors = new ArrayList<>();
        for (net.minecraft.world.level.ChunkPos chunk : chunks(spawner, radiusChunks)) {
            doors.addAll(doorsIn(level, chunk, spawner));
        }
        doors.sort(Comparator.comparingLong(door -> door.main().asLong()));
        return doors;
    }

    /** The chunks searched around a spawner, nearest rows first. */
    static List<net.minecraft.world.level.ChunkPos> chunks(BlockPos spawner, int radiusChunks) {
        int radius = Math.max(0, Math.min(MAX_RADIUS, radiusChunks));
        int cx = spawner.getX() >> 4;
        int cz = spawner.getZ() >> 4;
        List<net.minecraft.world.level.ChunkPos> out = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                out.add(new net.minecraft.world.level.ChunkPos(x, z));
            }
        }
        return out;
    }

    /** Legacy doors in one chunk that watch {@code spawner}; loads the chunk. */
    static List<Door> doorsIn(ServerLevel level, net.minecraft.world.level.ChunkPos pos, BlockPos spawner) {
        List<Door> doors = new ArrayList<>();
        LevelChunk chunk = level.getChunk(pos.x, pos.z);
        for (BlockEntity be : List.copyOf(chunk.getBlockEntities().values())) {
            if (be instanceof PhaseBlockEntity phase && phase.isMain()
                    && phase.getWatchedSpawnerOffsets().stream()
                        .anyMatch(offset -> phase.getBlockPos().offset(offset).equals(spawner))) {
                int blocks = PhaseBlockEntity.connectedGroup(level, phase.getBlockPos(), true).size();
                doors.add(new Door(phase.getBlockPos(), blocks));
            }
        }
        return doors;
    }

    // ---- the command's scan, spread over ticks ----

    /** Chunks loaded per server tick by a scan: loading all at once stalled TEST for 8 s (28 instances). */
    public static final int CHUNKS_PER_TICK = 2;

    /** One raid instance to search. */
    public record Target(net.minecraft.resources.ResourceLocation raid, int instance,
                         net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, BlockPos spawner) {
    }

    /** One instance's doors (only instances that have some). */
    public record Found(Target target, List<Door> doors) {
    }

    private static final class Scan {
        final java.util.ArrayDeque<Target> targets;
        final int radius;
        final java.util.function.BiConsumer<List<Found>, Integer> done;
        final List<Found> found = new ArrayList<>();
        int searched;
        Target current;
        java.util.ArrayDeque<net.minecraft.world.level.ChunkPos> chunks = new java.util.ArrayDeque<>();
        List<Door> currentDoors = new ArrayList<>();

        Scan(List<Target> targets, int radius, java.util.function.BiConsumer<List<Found>, Integer> done) {
            this.targets = new java.util.ArrayDeque<>(targets);
            this.radius = radius;
            this.done = done;
        }
    }

    @org.jetbrains.annotations.Nullable private static Scan scan;
    private static boolean tickRegistered;

    /** Audit L22: the server stopped; a scan still going would hold the old server's levels. */
    public static void clearForServerStop() {
        scan = null;
    }

    /** Whether a scan is going. */
    public static boolean scanning() {
        return scan != null;
    }

    /**
     * Searches every target, {@link #CHUNKS_PER_TICK} chunks per tick, then calls {@code done} with the instances that
     * have legacy doors and how many instances were searched. False when a scan is already going.
     */
    public static boolean startScan(List<Target> targets, int radiusChunks,
                                    java.util.function.BiConsumer<List<Found>, Integer> done) {
        if (scan != null) {
            return false;
        }
        if (!tickRegistered) {
            tickRegistered = true;
            net.ledok.arenas_ld.platform.ArenasEvents.SERVER_TICK_END.add(RaidLegacyDoors::tick);
        }
        scan = new Scan(targets, Math.max(0, Math.min(MAX_RADIUS, radiusChunks)), done);
        return true;
    }

    private static void tick(net.minecraft.server.MinecraftServer server) {
        Scan s = scan;
        if (s == null) {
            return;
        }
        int budget = CHUNKS_PER_TICK;
        while (budget > 0) {
            if (s.chunks.isEmpty()) {
                if (s.current != null) {
                    if (!s.currentDoors.isEmpty()) {
                        s.currentDoors.sort(Comparator.comparingLong(door -> door.main().asLong()));
                        s.found.add(new Found(s.current, List.copyOf(s.currentDoors)));
                    }
                    s.current = null;
                }
                Target next = s.targets.poll();
                if (next == null) {
                    scan = null;
                    s.done.accept(List.copyOf(s.found), s.searched);
                    return;
                }
                if (server.getLevel(next.dimension()) == null) {
                    continue;
                }
                s.current = next;
                s.searched++;
                s.currentDoors = new ArrayList<>();
                s.chunks = new java.util.ArrayDeque<>(chunks(next.spawner(), s.radius));
            }
            ServerLevel level = server.getLevel(s.current.dimension());
            net.minecraft.world.level.ChunkPos chunk = s.chunks.poll();
            if (level != null && chunk != null) {
                s.currentDoors.addAll(doorsIn(level, chunk, s.current.spawner()));
            }
            budget--;
        }
    }
}
