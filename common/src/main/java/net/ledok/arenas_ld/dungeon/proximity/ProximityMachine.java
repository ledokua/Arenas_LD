package net.ledok.arenas_ld.dungeon.proximity;

import java.util.Locale;
import java.util.function.IntSupplier;

/**
 * 4.63.0: when the current encounter of a proximity dungeon run starts, as a world-free state machine (unit tested
 * without a server). The run calls {@link #tick} once per server tick for the one current encounter and does what the
 * returned {@link Action} says; the presence count (eligible party members whose feet are in one of the encounter's
 * trigger boxes) is only asked for on a check tick and on the spawn tick, so it costs a few box tests per player every
 * {@link Settings#checkInterval} ticks.
 *
 * <pre>
 * DORMANT --(check: inside &gt;= minPlayers)--&gt; WARNING (warningTicks)
 * WARNING --(check: inside &lt; minPlayers)--&gt; DORMANT          (CANCEL; a later entry earns a fresh warning)
 * WARNING --(spawn tick: inside &lt; minPlayers)--&gt; DORMANT     (CANCEL)
 * WARNING --(spawn tick: inside &gt;= minPlayers)--&gt; COMMIT asked: the caller spawns, then reports
 *     committed() --&gt; ACTIVE
 *     blocked()   --&gt; BLOCKED (retryTicks) --&gt; DORMANT (presence checked fresh), or FAILED after maxRetries
 * ACTIVE  --(the caller sees the pack cleared)--&gt; cleared() --&gt; CLEARED (the caller moves to the next encounter: reset())
 * </pre>
 *
 * Nothing is remembered about who stood where: a scout who leaves before the encounter is current leaves nothing
 * behind, and every warning needs presence now. A restart drops a warning or a blocked wait back to DORMANT
 * ({@link #restore}).
 */
public final class ProximityMachine {

    /**
     * The activation policy (the file's {@code proximity} object).
     *
     * @param warningTicks  ticks from the warning to the spawn tick
     * @param checkInterval ticks between presence checks (at least 1)
     * @param minPlayers    eligible players inside needed to start and to keep a warning (at least 1)
     * @param retryTicks    after a blocked commit, ticks before presence may warn again (at least 1)
     * @param maxRetries    blocked commits allowed after the first; one more fails the encounter
     */
    public record Settings(int warningTicks, int checkInterval, int minPlayers, int retryTicks, int maxRetries) {
        public static final Settings DEFAULT = new Settings(60, 5, 1, 40, 5);

        public Settings {
            warningTicks = Math.max(0, warningTicks);
            checkInterval = Math.max(1, checkInterval);
            minPlayers = Math.max(1, minPlayers);
            retryTicks = Math.max(1, retryTicks);
            maxRetries = Math.max(0, maxRetries);
        }

        /** With a party of fewer left standing, asks for no more than those (at least 1): else the encounter could never start. */
        public Settings forStanding(int standing) {
            return minPlayers <= Math.max(1, standing) ? this
                : new Settings(warningTicks, checkInterval, standing, retryTicks, maxRetries);
        }
    }

    public enum State {
        /** Waiting for presence; nothing is shown or spawned. */
        DORMANT,
        /** Presence started the warning; the encounter spawns at its end unless everybody leaves. */
        WARNING,
        /** The last commit found a mob with no free spot; waiting before presence may warn again. */
        BLOCKED,
        /** The pack is out; the caller tracks it until it is cleared. */
        ACTIVE,
        /** The pack was cleared. */
        CLEARED,
        /** Blocked too often: the encounter can't start, the run ends without a win. */
        FAILED;

        /** For saves and logs. */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The state saved as {@link #id()}; unknown text reads as DORMANT. */
        public static State of(String id) {
            for (State state : values()) {
                if (state.id().equals(id)) {
                    return state;
                }
            }
            return DORMANT;
        }
    }

    /** What the caller does after a {@link #tick}. */
    public enum Action {
        NONE,
        /** A warning started: show it (markers, "Get ready") and log. */
        WARN,
        /** The warning was called off (nobody eligible inside): hide it and log. */
        CANCEL,
        /** The spawn tick: spawn the pack now and report {@link #committed()} or {@link #blocked}. */
        COMMIT,
        /** A blocked wait ended: presence is checked again from the next tick. */
        RETRY
    }

