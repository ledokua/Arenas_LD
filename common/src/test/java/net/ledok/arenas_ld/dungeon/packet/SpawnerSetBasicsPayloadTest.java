package net.ledok.arenas_ld.dungeon.packet;

import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The mob spawner Apply packet (4.48.0) keeps "no position change" apart from "positions cleared". */
class SpawnerSetBasicsPayloadTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SpawnerSetBasicsPayload roundTrip(SpawnerSetBasicsPayload payload) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        SpawnerSetBasicsPayload.STREAM_CODEC.encode(buf, payload);
        SpawnerSetBasicsPayload decoded = SpawnerSetBasicsPayload.STREAM_CODEC.decode(buf);
        assertEquals(0, buf.readableBytes());
        return decoded;
    }

    @Test
    void roundTripsWithoutPositions() {
        SpawnerSetBasicsPayload payload = new SpawnerSetBasicsPayload(new BlockPos(1, 2, 3), "minecraft:zombie", 4, 2,
            Optional.empty());
        assertEquals(payload, roundTrip(payload));
    }

    @Test
    void roundTripsClearedAndSetPositions() {
        SpawnerSetBasicsPayload cleared = new SpawnerSetBasicsPayload(BlockPos.ZERO, "minecraft:husk", 0, 1,
            Optional.of(List.of()));
        assertEquals(cleared, roundTrip(cleared));
        SpawnerSetBasicsPayload set = new SpawnerSetBasicsPayload(BlockPos.ZERO, "minecraft:husk", 2, 1,
            Optional.of(List.of(new BlockPos(1, 0, 0), new BlockPos(-2, 1, 3))));
        assertEquals(set, roundTrip(set));
    }
}
