package net.ledok.arenas_ld.mixin.client;

import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.networking.ModPackets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.ledok.arenas_ld.platform.ArenasNetwork;

@Mixin(MouseHandler.class)
public class MouseHandlerMixin {

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void onScroll(long window, double horizontal, double vertical, CallbackInfo ci) {
        Player player = Minecraft.getInstance().player;
        // Alt+scroll (4.48.0): the selected room's next/previous spawner becomes the tool's acting spawner.
        if (player != null && Minecraft.getInstance().screen == null && net.minecraft.client.gui.screens.Screen.hasAltDown()
                && vertical != 0 && player.getMainHandItem().getItem() instanceof DungeonToolItem) {
            ArenasNetwork.sendToServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(vertical > 0, true));
            ci.cancel();
            return;
        }
        // Audit L21: not with a screen open (scrolling a list with Shift held changed the tool's mode).
        if (player != null && Minecraft.getInstance().screen == null && vertical != 0 && player.isShiftKeyDown()
                && player.getMainHandItem().getItem() instanceof DungeonToolItem) {
            ArenasNetwork.sendToServer(new ModPackets.CycleDungeonToolModePayload(vertical > 0));
            ci.cancel();
        }
    }
}
