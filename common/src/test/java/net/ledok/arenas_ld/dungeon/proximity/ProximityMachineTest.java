package net.ledok.arenas_ld.dungeon.proximity;

import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine.Action;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine.Settings;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine.State;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.63.0: the proximity activation state machine, without a world. */
class ProximityMachineTest {

    /** warning 20 ticks, check every 5, 1 player, retry after 10, 2 retries. */
    private static final Settings SETTINGS = new Settings(20, 5, 1, 10, 2);

    /** A presence count the test sets, counting how often the machine asks. */
    private static final class Presence {
        int inside;
        int asked;

        int get() {
            asked++;
            return inside;
        }
    }

    /** Ticks until the machine returns something other than NONE (at most {@code limit} ticks). */
    private static List<Action> run(ProximityMachine machine, Settings settings, Presence presence, int ticks) {
        List<Action> actions = new ArrayList<>();
        for (int i = 0; i < ticks; i++) {
            Action action = machine.tick(settings, presence::get);
            if (action != Action.NONE) {
                actions.add(action);
            }
        }
        return actions;
    }

    /** Ticks until {@code stop} is returned (included), at most {@code limit} ticks; the other actions on the way. */
    private static List<Action> runUntil(ProximityMachine machine, Settings settings, Presence presence, Action stop,
                                         int limit) {
        List<Action> actions = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            Action action = machine.tick(settings, presence::get);
            if (action != Action.NONE) {
                actions.add(action);
            }
            if (action == stop) {
                break;
            }
        }
        return actions;
    }

    @Test
    void dormantChecksOnlyEveryInterval() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        run(machine, SETTINGS, presence, 4);
        assertEquals(0, presence.asked, "no check before the interval");
        assertEquals(List.of(), run(machine, SETTINGS, presence, 1));
        assertEquals(1, presence.asked);
        run(machine, SETTINGS, presence, 10);
        assertEquals(3, presence.asked, "one check per 5 ticks");
        assertEquals(State.DORMANT, machine.state());
    }

    @Test
    void presenceWarnsThenCommitsOnce() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        assertEquals(List.of(Action.WARN), run(machine, SETTINGS, presence, 5));
        assertEquals(State.WARNING, machine.state());
        assertEquals(20, machine.warningLeft());
        List<Action> actions = run(machine, SETTINGS, presence, 20);
        assertEquals(List.of(Action.COMMIT), actions, "the spawn tick comes after warningTicks");
        assertEquals(State.WARNING, machine.state(), "stays WARNING until the caller reports");
        machine.committed();
        assertEquals(State.ACTIVE, machine.state());
        assertEquals(List.of(), run(machine, SETTINGS, presence, 100), "an active encounter never commits again");
        machine.cleared();
        assertEquals(State.CLEARED, machine.state());
    }

    @Test
    void leavingCancelsAndReentryWarnsAfresh() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        run(machine, SETTINGS, presence, 5);
        run(machine, SETTINGS, presence, 7);
        assertTrue(machine.warningLeft() < 20);
        presence.inside = 0;
        assertEquals(List.of(Action.CANCEL), run(machine, SETTINGS, presence, 5));
        assertEquals(State.DORMANT, machine.state());
        assertEquals(List.of(), run(machine, SETTINGS, presence, 40), "nobody inside: nothing happens");
        presence.inside = 1;
        assertEquals(List.of(Action.WARN), runUntil(machine, SETTINGS, presence, Action.WARN, 5));
        assertEquals(20, machine.warningLeft(), "a fresh, full warning");
    }

    @Test
    void minPlayersThreshold() {
        Settings two = new Settings(20, 5, 2, 10, 2);
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        assertEquals(List.of(), run(machine, two, presence, 20), "one of two needed");
        presence.inside = 2;
        assertEquals(List.of(Action.WARN), run(machine, two, presence, 5));
        presence.inside = 1;
        assertEquals(List.of(Action.CANCEL), run(machine, two, presence, 5), "below the threshold cancels");
    }

    @Test
    void asksForNoMoreThanStillStand() {
        Settings three = new Settings(20, 5, 3, 10, 2);
        assertEquals(3, three.forStanding(5).minPlayers(), "enough players: as the file says");
        assertEquals(2, three.forStanding(2).minPlayers());
        assertEquals(1, three.forStanding(0).minPlayers(), "never none");
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 2;
        assertEquals(List.of(), run(machine, three, presence, 20), "two of three");
        assertEquals(List.of(Action.WARN), run(machine, three.forStanding(2), presence, 5), "the third is out: two are all");
    }

    @Test
    void spawnTickRechecksPresence() {
        // Checks rarer than the warning: only the spawn tick looks again.
        Settings rare = new Settings(10, 100, 1, 10, 2);
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        assertEquals(List.of(Action.WARN), run(machine, rare, presence, 100));
        int asked = presence.asked;
        presence.inside = 0;
        assertEquals(List.of(Action.CANCEL), run(machine, rare, presence, 10));
        assertEquals(asked + 1, presence.asked, "asked once more, on the spawn tick");
        assertEquals(State.DORMANT, machine.state());

        presence.inside = 1;
        assertEquals(List.of(Action.WARN), run(machine, rare, presence, 100));
        assertEquals(List.of(Action.COMMIT), run(machine, rare, presence, 10));
    }

    @Test
    void blockedRetriesThenFails() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        for (int attempt = 1; attempt <= SETTINGS.maxRetries(); attempt++) {
            assertEquals(List.of(Action.WARN, Action.COMMIT), runUntil(machine, SETTINGS, presence, Action.COMMIT, 100),
                "attempt " + attempt);
            assertFalse(machine.blocked(SETTINGS));
            assertEquals(State.BLOCKED, machine.state());
            assertEquals(attempt, machine.blockedCount());
            assertEquals(List.of(), run(machine, SETTINGS, presence, SETTINGS.retryTicks() - 1), "waits");
            assertEquals(List.of(Action.RETRY), run(machine, SETTINGS, presence, 1));
            assertEquals(State.DORMANT, machine.state());
        }
        // The retry checks presence on its next tick, then warns afresh.
        assertEquals(Action.WARN, machine.tick(SETTINGS, presence::get));
        assertEquals(20, machine.warningLeft());
        assertEquals(List.of(Action.COMMIT), runUntil(machine, SETTINGS, presence, Action.COMMIT, 100));
        assertTrue(machine.blocked(SETTINGS), "one block more than maxRetries fails");
        assertEquals(State.FAILED, machine.state());
        assertEquals(List.of(), run(machine, SETTINGS, presence, 50));
    }

    @Test
    void aBlockedWaitDoesNotWarnWithNobodyInside() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        runUntil(machine, SETTINGS, presence, Action.COMMIT, 100);
        machine.blocked(SETTINGS);
        presence.inside = 0;
        assertEquals(List.of(Action.RETRY), run(machine, SETTINGS, presence, SETTINGS.retryTicks()));
        assertEquals(List.of(), run(machine, SETTINGS, presence, 50), "the party left: it stays dormant");
    }

    @Test
    void aSpawnResetsTheBlockedCount() {
        ProximityMachine machine = new ProximityMachine();
        Presence presence = new Presence();
        presence.inside = 1;
        runUntil(machine, SETTINGS, presence, Action.COMMIT, 100);
        machine.blocked(SETTINGS);
        assertEquals(List.of(Action.RETRY, Action.WARN, Action.COMMIT),
            runUntil(machine, SETTINGS, presence, Action.COMMIT, 100));
        machine.committed();
        assertEquals(0, machine.blockedCount());
        machine.reset();
        assertEquals(State.DORMANT, machine.state());
    }

    @Test
    void restoreDropsWarningsAndWaits() {
        ProximityMachine machine = new ProximityMachine();
        machine.restore(State.WARNING, 0);
        assertEquals(State.DORMANT, machine.state(), "a warning never survives a restart");
        machine.restore(State.BLOCKED, 2);
        assertEquals(State.DORMANT, machine.state());
        assertEquals(2, machine.blockedCount(), "the tries made so far count");
        machine.restore(State.ACTIVE, 0);
        assertEquals(State.ACTIVE, machine.state());
        assertEquals(State.DORMANT, State.of("nonsense"));
        for (State state : State.values()) {
            assertEquals(state, State.of(state.id()));
        }
    }

    @Test
    void settingsAreClamped() {
        Settings odd = new Settings(-5, 0, 0, 0, -1);
        assertEquals(0, odd.warningTicks());
        assertEquals(1, odd.checkInterval());
        assertEquals(1, odd.minPlayers());
        assertEquals(1, odd.retryTicks());
        assertEquals(0, odd.maxRetries());
        // No warning time: the spawn tick is the next tick, and it still checks presence.
        ProximityMachine machine = new ProximityMachine();
        AtomicInteger inside = new AtomicInteger(1);
        assertEquals(Action.WARN, machine.tick(odd, inside::get));
        assertEquals(Action.COMMIT, machine.tick(odd, inside::get));
    }
}
