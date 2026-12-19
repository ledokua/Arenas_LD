package net.ledok.arenas_ld.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RespawnDelaysTest {
    @Test
    void perDeathExtraGrowsAndCaps() {
        assertEquals(0, RespawnDelays.perDeathExtra(0, 100, 1200));
        assertEquals(100, RespawnDelays.perDeathExtra(1, 100, 1200));
        assertEquals(500, RespawnDelays.perDeathExtra(5, 100, 1200));
        assertEquals(1200, RespawnDelays.perDeathExtra(40, 100, 1200));
        assertEquals(0, RespawnDelays.perDeathExtra(3, -5, 1200));
        assertEquals(0, RespawnDelays.perDeathExtra(3, 100, 0));
    }

    @Test
    void togetherRespawnWaitsForTheNextClockTick() {
        // Clock every 600 ticks from the raid's start.
        assertEquals(0, RespawnDelays.ticksToTogetherRespawn(1200, 0, 600), "on a tick with no own wait: now");
        assertEquals(500, RespawnDelays.ticksToTogetherRespawn(700, 0, 600), "the next tick");
        assertEquals(500, RespawnDelays.ticksToTogetherRespawn(700, 300, 600), "own wait over before the next tick");
        assertEquals(1100, RespawnDelays.ticksToTogetherRespawn(700, 600, 600), "own wait pushes to the tick after");
        assertEquals(600, RespawnDelays.ticksToTogetherRespawn(600, 600, 600), "own wait ending on a tick");
    }

    /** Audit L12: the shared clock fires when a mark passed since the last check, not only on its exact tick. */
    @Test
    void togetherWaveFiresOnceAMarkPassed() {
        assertTrue(RespawnDelays.togetherWaveDue(1199, 1200, 600), "checked every tick: on the mark");
        assertFalse(RespawnDelays.togetherWaveDue(1200, 1201, 600), "the tick after a mark that was seen");
        assertFalse(RespawnDelays.togetherWaveDue(1150, 1199, 600), "no mark in between");
        assertTrue(RespawnDelays.togetherWaveDue(1195, 1210, 600), "the mark's own tick was skipped: still fires");
        assertTrue(RespawnDelays.togetherWaveDue(10, 1300, 600), "several marks skipped: fires once");
    }

    /** Audit L12: with no earlier check (a fresh run, or after a restart) only the mark itself counts, as before. */
    @Test
    void togetherWaveWithoutEarlierCheckNeedsTheExactMark() {
        assertTrue(RespawnDelays.togetherWaveDue(-1, 1200, 600));
        assertFalse(RespawnDelays.togetherWaveDue(-1, 1201, 600));
        assertTrue(RespawnDelays.togetherWaveDue(1200, 1200, 600), "a second look in the same tick agrees");
        assertFalse(RespawnDelays.togetherWaveDue(1300, 1250, 600), "a check point past now is ignored");
        assertTrue(RespawnDelays.togetherWaveDue(-1, 0, 600), "the raid's start is a mark");
        assertTrue(RespawnDelays.togetherWaveDue(5, 6, 0), "a wave below 1 counts as every tick");
    }
}
