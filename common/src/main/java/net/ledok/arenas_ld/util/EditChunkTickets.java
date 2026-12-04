package net.ledok.arenas_ld.util;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps the chunks of the instance a builder is editing loaded, so the Instance Overview and edits from far away
 * (4.48.0) can read and write its rooms and spawners without the server ever loading a chunk synchronously for a
 * client-chosen position. Modeled on {@link RunChunkTickets}, with three differences:
 *
 * <ul>
 *   <li><b>Not ticking.</b> The tickets use radius 0, ticket level 33 ("full" chunk): block entities and entities
 *       are loaded, but nothing ticks there — idle mobs, Protect targets and redstone of an instance stay asleep.
 *       (A run's own tickets are level 31, entity-ticking.)</li>
 *   <li><b>One owner per builder</b> (their UUID): opening another instance hands the old tickets back.</li>
 *   <li><b>Never forever.</b> The tickets are released when the builder closes the overview (after a grace
 *       period, so far edits with the Dungeon Tool keep working; each such edit refreshes it), when they log out,
 *       at the latest {@link #MAX_IDLE_TICKS} after the last refresh, and when the server stops.</li>
 * </ul>
 *
 * Chunks load asynchronously over the next ticks; callers wait with {@link ServerLevel#isLoaded} before reading.
 * Not saved: nothing is held after a restart.
 */
public final class EditChunkTickets {
    /** Radius 0 = ticket level 33: loaded, not ticking. */
    private static final int RADIUS = 0;
    /** Most chunks one builder may hold (a guard against huge or broken instances). */
    public static final int MAX_CHUNKS = 256;
    /** Released at the latest this long after the last refresh (5 minutes). */
    public static final int MAX_IDLE_TICKS = 6000;

    private static final TicketType<UUID> TYPE = TicketType.create("arenas_ld_edit", Comparator.<UUID>naturalOrder());

    /** One held chunk, in its level (an entrance can be in another dimension). */
    public record HeldChunk(ResourceKey<Level> level, ChunkPos chunk) {
    }

    private static final class Held {
        final Set<HeldChunk> chunks = new LinkedHashSet<>();
        long expiresAt;
    }

    private static final Map<UUID, Held> HELD = new HashMap<>();

    private EditChunkTickets() {
    }

    /**
     * Makes {@code owner} hold exactly {@code chunks} (at most {@link #MAX_CHUNKS}; extra ones are left out),
     * releasing what they held beyond that, and refreshes the timeout. Returns how many are held. Pass the chunks in
     * priority order (a {@link LinkedHashSet}): the cap keeps the first ones, so the same input always keeps the
     * same chunks and a large instance does not load and unload in turns.
     */
    public static int hold(MinecraftServer server, UUID owner, Set<HeldChunk> chunks) {
        Held held = HELD.computeIfAbsent(owner, key -> new Held());
        Set<HeldChunk> wanted = new LinkedHashSet<>();
        for (HeldChunk chunk : chunks) {
            if (wanted.size() >= MAX_CHUNKS) {
                break;
            }
            wanted.add(chunk);
        }
        for (HeldChunk chunk : Set.copyOf(held.chunks)) {
            if (!wanted.contains(chunk)) {
                remove(server, owner, chunk);
                held.chunks.remove(chunk);
            }
        }
        for (HeldChunk chunk : wanted) {
            if (held.chunks.add(chunk)) {
                ServerLevel level = server.getLevel(chunk.level());
                if (level != null) {
                    level.getChunkSource().addRegionTicket(TYPE, chunk.chunk(), RADIUS, owner);
                }
            }
        }
        held.expiresAt = server.getTickCount() + (long) MAX_IDLE_TICKS;
        return held.chunks.size();
    }

    /** Keeps {@code owner}'s tickets for {@code ticks} more ticks from now (never past {@link #MAX_IDLE_TICKS}). */
    public static void expireIn(MinecraftServer server, UUID owner, int ticks) {
        Held held = HELD.get(owner);
        if (held != null) {
            held.expiresAt = server.getTickCount() + (long) Math.min(ticks, MAX_IDLE_TICKS);
        }
    }

    /**
     * Keeps {@code owner}'s tickets at least {@code ticks} more ticks from now (never past {@link #MAX_IDLE_TICKS}):
     * unlike {@link #expireIn} this never shortens a longer time left.
     */
    public static void extend(MinecraftServer server, UUID owner, int ticks) {
        Held held = HELD.get(owner);
        if (held != null) {
            held.expiresAt = Math.max(held.expiresAt, server.getTickCount() + (long) Math.min(ticks, MAX_IDLE_TICKS));
        }
    }

    /** Whether {@code owner} holds {@code chunk} now. */
    public static boolean holds(UUID owner, HeldChunk chunk) {
        Held held = HELD.get(owner);
        return held != null && held.chunks.contains(chunk);
    }

    public static boolean isHeld(UUID owner) {
        return HELD.containsKey(owner);
    }

    /** The chunks {@code owner} holds now (empty when none). */
    public static Set<HeldChunk> held(UUID owner) {
        Held held = HELD.get(owner);
        return held == null ? Set.of() : Set.copyOf(held.chunks);
    }

    /** Gives back every ticket {@code owner} took. */
    public static void release(MinecraftServer server, UUID owner) {
        Held held = HELD.remove(owner);
        if (held == null) {
            return;
        }
        for (HeldChunk chunk : held.chunks) {
            remove(server, owner, chunk);
        }
    }

    /** Server tick: releases owners whose time is up. */
    public static void tick(MinecraftServer server) {
        if (HELD.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        for (UUID owner : Set.copyOf(HELD.keySet())) {
            if (HELD.get(owner).expiresAt <= now) {
                release(server, owner);
            }
        }
    }

    /** Server stopped: the tickets are gone with the levels; forget them (singleplayer reopens a world). */
    public static void clear() {
        HELD.clear();
    }

    private static void remove(MinecraftServer server, UUID owner, HeldChunk chunk) {
        ServerLevel level = server.getLevel(chunk.level());
        if (level != null) {
            level.getChunkSource().removeRegionTicket(TYPE, chunk.chunk(), RADIUS, owner);
        }
    }
}
