package net.ledok.arenas_ld.raid.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 4.61.0 (audit M12): the lobby owner takes their queued raid lobby out of the queue, keeping the party. Sent only when
 * the server can take it ({@link net.ledok.arenas_ld.platform.ArenasPlatform#canSendToServer}).
 */
public record RaidLeaveQueuePayload(BlockPos blockPos) implements CustomPacketPayload {
    public static final Type<RaidLeaveQueuePayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "raid_leave_queue"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RaidLeaveQueuePayload> STREAM_CODEC =
        StreamCodec.composite(
            BlockPos.STREAM_CODEC, RaidLeaveQueuePayload::blockPos,
            RaidLeaveQueuePayload::new
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
