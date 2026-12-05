package net.ledok.arenas_ld.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Optional;

/**
 * Server → a builder holding the Dungeon Tool in file mode with a Raid Boss Spawner selected (4.57.0): the raid file
 * it runs, reduced to what the overlay draws. Positions are relative to {@code anchor}. Its own packet type, so a
 * client older than 4.57.0 is never sent it. An empty {@code fileId} clears the view.
 */
public record RaidFileViewPayload(ResourceKey<Level> dimension, BlockPos anchor, String fileId, Optional<BlockPos> boxA,
                                  Optional<BlockPos> boxB, BlockPos entrance, List<BlockPos> respawns, BlockPos boss,
                                  String bossMob) implements CustomPacketPayload {
    public static final Type<RaidFileViewPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "raid_file_view"));

    public static final StreamCodec<FriendlyByteBuf, RaidFileViewPayload> STREAM_CODEC = StreamCodec.of(
        RaidFileViewPayload::write, RaidFileViewPayload::read);

    private static void write(FriendlyByteBuf buf, RaidFileViewPayload p) {
        buf.writeResourceKey(p.dimension());
        buf.writeBlockPos(p.anchor());
        buf.writeUtf(p.fileId());
        buf.writeOptional(p.boxA(), BlockPos.STREAM_CODEC);
        buf.writeOptional(p.boxB(), BlockPos.STREAM_CODEC);
        buf.writeBlockPos(p.entrance());
        buf.writeCollection(p.respawns(), BlockPos.STREAM_CODEC);
        buf.writeBlockPos(p.boss());
        buf.writeUtf(p.bossMob());
    }

    private static RaidFileViewPayload read(FriendlyByteBuf buf) {
        ResourceKey<Level> dimension = buf.readResourceKey(Registries.DIMENSION);
        BlockPos anchor = buf.readBlockPos();
        String id = buf.readUtf();
        Optional<BlockPos> a = buf.readOptional(BlockPos.STREAM_CODEC);
        Optional<BlockPos> b = buf.readOptional(BlockPos.STREAM_CODEC);
        BlockPos entrance = buf.readBlockPos();
        List<BlockPos> respawns = buf.readList(BlockPos.STREAM_CODEC);
        if (respawns.size() > 1024) {
            respawns = respawns.subList(0, 1024);
        }
        return new RaidFileViewPayload(dimension, anchor, id, a, b, entrance, List.copyOf(respawns), buf.readBlockPos(),
            buf.readUtf());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Clears the view. */
    public static RaidFileViewPayload none(ResourceKey<Level> dimension) {
        return new RaidFileViewPayload(dimension, BlockPos.ZERO, "", Optional.empty(), Optional.empty(), BlockPos.ZERO,
            List.of(), BlockPos.ZERO, "");
    }
}
