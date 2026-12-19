package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.dungeon.run.DungeonOutcome;
import net.ledok.arenas_ld.dungeon.run.DungeonPhase;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Audit L22/L17: when a controller marks its runs unsaved, and when it saves at once. */
class RunSaveCadenceTest {
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(2, 2);

    private static Map<UUID, RunParticipant> party(ParticipantStatus a, long lastSeen) {
        Map<UUID, RunParticipant> map = new LinkedHashMap<>();
        map.put(A, new RunParticipant(A, "a", a, lastSeen));
        map.put(B, new RunParticipant(B, "b", ParticipantStatus.ACTIVE, lastSeen));
        return map;
    }

    private static RunSaveCadence.Signature sig(DungeonPhase phase, DungeonOutcome outcome,
                                                Map<UUID, RunParticipant> party, int room) {
        return new RunSaveCadence.Signature().run(phase, outcome, outcome != DungeonOutcome.IN_PROGRESS, party,
            Map.of(), Map.of(), room);
    }

    private static RunSaveCadence.Signature none() {
        return new RunSaveCadence.Signature();
    }

    @Test
    void timersAloneMarkOnceAMinute() {
        RunSaveCadence cadence = new RunSaveCadence();
        assertEquals(RunSaveCadence.Action.MARK, cadence.decide(100, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS,
            party(ParticipantStatus.ACTIVE, 100), 0)), "first tick after a load: mark");
        for (long t = 101; t < 100 + RunSaveCadence.INTERVAL_TICKS; t++) {
            // The last-seen tick moves every tick; it is not part of the signature.
            assertEquals(RunSaveCadence.Action.NONE, cadence.decide(t, sig(DungeonPhase.RUNNING,
                DungeonOutcome.IN_PROGRESS, party(ParticipantStatus.ACTIVE, t), 0)), "tick " + t);
        }
        assertEquals(RunSaveCadence.Action.MARK, cadence.decide(100 + RunSaveCadence.INTERVAL_TICKS,
            sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS, party(ParticipantStatus.ACTIVE, 0), 0)));
    }

    @Test
    void stateChangesMarkAtOnce() {
        RunSaveCadence cadence = new RunSaveCadence();
        cadence.decide(0, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS, party(ParticipantStatus.ACTIVE, 0), 0));
        assertEquals(RunSaveCadence.Action.MARK, cadence.decide(1, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS,
            party(ParticipantStatus.DOWNED, 0), 0)), "a participant went down");
        assertEquals(RunSaveCadence.Action.MARK, cadence.decide(2, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS,
            party(ParticipantStatus.DOWNED, 0), 1)), "the next room");
        assertEquals(RunSaveCadence.Action.NONE, cadence.decide(3, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS,
            party(ParticipantStatus.DOWNED, 0), 1)), "nothing new");
        assertEquals(RunSaveCadence.Action.MARK, cadence.decide(4, new RunSaveCadence.Signature().run(DungeonPhase.RUNNING,
            DungeonOutcome.IN_PROGRESS, false, party(ParticipantStatus.DOWNED, 0), Map.of(A, 1), Map.of(), 1)),
            "a downed entry");
    }

    @Test
    void anEndedOrRemovedRunSavesAtOnce() {
        RunSaveCadence cadence = new RunSaveCadence();
        cadence.decide(0, sig(DungeonPhase.RUNNING, DungeonOutcome.IN_PROGRESS, party(ParticipantStatus.ACTIVE, 0), 2));
        RunSaveCadence.Signature won = sig(DungeonPhase.CLOSING, DungeonOutcome.WIN, party(ParticipantStatus.ACTIVE, 0), 2);
        assertEquals(RunSaveCadence.Action.SAVE_NOW, cadence.decide(1, won), "the payout happened: save now");
        assertEquals(List.of(A, B), won.endedPlayers());
        assertEquals(RunSaveCadence.Action.NONE, cadence.decide(2, sig(DungeonPhase.CLOSING, DungeonOutcome.WIN,
            party(ParticipantStatus.ACTIVE, 0), 2)), "still closing: once is enough");
        assertEquals(RunSaveCadence.Action.SAVE_NOW, cadence.decide(3, none()), "the run went away");
        assertEquals(RunSaveCadence.Action.NONE, cadence.decide(4, none()), "no runs: nothing");
    }

    @Test
    void aRemovedPlayerIsNotSaved() {
        RunSaveCadence.Signature lost = sig(DungeonPhase.CLOSING, DungeonOutcome.LOSS_FORCED,
            party(ParticipantStatus.REMOVED, 0), 0);
        assertEquals(List.of(B), lost.endedPlayers());
    }
}
