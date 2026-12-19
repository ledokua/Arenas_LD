package net.ledok.arenas_ld.util;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a run's chunks loaded with region tickets owned by its instance, instead of force-loading
 * them. A force-load is one shared flag per chunk, so the first run (or controller) to let go of a
 * chunk released it for everyone, admin {@code /forceload} included, and anything left forced after
 * a crash or a broken boss spawner stayed forced for good. Tickets are counted per owner and are
 * not saved: a run restored after a restart takes them again on its first tick.
 */
public final class RunChunkTickets {
    /** Ticket level 31, the same as a force-load: the chunk ticks entities, its 5×5 area stays loaded. */
    private static final int RADIUS = 2;

    /** Who holds a ticket: the instance, by dimension and position (positions repeat across dimensions). */
    public record Owner(ResourceLocation dimension, BlockPos instance) {
        private static final Comparator<Owner> ORDER = Comparator
            .comparing((Owner owner) -> owner.dimension().toString())
            .thenComparing(Owner::instance);
    }

    /** One held chunk, in the level that holds it (an entrance can be in another dimension). */
    public record HeldChunk(ResourceKey<Level> level, ChunkPos chunk) {
    }

    private static final TicketType<Owner> TYPE = TicketType.create("arenas_ld_run", Owner.ORDER);

    private static final Map<Owner, Set<HeldChunk>> HELD = new HashMap<>();

    /**
     * 4.61.0 (audit M5): the ring of chunks around the held ones (within {@link #RADIUS}, not held themselves). The
     * tickets load these as full chunks too, so their entities are loaded (not ticking) and a run mob standing there
     * is found; until they are, a missing mob may only be on disk.
     */
    private static final Map<Owner, Set<HeldChunk>> RING = new HashMap<>();

    /** 4.61.0 (audit M5): server tick each owner took its tickets on (for {@link #RING_WAIT_TICKS}). */
    private static final Map<Owner, Integer> HELD_SINCE = new HashMap<>();

    /**
     * 4.61.0 (audit M5): how long after taking its tickets an owner waits for the ring's entities before it goes by the
     * held chunks alone (a ring chunk that can never load must not keep rooms waiting forever), in ticks.
     */
    static final int RING_WAIT_TICKS = 200;

    /** How often an owner whose entities aren't loaded yet is checked again, in ticks. */
    private static final int UNSETTLED_RECHECK_TICKS = 5;

    /**
     * The last {@link #entitiesLoaded} answer per owner and dimension, so the held chunks aren't
     * walked again on every call: at most once a tick, and while the answer is "not yet" at most
     * every {@link #UNSETTLED_RECHECK_TICKS}. {@link #hold} and {@link #release} drop it.
     */
    private static final Map<Owner, Map<ResourceKey<Level>, Settled>> SETTLED = new HashMap<>();

    private static final class Settled {
        boolean loaded;
        long checkedAt = Long.MIN_VALUE;
    }

    private RunChunkTickets() {
    }

    public static Owner owner(ResourceKey<Level> instanceDimension, BlockPos instance) {
        return new Owner(instanceDimension.location(), instance.immutable());
    }

    public static boolean isHeld(Owner owner) {
        return HELD.containsKey(owner);
    }

    /** The chunks this owner holds tickets on now (empty when none). */
    public static Set<HeldChunk> held(Owner owner) {
        return HELD.getOrDefault(owner, Set.of());
    }