    private State state = State.DORMANT;
    /** WARNING: ticks left until the spawn tick. */
    private int warningLeft;
    /** BLOCKED: ticks left of the wait. */
    private int retryLeft;
    /** Ticks since the last presence check. */
    private int sinceCheck;
    /** Blocked commits of this encounter so far. */
    private int blockedCount;
    /** The eligible count at the last check (logs and the HUD). */
    private int lastEligible;

    public State state() {
        return state;
    }

    public int warningLeft() {
        return state == State.WARNING ? warningLeft : 0;
    }

    public int retryLeft() {
        return state == State.BLOCKED ? retryLeft : 0;
    }

    public int blockedCount() {
        return blockedCount;
    }

    public int lastEligible() {
        return lastEligible;
    }

    /**
     * One server tick of the current encounter.
     *
     * @param eligibleInside how many eligible party members stand in the encounter's triggers now; only called on a
     *                       check tick and on the spawn tick
     */
    public Action tick(Settings settings, IntSupplier eligibleInside) {
        switch (state) {
            case DORMANT -> {
                if (++sinceCheck < settings.checkInterval()) {
                    return Action.NONE;
                }
                sinceCheck = 0;
                lastEligible = eligibleInside.getAsInt();
                if (lastEligible >= settings.minPlayers()) {
                    state = State.WARNING;
                    warningLeft = settings.warningTicks();
                    return Action.WARN;
                }
                return Action.NONE;
            }
            case WARNING -> {
                if (--warningLeft <= 0) {
                    // The spawn tick: presence is checked again, whatever the interval says.
                    sinceCheck = 0;
                    lastEligible = eligibleInside.getAsInt();
                    if (lastEligible < settings.minPlayers()) {
                        state = State.DORMANT;
                        return Action.CANCEL;
                    }
                    warningLeft = 0;
                    return Action.COMMIT; // stays WARNING until the caller reports
                }
                if (++sinceCheck >= settings.checkInterval()) {
                    sinceCheck = 0;
                    lastEligible = eligibleInside.getAsInt();
                    if (lastEligible < settings.minPlayers()) {
                        state = State.DORMANT;
                        return Action.CANCEL;
                    }
                }
                return Action.NONE;
            }
            case BLOCKED -> {
                if (--retryLeft <= 0) {
                    state = State.DORMANT;
                    // Checked on the next tick, not an interval later: whoever still stands there gets a fresh warning.
                    sinceCheck = settings.checkInterval() - 1;
                    return Action.RETRY;
                }
                return Action.NONE;
            }
            default -> {
                return Action.NONE; // ACTIVE, CLEARED, FAILED: the caller drives
            }
        }
    }

    /** The caller spawned the pack after {@link Action#COMMIT}. */
    public void committed() {
        state = State.ACTIVE;
        warningLeft = 0;
        blockedCount = 0;
    }

    /**
     * The caller could not spawn the pack after {@link Action#COMMIT} (a mob had no free spot, or nothing spawned).
     * Nothing was spawned, so a later commit can't duplicate a mob.
     *
     * @return true when this was one block too many: the encounter FAILED
     */
    public boolean blocked(Settings settings) {
        blockedCount++;
        warningLeft = 0;
        if (blockedCount > settings.maxRetries()) {
            state = State.FAILED;
            return true;
        }
        state = State.BLOCKED;
        retryLeft = settings.retryTicks();
        return false;
    }

    /** The encounter can't go on (its room is gone, its pack lost): FAILED. */
    public void fail() {
        state = State.FAILED;
    }

    /** The caller saw the ACTIVE pack cleared. */
    public void cleared() {
        state = State.CLEARED;
    }

    /** The next encounter: DORMANT, nothing carried over. */
    public void reset() {
        state = State.DORMANT;
        warningLeft = 0;
        retryLeft = 0;
        sinceCheck = 0;
        blockedCount = 0;
        lastEligible = 0;
    }

    /**
     * After a restart: a warning or a blocked wait goes back to DORMANT (presence is checked again; nothing spawns
     * because of a warning that started before), the rest stays.
     */
    public void restore(State saved, int savedBlockedCount) {
        reset();
        state = saved == State.WARNING || saved == State.BLOCKED ? State.DORMANT : saved;
        blockedCount = Math.max(0, savedBlockedCount);
    }

    @Override
    public String toString() {
        return state.id() + (state == State.WARNING ? "(" + warningLeft + ")" : state == State.BLOCKED ? "(" + retryLeft + ")" : "");
    }
}
