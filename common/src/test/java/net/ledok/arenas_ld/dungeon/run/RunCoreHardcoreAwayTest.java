package net.ledok.arenas_ld.dungeon.run;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.62.2: who dropped out of a raid or arena with one life each (they come back with the health they left with). */
class RunCoreHardcoreAwayTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");

    @Test
    void comingBackClearsIt() {
        RunCore core = new RunCore();
        core.markDisconnected(PLAYER, 100L);
        core.markHardcoreAway(PLAYER);
        assertTrue(core.isHardcoreAway(PLAYER));
        core.clearDisconnected(PLAYER);
        assertFalse(core.isHardcoreAway(PLAYER));
        assertFalse(core.isDisconnected(PLAYER));
    }

    @Test
    void aPlainDisconnectIsNotHardcore() {
        RunCore core = new RunCore();
        core.markDisconnected(PLAYER, 100L);
        assertFalse(core.isHardcoreAway(PLAYER));
    }
}
