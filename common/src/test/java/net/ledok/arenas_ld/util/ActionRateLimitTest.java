package net.ledok.arenas_ld.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Audit L22: the lobby packet limit. */
class ActionRateLimitTest {
    @Test
    void burstThenRefill() {
        ActionRateLimit limit = new ActionRateLimit(20, 10);
        UUID a = new UUID(0, 1);
        UUID b = new UUID(0, 2);
        for (int i = 0; i < 20; i++) {
            assertTrue(limit.tryAcquire(a, 100), "burst " + i);
        }
        assertFalse(limit.tryAcquire(a, 100), "over the burst");
        assertTrue(limit.tryAcquire(b, 100), "players are apart");
        assertFalse(limit.tryAcquire(a, 101), "half a token after one tick");
        assertTrue(limit.tryAcquire(a, 102), "10 a second: one every 2 ticks");
        assertTrue(limit.tryAcquire(a, 1000) && limit.tryAcquire(a, 1000), "refilled after a while");
        limit.forget(a);
        for (int i = 0; i < 20; i++) {
            assertTrue(limit.tryAcquire(a, 1000), "forgotten: a full burst again " + i);
        }
    }
}
