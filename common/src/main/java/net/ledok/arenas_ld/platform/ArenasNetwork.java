package net.ledok.arenas_ld.platform;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Loader-neutral packet wiring. Common code declares payload types and registers receivers here;
 * each loader drains the declarations into its own API (Fabric's PayloadTypeRegistry and global
 * receivers at init, NeoForge's RegisterPayloadHandlersEvent). Receivers run on the main thread
 * on both loaders.
 */
public final class ArenasNetwork {
    private ArenasNetwork() {}

    /**
     * 4.61.0 (audit M14): the Arenas network protocol. <b>Bump it whenever any payload's codec, or the codec of an
     * Arenas data component synced to clients, changes</b> (fields added, removed, reordered or retyped; payloads
     * added or removed). Clients with a different number are refused at login with an "update your modpack" message
     * instead of failing mid-run with "Network Protocol Error". NeoForge uses it as the payload registrar's version;
     * Fabric registers the configuration channel {@link #protocolChannel()} and compares it at login (clients that
     * predate 4.61.0 have no such channel and are let in). See README "Network protocol".
     */
    public static final int PROTOCOL = 1;

    /** The path prefix of the Fabric protocol channel: {@code arenas_ld:protocol_<number>}. */
    public static final String PROTOCOL_CHANNEL_PREFIX = "protocol_";

    /** 4.61.0 (audit M14): {@code arenas_ld:protocol_<PROTOCOL>}, the channel a client registers to show its protocol. */
    public static ResourceLocation protocolChannel() {
        return ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, PROTOCOL_CHANNEL_PREFIX + PROTOCOL);
    }

    /**
     * 4.61.0 (audit M14): the Arenas protocol a client announced through its registered channels: {@link #PROTOCOL}
     * when it has ours, else the number of another {@code arenas_ld:protocol_<n>} channel, else -1 (a client from
     * before the check, or without Arenas_LD).
     */
    public static int clientProtocol(Collection<ResourceLocation> channels) {
        int found = -1;
        for (ResourceLocation channel : channels) {
            if (!channel.getNamespace().equals(ArenasLdMod.MOD_ID)
                || !channel.getPath().startsWith(PROTOCOL_CHANNEL_PREFIX)) {
                continue;
            }
            try {
                int number = Integer.parseInt(channel.getPath().substring(PROTOCOL_CHANNEL_PREFIX.length()));
                if (number == PROTOCOL) {
                    return PROTOCOL;
                }
                found = Math.max(found, number);
            } catch (NumberFormatException ignored) {
                // not a protocol number; ignore
            }
        }
        return found;
    }

    public record PayloadDecl<T extends CustomPacketPayload>(
            CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {}

    /** What a server-bound receiver sees — shaped like Fabric's context so handler bodies read the same. */
    public record ServerContext(ServerPlayer player, CustomPacketPayload.Type<?> payload) {
        public MinecraftServer server() {
            return player.server;
        }

        /**
         * Runs {@code task} on the server thread with this packet marked as the one being handled.
         * On Fabric the receiver itself already runs as a queued server task, so a plain
         * {@code server().execute} queues the body again and it would run after the mark is gone;
         * handlers use this instead so the admin change log can tell which packet asked.
         */
        public void execute(Runnable task) {
            server().execute(() -> withPayload(payload, task));
        }
    }

    @FunctionalInterface
    public interface ServerReceiver<T extends CustomPacketPayload> {
        void receive(T payload, ServerContext context);
    }

    private static final List<PayloadDecl<?>> C2S = new ArrayList<>();
    private static final List<PayloadDecl<?>> S2C = new ArrayList<>();
    private static final Map<CustomPacketPayload.Type<?>, ServerReceiver<?>> SERVER_RECEIVERS = new ConcurrentHashMap<>();
    private static final Map<CustomPacketPayload.Type<?>, Consumer<CustomPacketPayload>> CLIENT_RECEIVERS = new ConcurrentHashMap<>();

    public static <T extends CustomPacketPayload> void playC2S(
            CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
        C2S.add(new PayloadDecl<>(type, codec));
    }

    public static <T extends CustomPacketPayload> void playS2C(
            CustomPacketPayload.Type<T> type, StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
        S2C.add(new PayloadDecl<>(type, codec));
    }

    public static <T extends CustomPacketPayload> void registerServerReceiver(
            CustomPacketPayload.Type<T> type, ServerReceiver<T> receiver) {
        SERVER_RECEIVERS.put(type, receiver);
    }

    /**
     * Client receivers are registered from client-only code (see ArenasClientNetwork), which wraps
     * the client context in; this map only ever holds plain consumers, so it is safe to reference
     * from a dedicated server.
     */
    public static void registerClientReceiver(CustomPacketPayload.Type<?> type, Consumer<CustomPacketPayload> receiver) {
        CLIENT_RECEIVERS.put(type, receiver);
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        ArenasPlatform.INSTANCE.sendToPlayer(player, payload);
    }

    public static void sendToServer(CustomPacketPayload payload) {
        ArenasPlatform.INSTANCE.sendToServer(payload);
    }

    /** 4.61.0: whether the connected server takes this payload type (see {@link ArenasPlatform#canSendToServer}). */
    public static boolean canSendToServer(CustomPacketPayload.Type<?> type) {
        return ArenasPlatform.INSTANCE.canSendToServer(type);
    }

    // ── For the loader glue ────────────────────────────────────────────────

    public static List<PayloadDecl<?>> c2sPayloads() {
        return Collections.unmodifiableList(C2S);
    }

    public static List<PayloadDecl<?>> s2cPayloads() {
        return Collections.unmodifiableList(S2C);
    }

    @SuppressWarnings("unchecked")
    public static <T extends CustomPacketPayload> void dispatchServer(T payload, ServerPlayer player) {
        ServerReceiver<T> receiver = (ServerReceiver<T>) SERVER_RECEIVERS.get(payload.type());
        if (receiver != null) {
            // Marked here for receivers that act right away; bodies handed to ServerContext.execute
            // carry the mark with them, wherever the loader runs them (see ServerContext.execute).
            withPayload(payload.type(), () -> receiver.receive(payload, new ServerContext(player, payload.type())));
        }
    }

    private static void withPayload(CustomPacketPayload.Type<?> type, Runnable task) {
        CustomPacketPayload.Type<?> previous = CURRENT_C2S.get();
        CURRENT_C2S.set(type);
        try {
            task.run();
        } finally {
            if (previous == null) {
                CURRENT_C2S.remove();
            } else {
                CURRENT_C2S.set(previous);
            }
        }
    }

    private static final ThreadLocal<CustomPacketPayload.Type<?>> CURRENT_C2S = new ThreadLocal<>();

    /** The id of the client packet being handled on this thread right now, or null. */
    public static @org.jetbrains.annotations.Nullable String currentServerPayloadId() {
        CustomPacketPayload.Type<?> type = CURRENT_C2S.get();
        return type == null ? null : type.id().toString();
    }

    public static void dispatchClient(CustomPacketPayload payload) {
        Consumer<CustomPacketPayload> receiver = CLIENT_RECEIVERS.get(payload.type());
        if (receiver != null) {
            receiver.accept(payload);
        }
    }
}
