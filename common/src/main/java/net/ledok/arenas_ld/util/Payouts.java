package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Runs the steps of a payout so that one failing step (a broken loot table, another mod's hook on XP or items) stays one
 * failing step. {@link RunTickGuard} runs a failed tick again, so an exception leaving a payout paid everyone before it
 * once more on every retry, and the run never reached its end (audit 2027-01-02, H1).
 */
public final class Payouts {
    private Payouts() {
    }

    /** One step for the whole party; a failure is logged and the payout goes on with the next step. */
    public static void step(String what, Runnable step) {
        try {
            step.run();
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Throwable t) {
            ArenasLdMod.LOGGER.error("[Arenas] {} failed; the run goes on without it", what, t);
        }
    }

    /** One player's share; a failure is logged with their name and the next player is paid. */
    public static void player(MinecraftServer server, String what, UUID uuid, Runnable share) {
        try {
            share.run();
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Throwable t) {
            failed(server, what, uuid, t);
        }
    }

    /** Logs a player's share that failed on the way: they may have got part of it. */
    public static void failed(MinecraftServer server, String what, UUID uuid, Throwable t) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        ArenasLdMod.LOGGER.error("[Arenas] {} for {} ({}) failed on the way; they may have got only part of it", what,
            player != null ? player.getGameProfile().getName() : "an offline player", uuid, t);
    }
}
