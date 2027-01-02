package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * Player handling shared by the dungeon, raid and arena lifecycles. These used to be four copies
 * (one per lifecycle, plus the raid's post-battle reconnect) that drifted apart — in the order of
 * teleport and game mode, in effect clearing, in whether an offline player's eject was persisted.
 */
public final class ReturnPoints {
    private ReturnPoints() {
    }

    /**
     * Puts an online player back where they entered the run: out of the downed camera, teleported
     * to the spot, in their old game mode, at full health, with every status effect gone (buffs and
     * debuffs alike, in every mode), so nothing from the run follows them home.
     */
    private static void move(MinecraftServer server, ServerPlayer player, PlayerReturnPoint rp) {
        RunPlayerSafety.secure(player); // screens closed, held items back in the inventory (4.36.1)
        // Off the ground first (Prisms_LD): at home nobody may be able to help, and they would die there for real.
        RescueCompat.standUp(player);
        DownedSpectators.release(player);
        // Game mode first: a downed spectator crosses dimensions as a normal player, so the destination's chunk
        // map registers them as one from the start (no spectator-to-player switch there afterwards).
        player.setGameMode(rp.previousGameMode());
        ServerLevel target = server.getLevel(rp.dimension());
        DebugLog.log("teleport to return point {} in {}: {}", rp.pos(), rp.dimension().location(), DebugLog.describe(player));
        if (target == null) {
            // The dimension is gone (a removed mod): the world spawn instead of staying behind in the instance.
            net.ledok.arenas_ld.ArenasLdMod.LOGGER.warn("[Arenas] {}'s way home is in {}, which is gone; sent to the world spawn",
                player.getScoreboardName(), rp.dimension().location());
            ServerLevel overworld = server.overworld();
            net.minecraft.world.phys.Vec3 spawn = overworld.getSharedSpawnPos().getBottomCenter();
            player.teleportTo(overworld, spawn.x(), spawn.y(), spawn.z(), java.util.Set.of(), overworld.getSharedSpawnAngle(), 0.0F);
        } else {
            // The 8-argument teleport also holds the destination chunk loaded for the arrival (POST_TELEPORT ticket).
            player.teleportTo(target, rp.pos().x(), rp.pos().y(), rp.pos().z(), java.util.Set.of(), rp.yaw(), rp.pitch());
        }
        RescueCompat.runOver(player); // Prisms_LD's own effects; before the healing, one may lower the max health
        player.setHealth(player.getMaxHealth());
        player.removeAllEffects();
        RescueCompat.refillRelics(player); // relic charges too (LeDok 2026-12-24: at the start, the boss fight and the end)
    }

    /**
     * Sends the player home ({@link #move}) and writes their file, so a crash before the next world save doesn't put
     * them back into the instance with no run. Never throws (audit 2027-01-02, M5): a failure used to stop the end of the
     * run for everyone after them. The way home is then kept and used at their next login.
     *
     * @return whether they are home
     */
    public static boolean apply(MinecraftServer server, ServerPlayer player, PlayerReturnPoint rp) {
        try {
            java.util.function.Predicate<ServerPlayer> fail = failForTest;
            if (fail != null && fail.test(player)) {
                throw new IllegalStateException("game test: a way home that fails");
            }
            move(server, player, rp);
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (Throwable t) {
            net.ledok.arenas_ld.ArenasLdMod.LOGGER.error("[Arenas] Sending {} home to {} in {} failed; kept for their next login",
                player.getScoreboardName(), rp.pos(), rp.dimension().location(), t);
            PendingRestoreStore.keep(server, player.getUUID(), rp);
            player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.run.home_failed",
                "You couldn't be sent home. Log out and back in to get there.").withStyle(net.minecraft.ChatFormatting.RED));
            return false;
        }
        if (!player.serverLevel().noSave() && !player.hasDisconnected()) {
            ((net.ledok.arenas_ld.mixin.PlayerListSaveInvoker) server.getPlayerList()).arenasLd$savePlayer(player);
        }
        return true;
    }

    /** Game tests only: the players whose way home fails. */
    public static volatile java.util.function.@Nullable Predicate<ServerPlayer> failForTest;

    /**
     * At login: uses the way home kept for the player, if there is one (from any kind of run; the store is shared).
     *
     * @return whether there was one
     */
    public static boolean applyPending(MinecraftServer server, ServerPlayer player) {
        PlayerReturnPoint rp = PendingRestoreStore.get(server).take(player.getUUID());
        if (rp == null) {
            return false;
        }
        DebugLog.log("reconnect: pending restore -> {} in {}", rp.pos(), rp.dimension().location());
        if (apply(server, player, rp)) {
            PendingRestoreStore.get(server).saveNow(server); // used: a crash must not send them home a second time
            player.sendSystemMessage(Component.translatable("message.arenas_ld.sent_home_while_away")
                .withStyle(net.minecraft.ChatFormatting.YELLOW));
        }
        return true;
    }

    /**
     * {@link #apply} if the player is online; otherwise the eject is persisted
     * ({@link PendingRestoreStore}) and carried out when they next log in.
     */
    public static void sendHome(MinecraftServer server, UUID uuid, PlayerReturnPoint rp) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player == null) {
            PendingRestoreStore.keep(server, uuid, rp);
            return;
        }
        apply(server, player, rp);
    }

    /** Sends a message to every online participant still in the run, except {@code except} (nullable). */
    public static void broadcast(MinecraftServer server, Map<UUID, RunParticipant> participants, Component message,
                                 @Nullable UUID except) {
        for (Map.Entry<UUID, RunParticipant> entry : participants.entrySet()) {
            if (entry.getValue().status() == RunParticipant.ParticipantStatus.REMOVED || entry.getKey().equals(except)) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null) {
                player.sendSystemMessage(message);
            }
        }
    }
}
