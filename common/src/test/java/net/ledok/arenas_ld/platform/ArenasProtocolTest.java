package net.ledok.arenas_ld.platform;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 4.61.0 (audit M14): reading a client's Arenas protocol from its registered channels. */
class ArenasProtocolTest {
    private static ResourceLocation rl(String s) {
        return ResourceLocation.parse(s);
    }

    @Test
    void ownChannelIsThisProtocol() {
        assertEquals("arenas_ld:protocol_" + ArenasNetwork.PROTOCOL, ArenasNetwork.protocolChannel().toString());
        assertEquals(ArenasNetwork.PROTOCOL, ArenasNetwork.clientProtocol(
            List.of(rl("fabric:registry/sync"), ArenasNetwork.protocolChannel())));
    }

    @Test
    void oldClientsHaveNone() {
        assertEquals(-1, ArenasNetwork.clientProtocol(List.of()));
        assertEquals(-1, ArenasNetwork.clientProtocol(List.of(rl("fabric:registry/sync"), rl("other:protocol_7"),
            rl("arenas_ld:protocol_x"), rl("arenas_ld:run_hud"))));
    }

    @Test
    void otherNumbersAreReported() {
        int other = ArenasNetwork.PROTOCOL + 1;
        assertEquals(other, ArenasNetwork.clientProtocol(List.of(rl("arenas_ld:protocol_" + other))));
    }
}
