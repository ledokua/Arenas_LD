package net.ledok.arenas_ld.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Audit L17: writes one player's file now ({@code PlayerList.save}, protected), so the loot a run just put in a
 * winner's inventory is saved together with the run's end (see {@link net.ledok.arenas_ld.util.RunSaveCadence}).
 */
@Mixin(PlayerList.class)
public interface PlayerListSaveInvoker {
    @Invoker("save")
    void arenasLd$savePlayer(ServerPlayer player);
}
