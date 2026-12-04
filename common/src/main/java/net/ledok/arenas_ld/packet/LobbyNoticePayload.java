package net.ledok.arenas_ld.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;

import java.util.UUID;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server → lobby members (4.47.0): why a Start or Ready did not go through (entry gate, rental not picked, no free
 * instance, queue place, priority lost), shown in the footer of an open lobby screen for {@code lobbyId}, its own or
 * the hub-hosted view. The chat line is still sent next to it; a client not looking at that lobby ignores this.
 * Lobby ids are unique, so the id alone picks the screen (a controller without an activity id works too).
 */
public record LobbyNoticePayload(UUID lobbyId, Component message, Severity severity) implements CustomPacketPayload {
    public static final Type<LobbyNoticePayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "lobby_notice"));
    public static final StreamCodec<RegistryFriendlyByteBuf, LobbyNoticePayload> STREAM_CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeUUID(p.lobbyId());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.message());
            buf.writeByte(p.severity().ordinal());
        },
        buf -> new LobbyNoticePayload(buf.readUUID(), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf),
            Severity.of(buf.readByte())));

    /** How the footer colors it: info (queue place), warn (priority lost), error (a refusal). */
    public enum Severity {
        INFO, WARN, ERROR;

        static Severity of(int ordinal) {
            Severity[] all = values();
            return ordinal >= 0 && ordinal < all.length ? all[ordinal] : ERROR;
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Sends the notice to {@code player} (sendToPlayer skips a client without the channel). */
    public static void send(ServerPlayer player, Lobby lobby, Component message, Severity severity) {
        net.ledok.arenas_ld.platform.ArenasNetwork.sendToPlayer(player, new LobbyNoticePayload(lobby.lobbyId(), message, severity));
    }

    /** Sends the notice to every online member of {@code lobby}. */
    public static void toMembers(MinecraftServer server, Lobby lobby, Component message, Severity severity) {
        for (UUID member : lobby.members()) {
            ServerPlayer player = server.getPlayerList().getPlayer(member);
            if (player != null) {
                send(player, lobby, message, severity);
            }
        }
    }
}
