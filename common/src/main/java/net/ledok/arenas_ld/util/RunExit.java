package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * The one sequence for a single player leaving a run while the run goes on (or is already over):
 * dungeon, raid and arena each used to carry their own copy, and the copies drifted apart (the arena
 * never flagged an {@code /exit} as a forfeit, never hid the timer HUD on a hardcore death-out, and
 * kept an expired disconnect's way home in the run instead of persisting it). Each mode now only
 * supplies an {@link Adapter} over its own run class; the order of what players feel (sent home,
 * then out of the run, then their leftovers follow them) lives here.
 *
 * <p>Three ways out, all for one player:
 * <ul>
 *   <li>{@link #leave} — {@code /exit} or the "[Exit Now]" button, the player is online;</li>
 *   <li>{@link #expire} — offline past the disconnect grace;</li>
 *   <li>{@link #knockOut} — a mode that removes a player on a hardcore death (the arena).</li>
 * </ul>
 * The end of the whole run (finalize) stays per mode: rewards, team teardown and the boss differ too much.
 */
public final class RunExit {

    private RunExit() {
    }

    /** One mode's view of one run. Every method is about that run only. */
    public interface Adapter {
        /** "dungeon", "raid" or "arena": the part of the chat message keys, and the debug log. */
        String mode();

        Map<UUID, RunParticipant> participants();

        /** The run already ended (CLOSING): leaving only skips the close timer, it is no forfeit. */
        boolean ended();

        /** The game time to stamp the participant's removal with. */
        long now();

        @Nullable PlayerReturnPoint returnPoint(UUID player);

        void forgetReturnPoint(UUID player);

        /** Marks them REMOVED (if they are a participant) and drops their downed and disconnect state. */
        void markRemoved(UUID player, long now);

        /** Mode-wide indexes of who is in a run (the dungeon manager's). */
        default void unregister(UUID player) {
        }

        String busyReason();

        /** Gives back their prior scoreboard team (by name, works offline). */
        void leavePartyTeam(String playerName);

        RunLeftovers.RunKey leftoversKey();

        /** Out of the run for good: modes whose lobby lives on during the run let them go (the raid). */
        default void leftForGood(UUID player) {
        }

        /** Nobody is left after a leave from an ended run: close it out now instead of waiting out the timer. */
        void finishRun();
    }

    /**
     * {@code /exit}: the player leaves a run they are in. Mid-run it is a forfeit (no rewards for them,
     * the run goes on for the party, or ends as abandoned on its next tick if nobody is left); in an
     * ended run they only skip the close timer, and the last one out closes it.
     *
     * @return false if they are not (or no longer) in this run
     */
    public static boolean leave(MinecraftServer server, ServerPlayer player, Adapter run) {
        UUID uuid = player.getUUID();
        RunParticipant participant = run.participants().get(uuid);
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) {
            return false;
        }
        boolean midRun = !run.ended();
        if (midRun) {
            net.ledok.arenas_ld.stats.RunStats.markForfeit(uuid); // before they're out of the run
        }
        DebugLog.log("exit: {} leaves a {} run (mid-run: {})", player.getScoreboardName(), run.mode(), midRun);

        // Home first (game mode, health, effects as the return point says), then out of the run.
        PlayerReturnPoint rp = run.returnPoint(uuid);
        if (rp != null) {
            ReturnPoints.apply(server, player, rp);
        }
        run.forgetReturnPoint(uuid);
        leaveRun(server, uuid, participant.playerName(), run);
        RunHudSync.hide(player);
        run.leftForGood(uuid);

        if (midRun) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld." + run.mode() + ".exited_mid_run")
                .withStyle(ChatFormatting.YELLOW));
            ReturnPoints.broadcast(server, run.participants(), Component.translatable(
                "message.arenas_ld." + run.mode() + ".party_exited", participant.playerName())
                .withStyle(ChatFormatting.YELLOW), uuid);
            return true;
        }
        if (!anyRemaining(run)) {
            run.finishRun();
        }
        return true;
    }

    /**
     * The player stayed offline past the disconnect grace: out of the run. Their way home is persisted
     * ({@link PendingRestoreStore}) and used when they log in; their summons go now, pets and thrown items
     * wait for them.
     */
    public static void expire(MinecraftServer server, UUID uuid, Adapter run) {
        RunParticipant participant = run.participants().get(uuid);
        String name = participant != null ? participant.playerName() : uuid.toString().substring(0, 8);
        PlayerReturnPoint rp = run.returnPoint(uuid);
        if (rp != null) {
            PendingRestoreStore.get(server).put(uuid, rp);
            run.forgetReturnPoint(uuid);
        }
        DownedSpectators.forget(uuid);
        leaveRun(server, uuid, participant != null ? name : null, run);
        run.leftForGood(uuid);
        ReturnPoints.broadcast(server, run.participants(), Component.translatable(
            "message.arenas_ld." + run.mode() + ".party_removed", name).withStyle(ChatFormatting.RED), uuid);
    }

    /**
     * A hardcore death that takes the player out of the run (the arena; dungeon and raid keep them as
     * spectators instead). Not a forfeit. They are sent home and told {@code message}.
     */
    public static void knockOut(MinecraftServer server, ServerPlayer player, Adapter run, Component message) {
        UUID uuid = player.getUUID();
        RunParticipant participant = run.participants().get(uuid);
        if (participant == null || participant.status() == ParticipantStatus.REMOVED) {
            return;
        }
        PlayerReturnPoint rp = run.returnPoint(uuid);
        if (rp != null) {
            ReturnPoints.sendHome(server, uuid, rp); // they may already be off the player list
        }
        run.forgetReturnPoint(uuid);
        leaveRun(server, uuid, participant.playerName(), run);
        RunHudSync.hide(player);
        run.leftForGood(uuid);
        player.sendSystemMessage(message);
    }

    /** What every way out shares once the player is on their way home. */
    private static void leaveRun(MinecraftServer server, UUID uuid, @Nullable String playerName, Adapter run) {
        run.markRemoved(uuid, run.now());
        run.unregister(uuid);
        BusyStateCompat.clearBusy(uuid, run.busyReason());
        if (playerName != null) {
            run.leavePartyTeam(playerName);
        }
        // After the teleport: summons go, pets and thrown items follow them home.
        RunLeftovers.left(server, uuid, run.leftoversKey());
    }

    private static boolean anyRemaining(Adapter run) {
        for (RunParticipant participant : run.participants().values()) {
            if (participant.status() != ParticipantStatus.REMOVED) {
                return true;
            }
        }
        return false;
    }
}
