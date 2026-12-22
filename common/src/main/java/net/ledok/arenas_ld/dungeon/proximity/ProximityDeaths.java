package net.ledok.arenas_ld.dungeon.proximity;

import net.minecraft.world.entity.Entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 4.63.0: which mobs of the proximity encounters fighting now died (as opposed to went missing: discarded, unloaded,
 * moved to another dimension). A proximity run is only won by a recorded death of its tracked final boss, never by
 * its boss simply not being found. The run watches its active encounter's mobs; {@code LivingEntity.die} and
 * {@code Entity.remove(KILLED)} report here. A death is only a hint: the run confirms it (the mob is gone or no
 * longer alive) before it counts, so a boss whose death another mod cancels (a revive) is not taken for dead.
 *
 * <p>Server thread only. Holds the watched UUIDs of the active encounters (a handful); empty otherwise, so the hooks
 * cost one map lookup on an entity's death.
 */
public final class ProximityDeaths {
    /** Watched mob → whether it died. */
    private static final Map<UUID, Boolean> WATCHED = new HashMap<>();

    private ProximityDeaths() {
    }

    public static void watch(UUID mob) {
        WATCHED.putIfAbsent(mob, false);
    }

    public static void unwatch(UUID mob) {
        WATCHED.remove(mob);
    }

    /** Whether a watched mob was reported dead. */
    public static boolean died(UUID mob) {
        return Boolean.TRUE.equals(WATCHED.get(mob));
    }

    /** A reported death turned out not to be one (the mob is alive again): forget it. */
    public static void revoke(UUID mob) {
        WATCHED.computeIfPresent(mob, (id, dead) -> false);
    }

    /** {@code LivingEntity.die} (not already dead) or {@code Entity.remove(KILLED)}. */
    public static void onDeath(Entity entity) {
        if (!WATCHED.isEmpty() && WATCHED.containsKey(entity.getUUID())) {
            WATCHED.put(entity.getUUID(), true);
        }
    }

    /** Server stopped. */
    public static void clear() {
        WATCHED.clear();
    }

    /** Game tests: how many mobs are watched. */
    public static int watchedCount() {
        return WATCHED.size();
    }
}
