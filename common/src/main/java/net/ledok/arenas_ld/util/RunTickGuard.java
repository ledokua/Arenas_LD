package net.ledok.arenas_ld.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Keeps one run's failing tick from crashing the server (4.60.4, audit H2). A run tick reaches code Arenas doesn't
 * control (loot tables, reward commands, other mods' listeners, teleports); vanilla turns any exception in a block
 * entity ticker into a "Ticking block entity" crash, and because the run is saved, the same step throws again after
 * every restart (the 2026-12-06 crash loop). Instead:
 * <ol>
 *   <li>Every failure is logged (the full stack on the first one and on the last before each step).</li>
 *   <li>After {@value #END_AFTER} failed ticks in a row the run is force-ended, as staff would
 *       ({@code /arenasld activity stop}): players go home through the normal end.</li>
 *   <li>If it still fails {@value #END_AFTER} ticks after that (the failure is in the ending itself), the run is no
 *       longer ticked until the next restart, so the server keeps running; an admin can then look at it.</li>
 * </ol>
 * A successful tick resets the count. Server thread only; the state is kept per run object and dies with it.
 */
public final class RunTickGuard {
    /** Failed ticks in a row before the run is force-ended (one second). */
    public static final int END_AFTER = 20;

    /** Own logger: the unit test runs without the mod (and its platform services) loaded. */
    private static final Logger LOGGER = LoggerFactory.getLogger("arenas_ld");
    private static final Map<Object, Integer> FAILURES = new WeakHashMap<>();
    private static final Set<Object> QUARANTINED = Collections.newSetFromMap(new WeakHashMap<>());

    private RunTickGuard() {
    }

    /**
     * Runs one run's tick.
     *
     * @param kind     "dungeon", "raid" or "arena", for the log
     * @param run      the run object (its identity is the key)
     * @param where    the instance, for the log
     * @param tick     the run's tick
     * @param forceEnd ends the run as staff would (may do nothing when it is already ending)
     */
    public static void tick(String kind, Object run, String where, Runnable tick, Runnable forceEnd) {
        if (QUARANTINED.contains(run)) {
            return;
        }
        try {
            tick.run();
            FAILURES.remove(run);
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Throwable t) {
            int failures = FAILURES.merge(run, 1, Integer::sum);
            if (failures == 1 || failures == END_AFTER || failures == 2 * END_AFTER) {
                LOGGER.error("[Arenas] The {} run at {} failed its tick ({} in a row)", kind, where, failures, t);
            } else {
                LOGGER.warn("[Arenas] The {} run at {} failed its tick again ({} in a row): {}", kind, where,
                    failures, String.valueOf(t));
            }
            if (failures == END_AFTER) {
                LOGGER.error("[Arenas] Ending the {} run at {} after {} failed ticks", kind, where, failures);
                try {
                    forceEnd.run();
                } catch (OutOfMemoryError e) {
                    throw e;
                } catch (Throwable endError) {
                    LOGGER.error("[Arenas] Ending the {} run at {} failed too", kind, where, endError);
                }
            } else if (failures >= 2 * END_AFTER) {
                QUARANTINED.add(run);
                FAILURES.remove(run);
                LOGGER.error("[Arenas] The {} run at {} still fails after it was ended; it is no longer ticked "
                    + "until the next restart. Its players may need /exit or a relog; check the log above.", kind, where);
            }
        }
    }

    /** Game tests: forget every failure and quarantine. */
    public static void resetForTest() {
        FAILURES.clear();
        QUARANTINED.clear();
    }

    /** Whether the run stopped being ticked (game tests, diagnostics). */
    public static boolean quarantined(Object run) {
        return QUARANTINED.contains(run);
    }
}
