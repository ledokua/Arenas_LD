package net.ledok.arenas_ld.util;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Audit L22: a per-player token bucket for client actions that make the server rebuild and broadcast state (lobby
 * packets). A player may send {@code burst} at once, then {@code perSecond}; past that the action is dropped. Server
 * thread only; times are server ticks.
 */
public final class ActionRateLimit {
    private final double burst;
    private final double perTick;
    /** Per player: {tokens left, tick of the last refill}. */
    private final Map<UUID, double[]> buckets = new HashMap<>();

    public ActionRateLimit(int burst, double perSecond) {
        this.burst = Math.max(1, burst);
        this.perTick = Math.max(0, perSecond) / 20.0;
    }

    /** Takes one action's token at {@code tick}; false when the player is over the limit. */
    public boolean tryAcquire(UUID player, long tick) {
        double[] bucket = buckets.computeIfAbsent(player, p -> new double[]{burst, tick});
        double elapsed = Math.max(0, tick - bucket[1]);
        bucket[0] = Math.min(burst, bucket[0] + elapsed * perTick);
        bucket[1] = tick;
        if (bucket[0] < 1) {
            return false;
        }
        bucket[0] -= 1;
        return true;
    }

    public void forget(UUID player) {
        buckets.remove(player);
    }

    public void clear() {
        buckets.clear();
    }
}
