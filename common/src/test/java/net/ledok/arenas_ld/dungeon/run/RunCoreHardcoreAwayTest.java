package net.ledok.arenas_ld.dungeon.run;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.62.2: the time a hardcore raid or arena player has to come back. */
class RunCoreHardcoreAwayTest {
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");

    @Test
    void overOnlyPastTheLimit() {
        RunCore core = new RunCore();
        assertFalse(core.isHardcoreAwayOver(PLAYER, 1_000_000L), "never away");
        core.markHardcoreAway(PLAYER, 100L);
        assertTrue(core.isHardcoreAway(PLAYER));
        assertFalse(core.isHardcoreAwayOver(PLAYER, 100L + RunCore.HARDCORE_REJOIN_TICKS));
        assertTrue(core.isHardcoreAwayOver(PLAYER, 101L + RunCore.HARDCORE_REJOIN_TICKS));
    }

    @Test
    void comingBackClearsIt() {
        RunCore core = new RunCore();
        core.markDisconnected(PLAYER, 100L);
        core.markHardcoreAway(PLAYER, 100L);
        core.clearDisconnected(PLAYER);
        assertFalse(core.isHardcoreAway(PLAYER));
        assertFalse(core.isDisconnected(PLAYER));
    }

    @Test
    void aPlainDisconnectIsNotHardcore() {
        RunCore core = new RunCore();
        core.markDisconnected(PLAYER, 100L);
        assertFalse(core.isHardcoreAwayOver(PLAYER, 1_000_000L));
    }
}
