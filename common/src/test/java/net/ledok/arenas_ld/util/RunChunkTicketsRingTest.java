package net.ledok.arenas_ld.util;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.61.0 (audit M5): the ring of chunks whose entities the run tickets load around the held chunks. */
class RunChunkTicketsRingTest {
    private static RunChunkTickets.HeldChunk chunk(int x, int z) {
        return new RunChunkTickets.HeldChunk(Level.OVERWORLD, new ChunkPos(x, z));
    }

    @Test
    void oneChunkHasTheFiveByFiveAroundIt() {
        Set<RunChunkTickets.HeldChunk> ring = RunChunkTickets.ring(Set.of(chunk(0, 0)));
        assertEquals(24, ring.size());
        assertFalse(ring.contains(chunk(0, 0)), "a held chunk is not in its ring");
        assertTrue(ring.contains(chunk(2, -2)));
        assertFalse(ring.contains(chunk(3, 0)), "outside the ticket radius");
    }

    @Test
    void neighborsShareTheirRing() {
        Set<RunChunkTickets.HeldChunk> ring = RunChunkTickets.ring(Set.of(chunk(0, 0), chunk(1, 0)));
        assertEquals(6 * 5 - 2, ring.size());
        assertFalse(ring.contains(chunk(1, 0)));
    }

    @Test
    void ringKeepsTheChunksDimension() {
        Set<RunChunkTickets.HeldChunk> ring = RunChunkTickets.ring(
            Set.of(new RunChunkTickets.HeldChunk(Level.NETHER, new ChunkPos(5, 5))));
        assertTrue(ring.stream().allMatch(held -> held.level() == Level.NETHER));
    }
}
