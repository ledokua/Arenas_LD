package net.ledok.arenas_ld.raid.screen;

import net.ledok.arenas_ld.util.AttributeData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.List;

/**
 * What the raid boss spawner screen shows, from the server (4.46.0: not just the position). The client may not have
 * the block entity at all (a far spawner's chunk isn't loaded there), and its copy may be stale.
 */
public record RaidBossSpawnerData(BlockPos blockPos, String mobId, int respawnPoints, List<AttributeData> attributes) {
    public static final StreamCodec<FriendlyByteBuf, RaidBossSpawnerData> CODEC = StreamCodec.of(
            (buf, value) -> {
                buf.writeBlockPos(value.blockPos);
                buf.writeUtf(value.mobId);
                buf.writeVarInt(value.respawnPoints);
                AttributeData.LIST_STREAM_CODEC.encode(buf, value.attributes);
            },
            (buf) -> new RaidBossSpawnerData(buf.readBlockPos(), buf.readUtf(), buf.readVarInt(),
                AttributeData.LIST_STREAM_CODEC.decode(buf))
    );

    public RaidBossSpawnerData withAttributes(List<AttributeData> attributes) {
        return new RaidBossSpawnerData(blockPos, mobId, respawnPoints, List.copyOf(attributes));
    }
}
