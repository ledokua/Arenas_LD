package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.util.AttributeData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/** {@code attributes}: the server's list (4.46.0), so the attribute editor never reads the client's block entity. */
public record MobSpawnerData(BlockPos blockPos, String mobId, int spawnCount, int wave, List<BlockPos> spawnOffsets, String name,
                             List<AttributeData> attributes) {
    public static final StreamCodec<RegistryFriendlyByteBuf, MobSpawnerData> STREAM_CODEC = StreamCodec.of(
        (buf, data) -> {
            buf.writeBlockPos(data.blockPos);
            buf.writeUtf(data.mobId);
            buf.writeVarInt(data.spawnCount);
            buf.writeVarInt(data.wave);
            buf.writeVarInt(data.spawnOffsets.size());
            for (BlockPos pos : data.spawnOffsets) {
                buf.writeBlockPos(pos);
            }
            buf.writeUtf(data.name);
            AttributeData.LIST_STREAM_CODEC.encode(buf, data.attributes);
        },
        buf -> {
            BlockPos blockPos = buf.readBlockPos();
            String mobId = buf.readUtf();
            int spawnCount = buf.readVarInt();
            int wave = buf.readVarInt();
            int offsetCount = buf.readVarInt();
            List<BlockPos> offsets = new ArrayList<>(offsetCount);
            for (int i = 0; i < offsetCount; i++) {
                offsets.add(buf.readBlockPos());
            }
            String name = buf.readUtf();
            List<AttributeData> attributes = AttributeData.LIST_STREAM_CODEC.decode(buf);
            return new MobSpawnerData(blockPos, mobId, spawnCount, wave, offsets, name, attributes);
        }
    );
}
