package net.ledok.arenas_ld.dungeon.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The mob spawner screen's Apply (4.48.0): mob id, count and wave. {@code spawnOffsets} is present only when the
 * builder added or removed positions on the screen; when empty the server keeps its own list, so positions placed
 * with the Dungeon Tool while the screen was open survive. Ops only (BuilderAccess), values clamped by
 * {@code EntityDefinition.sanitized()}.
 */
public record SpawnerSetBasicsPayload(BlockPos blockPos, String mobId, int spawnCount, int wave,
                                      Optional<List<BlockPos>> spawnOffsets) implements CustomPacketPayload {
    public static final Type<SpawnerSetBasicsPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "spawner_set_basics"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SpawnerSetBasicsPayload> STREAM_CODEC = StreamCodec.of(
        (buf, data) -> {
            buf.writeBlockPos(data.blockPos);
            buf.writeUtf(data.mobId, 256);
            buf.writeVarInt(data.spawnCount);
            buf.writeVarInt(data.wave);
            buf.writeBoolean(data.spawnOffsets.isPresent());
            if (data.spawnOffsets.isPresent()) {
                // Never more than the decoder accepts, so an honest sender is clamped instead of disconnected.
                List<BlockPos> offsets = data.spawnOffsets.get();
                int count = Math.min(offsets.size(), net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition.MAX_SPAWN_POSITIONS);
                buf.writeVarInt(count);
                for (int i = 0; i < count; i++) {
                    buf.writeBlockPos(offsets.get(i));
                }
            }
        },
        buf -> {
            BlockPos blockPos = buf.readBlockPos();
            String mobId = buf.readUtf(256);
            int spawnCount = buf.readVarInt();
            int wave = buf.readVarInt();
            Optional<List<BlockPos>> offsets = Optional.empty();
            if (buf.readBoolean()) {
                int count = ByteBufCodecs.readCount(buf, net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition.MAX_SPAWN_POSITIONS);
                List<BlockPos> list = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    list.add(buf.readBlockPos());
                }
                offsets = Optional.of(List.copyOf(list));
            }
            return new SpawnerSetBasicsPayload(blockPos, mobId, spawnCount, wave, offsets);
        }
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
