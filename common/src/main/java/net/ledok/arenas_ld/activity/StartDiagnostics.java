package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.packet.LobbyNoticePayload;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Why a run did not start, and why a queue is still waiting (4.47.0). The start paths of the three
 * controllers used to return quietly on a held instance, a cooldown, a missing spawner or a party
 * that wasn't ready; now they name the reason to the party, and the last reason per activity is
 * kept for {@code /arenasld activity status}.
 *
 * <p>Nothing is saved: the state is per server (weakly keyed, so an integrated server's next world
 * starts clean) and only the latest refusal and queue reason per activity are kept. Server thread only.
 */
public final class StartDiagnostics {
    /** At most one queue-reason chat per activity in this many ticks (30 s), however often the reason flips. */
    static final long QUEUE_CHAT_INTERVAL_TICKS = 600L;

    private static final Map<MinecraftServer, Map<ResourceLocation, State>> STATES = new WeakHashMap<>();

    private StartDiagnostics() {
    }

    /** A start that was refused; each names its own chat line. */
    public enum Reason {
        /** A run is already going on that instance (a race: the controller checked a moment earlier). */
        RUN_ACTIVE,
        /** Another activity's run or start countdown holds the instance. */
        INSTANCE_HELD,
        /** The instance is on its cooldown. */
        COOLDOWN,
        /** The boss or arena spawner of the instance is gone, or its dimension is. */
        SPAWNER_MISSING,
        /** No member of the lobby is online at launch. */
        NOBODY_ONLINE,
        /** More members than the controller's party size allows. */
        PARTY_TOO_LARGE,
        /** A member isn't ready. */
        NOT_READY,
        /** A member is offline (reuses the lobby's existing line). */
        MEMBER_OFFLINE("message.arenas_ld.lobby.member_offline"),
        /** The free instance was taken between the check and the reservation. */
        NO_FREE_INSTANCE;

        private final String key;

        Reason() {
            this.key = "message.arenas_ld.start.refused." + name().toLowerCase(Locale.ROOT);
        }

        Reason(String key) {
            this.key = key;
        }

        public Component message(Object... args) {
            return Component.translatable(key, args).withStyle(ChatFormatting.RED);
        }
    }

    /** What one instance is doing, as far as the queue cares. */
    public enum Slot { FREE, RUNNING, COOLDOWN, HELD, REMOVING }

    /** Why the queue still waits. */
    public enum Wait {
        /** No usable instance at all (none linked, or every one waits to be unlinked). */
        NO_INSTANCES,
        /** Every usable instance has a run. */
        ALL_RUNNING,
        /** The next instance to come free is on its cooldown. */
        COOLDOWN,
        /** A start countdown or another activity holds the instance that is otherwise free. */
        HELD,
        /** An instance is free and the lobby at the front of the line has its turn to start. */
        FRONT_TURN;

        public Component message() {
            return Component.translatable("message.arenas_ld.start.wait." + name().toLowerCase(Locale.ROOT));
        }
    }

    private static final class State {
        @Nullable Component lastRefusal;
        long refusalTick;
        @Nullable Wait wait;
        long waitSinceTick;
        @Nullable Wait told;
        long toldTick;
    }

    /** The last refusal and the current queue reason of one activity, for the status command. */
    public record Snapshot(@Nullable Component lastRefusal, long refusalTick, @Nullable Wait queueWait, long waitSinceTick) {
    }

    /**
     * Refuses a start: logged, kept for the status command and, when {@code tell}, chatted to the
     * online party (and shown in the footer of their open lobby screen when {@code lobby} is known).
     */
    public static void refuse(ActivityHost host, @Nullable Lobby lobby, Collection<UUID> party, boolean tell,
                              Reason reason, Object... args) {
        Component message = reason.message(args);
        MinecraftServer server = server(host);
        if (server == null) {
            return;
        }
        ArenasLdMod.LOGGER.info("Start of {} refused: {} (party of {})", host.activityId(), reason, party.size());
        record(host, message);
        if (!tell) {
            return;
        }
        for (UUID member : party) {
            ServerPlayer player = server.getPlayerList().getPlayer(member);
            if (player != null) {
                player.sendSystemMessage(message);
                if (lobby != null) {
                    LobbyNoticePayload.send(player, lobby, message, LobbyNoticePayload.Severity.ERROR);
                }
            }
        }
    }

