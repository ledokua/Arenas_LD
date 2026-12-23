package net.ledok.arenas_ld.mixin;

import net.ledok.arenas_ld.platform.ArenasEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric-only driver for {@link ArenasEvents#PLAYER_DISCONNECT} (4.62.2), at the spot where NeoForge fires its logout
 * event: on the server thread, the player still in the list and not saved yet.
 *
 * <p>Fabric API's own {@code ServerPlayConnectionEvents.DISCONNECT} fires from netty's {@code channelInactive} when a
 * connection drops. {@code Level.getBlockEntity} answers null on that thread, so no run's controller was found: raids
 * and arenas skipped their disconnect handling, dungeons announced "0s to rejoin", and run state changed next to the tick.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListDisconnectMixin {
    @Inject(method = "remove", at = @At("HEAD"))
    private void arenasLd$playerDisconnect(ServerPlayer player, CallbackInfo ci) {
        ArenasEvents.firePlayer(ArenasEvents.PLAYER_DISCONNECT, player, ((PlayerList) (Object) this).getServer());
    }
}
