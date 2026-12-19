package net.ledok.arenas_ld.fabric;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

/**
 * 4.61.0 (audit M14): the Arenas protocol check on Fabric. Both sides register a configuration-phase channel named
 * {@code arenas_ld:protocol_<ArenasNetwork.PROTOCOL>} (the client a receiver, so it announces the channel; the server
 * one too, so its own channel list is never empty and the channel exchange always happens). When the configuration
 * starts, the server reads the channels the client announced:
 * <ul>
 *   <li>its own protocol channel: let in;</li>
 *   <li>another {@code arenas_ld:protocol_<n>}: refused with an "update your modpack" message;</li>
 *   <li>none (an Arenas_LD client from before 4.61.0, or a client without Fabric API): let in and logged, so the
 *       check ships without forcing a pack update.</li>
 * </ul>
 * Nothing is ever sent on the channel; only its name matters.
 */
final class FabricProtocolCheck {
    private FabricProtocolCheck() {
    }

    /** The empty marker payload of the protocol channel. */
    record Marker() implements CustomPacketPayload {
        static final Marker INSTANCE = new Marker();
        static final Type<Marker> TYPE = new Type<>(ArenasNetwork.protocolChannel());
        static final StreamCodec<FriendlyByteBuf, Marker> CODEC = StreamCodec.unit(INSTANCE);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Common init (both sides): the payload types, the server receiver and the login check. */
    static void register() {
        PayloadTypeRegistry.configurationS2C().register(Marker.TYPE, Marker.CODEC);
        PayloadTypeRegistry.configurationC2S().register(Marker.TYPE, Marker.CODEC);
        ServerConfigurationNetworking.registerGlobalReceiver(Marker.TYPE, (payload, context) -> {
        });
        ServerConfigurationConnectionEvents.CONFIGURE.register(FabricProtocolCheck::check);
    }

    private static void check(ServerConfigurationPacketListenerImpl handler, MinecraftServer server) {
        int client = ArenasNetwork.clientProtocol(ServerConfigurationNetworking.getSendable(handler));
        String name = handler.getOwner() == null ? "?" : handler.getOwner().getName();
        if (client == ArenasNetwork.PROTOCOL) {
            return;
        }
        if (client < 0) {
            ArenasLdMod.LOGGER.info("[Arenas] {} announced no Arenas protocol (an Arenas_LD client from before 4.61.0); "
                + "let in, server protocol {}", name, ArenasNetwork.PROTOCOL);
            return;
        }
        ArenasLdMod.LOGGER.warn("[Arenas] Refused {}: Arenas protocol {} on the client, {} on the server", name, client,
            ArenasNetwork.PROTOCOL);
        // With a fallback: an older client may not have the key.
        handler.disconnect(Component.translatableWithFallback("message.arenas_ld.protocol_mismatch",
            "Arenas_LD versions differ (server protocol %s, client %s): update your modpack.",
            String.valueOf(ArenasNetwork.PROTOCOL), String.valueOf(client)));
    }
}