    /**
     * Whether the entities of every chunk this owner holds in {@code level} are loaded, i.e. a run
     * mob that can't be found there is really gone rather than still on disk. Chunks and their
     * entities load over a few ticks after the tickets are taken (run start, server restart).
     *
     * <p>4.61.0 (audit M5): for a run restored after a restart ({@link #markRestored}), also the ring the tickets load
     * around the held chunks, where a mob that wandered off still is (before, a mob there could be counted dead right
     * after a restart). A ring chunk that is still not loaded {@link #RING_WAIT_TICKS} after the tickets were taken
     * again no longer holds the answer back.
     *
     * <p>Callers ask only when a mob lookup misses, so a "yes" isn't trusted across ticks: a miss
     * walks the chunks again (once per tick), and a lost ticket can't make a run drop mobs that are
     * only unloaded. A "not yet" is rechecked every few ticks, which only keeps a missing mob
     * counted a moment longer.
     */
    public static boolean entitiesLoaded(ServerLevel level, Owner owner) {
        Set<HeldChunk> chunks = HELD.get(owner);
        if (chunks == null) {
            return true;
        }
        long now = level.getGameTime();
        Settled settled = SETTLED.computeIfAbsent(owner, key -> new HashMap<>())
            .computeIfAbsent(level.dimension(), key -> new Settled());
        if (settled.checkedAt == now
                || (!settled.loaded && settled.checkedAt != Long.MIN_VALUE
                    && now >= settled.checkedAt && now - settled.checkedAt < UNSETTLED_RECHECK_TICKS)) {
            return settled.loaded;
        }
        boolean loaded = allLoaded(level, chunks);
        if (loaded) {
            Integer since = HELD_SINCE.get(owner);
            boolean ringWait = since != null && level.getServer().getTickCount() - since < RING_WAIT_TICKS;
            if (ringWait && !allLoaded(level, RING.getOrDefault(owner, Set.of()))) {
                loaded = false;
            }
        }
        settled.loaded = loaded;
        settled.checkedAt = now;
        return loaded;
    }

    private static boolean allLoaded(ServerLevel level, Set<HeldChunk> chunks) {
        for (HeldChunk held : chunks) {
            if (held.level().equals(level.dimension()) && !level.areEntitiesLoaded(held.chunk().toLong())) {
                return false;
            }
        }
        return true;
    }

    /** The chunks within {@link #RADIUS} of {@code chunks} that aren't in it (see {@link #RING}). */
    static Set<HeldChunk> ring(Set<HeldChunk> chunks) {
        Set<HeldChunk> ring = new java.util.HashSet<>();
        for (HeldChunk held : chunks) {
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                    HeldChunk near = new HeldChunk(held.level(),
                        new ChunkPos(held.chunk().x + dx, held.chunk().z + dz));
                    if (!chunks.contains(near)) {
                        ring.add(near);
                    }
                }
            }
        }
        return ring;
    }

    /** Takes tickets on {@code chunks}, replacing whatever this owner held before. */
    public static void hold(MinecraftServer server, Owner owner, Set<HeldChunk> chunks) {
        release(server, owner);
        SETTLED.remove(owner);
        for (HeldChunk held : chunks) {
            ServerLevel level = server.getLevel(held.level());
            if (level != null) {
                level.getChunkSource().addRegionTicket(TYPE, held.chunk(), RADIUS, owner);
            }
        }
        HELD.put(owner, Set.copyOf(chunks));
        RING.put(owner, Set.copyOf(ring(chunks)));
    }

    /**
     * 4.61.0 (audit M5): the owner's tickets were just taken again for a run restored after a restart, so for the next
     * {@link #RING_WAIT_TICKS} ticks a missing mob is only judged dead once the ring's entities are loaded too. A run
     * that starts fresh spawns its mobs itself and doesn't wait (a fresh world generating the ring would stall it).
     */
    public static void markRestored(MinecraftServer server, Owner owner) {
        if (HELD.containsKey(owner)) {
            HELD_SINCE.put(owner, server.getTickCount());
            SETTLED.remove(owner);
        }
    }

    /** Gives back exactly the tickets this owner took (even if its rooms were edited since). */
    public static void release(MinecraftServer server, Owner owner) {
        Set<HeldChunk> chunks = HELD.remove(owner);
        SETTLED.remove(owner);
        RING.remove(owner);
        HELD_SINCE.remove(owner);
        if (chunks == null) {
            return;
        }
        for (HeldChunk held : chunks) {
            ServerLevel level = server.getLevel(held.level());
            if (level != null) {
                level.getChunkSource().removeRegionTicket(TYPE, held.chunk(), RADIUS, owner);
            }
        }
    }

    /** Server stopped: the tickets are gone with the levels; forget them (singleplayer reopens a world). */
    public static void clear() {
        HELD.clear();
        SETTLED.clear();
        RING.clear();
        HELD_SINCE.clear();
    }
}
