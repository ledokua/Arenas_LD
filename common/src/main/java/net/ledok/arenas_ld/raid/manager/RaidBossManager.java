package net.ledok.arenas_ld.raid.manager;

import net.ledok.arenas_ld.dungeon.run.PlayerReturnPoint;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.ledok.arenas_ld.util.RunIndex;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import net.ledok.arenas_ld.platform.ArenasEvents;

public class RaidBossManager {

    /**
     * Raid disconnects and reconnects. The run is found through {@link RunIndex} (4.47.0); it used to be
     * a weak set of spawner blocks, registered when a battle started and on the raid's next tick, so
     * after a restart, or with the spawner's chunk unloaded, a raid player was briefly "in no raid":
     * killable, unscaled, and not sent back in on reconnect.
     */
    public void initialize() {
        ArenasEvents.PLAYER_DISCONNECT.add((player, server) -> {
            RunIndex.RaidRef raid = RunIndex.raid(server, player.getUUID(), false);
            if (raid != null) {
                RaidRunLifecycle.handlePlayerDisconnect(raid.runLevel(), raid.controller(), raid.run(), player);
            }
        });

        // Deferred to the next tick — server.execute runs inline on the server thread, which
        // would teleport from inside the JOIN event (mid placeNewPlayer) and desync the client.
        ArenasEvents.PLAYER_JOIN.add((joining, server) -> {
            UUID uuid = joining.getUUID();
            net.ledok.arenas_ld.util.ServerTaskScheduler.nextTick(s -> {
                ServerPlayer player = s.getPlayerList().getPlayer(uuid);
                if (player == null) {
                    return;
                }
                // Participants who already left are included, so the lifecycle can send them home.
                RunIndex.RaidRef raid = RunIndex.raid(s, uuid, true);
                if (raid != null) {
                    RaidRunLifecycle.handlePlayerReconnect(raid.runLevel(), raid.controller(), raid.run(), player);
                    return;
                }
                handlePostBattleReconnect(player);
            });
        });
    }

    /**
     * Ejects a player who was removed from a raid (forfeited past grace, or offline when the run
     * ended) on their next login, using the persisted {@link PendingRestoreStore}.
     */
    public void handlePostBattleReconnect(ServerPlayer player) {
        if (player == null) {
            return;
        }
        PlayerReturnPoint rp = PendingRestoreStore.get(player.server).take(player.getUUID());
        if (rp == null) {
            return;
        }
        // A pending restore from any run (the store is shared, so the line is mode-neutral): sent home with every effect wiped.
        net.ledok.arenas_ld.util.ReturnPoints.apply(player.server, player, rp);
        player.sendSystemMessage(Component.translatable("message.arenas_ld.sent_home_while_away")
            .withStyle(ChatFormatting.YELLOW));
    }
}
