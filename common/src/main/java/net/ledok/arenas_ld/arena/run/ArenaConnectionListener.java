package net.ledok.arenas_ld.arena.run;

import net.ledok.arenas_ld.util.RunIndex;
import net.ledok.arenas_ld.util.ServerTaskScheduler;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import net.ledok.arenas_ld.platform.ArenasEvents;

/**
 * Routes player logout/login events into the arena run lifecycle, which owns the disconnect
 * grace, downed handling, and return-point restore logic. Mirrors
 * {@link net.ledok.arenas_ld.dungeon.run.DungeonConnectionListener}; the run is found through
 * {@link RunIndex}, as for arena deaths.
 */
public final class ArenaConnectionListener {
    private ArenaConnectionListener() {
    }

    public static void register() {
        ArenasEvents.PLAYER_DISCONNECT.add((disconnecting, server) -> {
            RunIndex.ArenaRef ref = RunIndex.arena(server, disconnecting.getUUID(), false);
            if (ref != null) {
                ArenaRunLifecycle.handlePlayerDisconnect(ref.runLevel(), ref.controller(), ref.run(), disconnecting);
            }
        });

        // REMOVED participants are included on join so the lifecycle can eject them to their
        // return point (grace expired while they were offline, but the run is still going).
        // Deferred to the next tick: reconnect handling may teleport, which must not happen
        // from inside the JOIN event (mid placeNewPlayer).
        ArenasEvents.PLAYER_JOIN.add((joining, server) -> {
            UUID uuid = joining.getUUID();
            ServerTaskScheduler.nextTick(s -> {
                ServerPlayer player = s.getPlayerList().getPlayer(uuid);
                if (player == null) return;
                RunIndex.ArenaRef ref = RunIndex.arena(s, uuid, true);
                if (ref != null) {
                    ArenaRunLifecycle.handlePlayerReconnect(ref.runLevel(), ref.controller(), ref.run(), player);
                }
            });
        });
    }
}