    /** Keeps a refusal that was already told some other way (entry gate, rental, tier off) for the status command. */
    public static void record(ActivityHost host, @Nullable Component message) {
        MinecraftServer server = server(host);
        ResourceLocation id = host.activityId();
        if (server == null || id == null || message == null) {
            return;
        }
        State state = state(server, id);
        state.lastRefusal = message;
        state.refusalTick = server.overworld() == null ? 0L : server.overworld().getGameTime();
    }

    /**
     * The queue's reason check, called about once a second while lobbies wait. The first reason of
     * a wait is only remembered (joining the queue already chatted a line); after that the waiting
     * lobbies are told when the reason changes, at most once per {@link #QUEUE_CHAT_INTERVAL_TICKS}.
     * With {@link Wait#FRONT_TURN} the front lobby is skipped: it got its own "instance free" line.
     *
     * @param queued the waiting lobbies, front first (stale ids already dropped)
     * @param slots  every instance of the controller
     */
    public static void queueTick(ActivityHost host, ServerLevel level, List<Lobby> queued, List<Slot> slots) {
        ResourceLocation id = host.activityId();
        if (id == null) {
            return;
        }
        if (queued.isEmpty()) {
            queueCleared(host);
            return;
        }
        long now = level.getGameTime();
        Wait wait = waitReason(slots);
        State state = state(level.getServer(), id);
        if (state.wait == null) {
            state.wait = wait;
            state.waitSinceTick = now;
            state.told = wait;
            state.toldTick = now;
            return;
        }
        if (state.wait != wait) {
            state.wait = wait;
            state.waitSinceTick = now;
        }
        if (wait == state.told || now - state.toldTick < QUEUE_CHAT_INTERVAL_TICKS) {
            return;
        }
        state.told = wait;
        state.toldTick = now;
        Component line = Component.translatable("message.arenas_ld.start.wait.line", wait.message())
            .withStyle(ChatFormatting.YELLOW);
        for (int i = wait == Wait.FRONT_TURN ? 1 : 0; i < queued.size(); i++) {
            Lobby lobby = queued.get(i);
            for (UUID member : lobby.members()) {
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(member);
                if (player != null) {
                    player.sendSystemMessage(line);
                    LobbyNoticePayload.send(player, lobby, line, LobbyNoticePayload.Severity.INFO);
                }
            }
        }
    }

    /** The queue emptied: the next wait starts fresh (its first reason is not chatted). */
    public static void queueCleared(ActivityHost host) {
        MinecraftServer server = server(host);
        ResourceLocation id = host.activityId();
        if (server == null || id == null) {
            return;
        }
        Map<ResourceLocation, State> states = STATES.get(server);
        State state = states == null ? null : states.get(id);
        if (state != null) {
            state.wait = null;
            state.told = null;
        }
    }

    /** What the status command shows; empty fields when nothing was refused or nobody waits. */
    public static Snapshot snapshot(MinecraftServer server, ResourceLocation id) {
        Map<ResourceLocation, State> states = STATES.get(server);
        State state = states == null ? null : states.get(id);
        return state == null ? new Snapshot(null, 0L, null, 0L)
            : new Snapshot(state.lastRefusal, state.refusalTick, state.wait, state.waitSinceTick);
    }

    /** The reason for a queue that waits, from what its instances do. */
    public static Wait waitReason(List<Slot> slots) {
        boolean usable = false;
        boolean cooldown = false;
        boolean held = false;
        for (Slot slot : slots) {
            switch (slot) {
                case FREE -> {
                    return Wait.FRONT_TURN;
                }
                case COOLDOWN -> cooldown = true;
                case HELD -> held = true;
                case RUNNING, REMOVING -> {
                }
            }
            usable |= slot != Slot.REMOVING;
        }
        if (!usable) {
            return Wait.NO_INSTANCES;
        }
        return cooldown ? Wait.COOLDOWN : held ? Wait.HELD : Wait.ALL_RUNNING;
    }

    private static State state(MinecraftServer server, ResourceLocation id) {
        return STATES.computeIfAbsent(server, unused -> new HashMap<>()).computeIfAbsent(id, unused -> new State());
    }

    private static @Nullable MinecraftServer server(ActivityHost host) {
        return host.asBlockEntity().getLevel() instanceof ServerLevel level ? level.getServer() : null;
    }
}
