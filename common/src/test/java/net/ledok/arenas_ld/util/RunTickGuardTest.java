package net.ledok.arenas_ld.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.60.4 (audit H2): a failing run tick is caught, the run is ended after 20 failures, and left alone after 40. */
class RunTickGuardTest {
    @BeforeEach
    void reset() {
        RunTickGuard.resetForTest();
    }

    @Test
    void failingRunIsEndedThenQuarantined() {
        Object run = new Object();
        AtomicInteger ticks = new AtomicInteger();
        AtomicInteger ends = new AtomicInteger();
        Runnable failing = () -> {
            ticks.incrementAndGet();
            throw new AbstractMethodError("like 2026-12-06");
        };
        for (int i = 0; i < RunTickGuard.END_AFTER - 1; i++) {
            RunTickGuard.tick("dungeon", run, "test", failing, ends::incrementAndGet);
        }
        assertEquals(0, ends.get(), "not ended before 20 failures");
        RunTickGuard.tick("dungeon", run, "test", failing, ends::incrementAndGet);
        assertEquals(1, ends.get(), "ended at 20 failures in a row");
        for (int i = 0; i < RunTickGuard.END_AFTER; i++) {
            RunTickGuard.tick("dungeon", run, "test", failing, ends::incrementAndGet);
        }
        assertTrue(RunTickGuard.quarantined(run), "still failing 20 ticks later: no longer ticked");
        int before = ticks.get();
        RunTickGuard.tick("dungeon", run, "test", failing, ends::incrementAndGet);
        assertEquals(before, ticks.get(), "a quarantined run is skipped");
        assertEquals(1, ends.get(), "ended once");
    }

    @Test
    void successResetsTheCount() {
        Object run = new Object();
        AtomicInteger ends = new AtomicInteger();
        Runnable failing = () -> {
            throw new IllegalStateException("boom");
        };
        for (int i = 0; i < RunTickGuard.END_AFTER - 1; i++) {
            RunTickGuard.tick("raid", run, "test", failing, ends::incrementAndGet);
        }
        RunTickGuard.tick("raid", run, "test", () -> { }, ends::incrementAndGet);
        for (int i = 0; i < RunTickGuard.END_AFTER - 1; i++) {
            RunTickGuard.tick("raid", run, "test", failing, ends::incrementAndGet);
        }
        assertEquals(0, ends.get(), "a good tick in between resets the count");
        assertFalse(RunTickGuard.quarantined(run));
    }

    @Test
    void endingThatThrowsDoesNotEscape() {
        Object run = new Object();
        for (int i = 0; i < RunTickGuard.END_AFTER; i++) {
            RunTickGuard.tick("arena", run, "test", () -> {
                throw new IllegalStateException("tick");
            }, () -> {
                throw new IllegalStateException("end");
            });
        }
        assertFalse(RunTickGuard.quarantined(run), "not yet");
    }
}
