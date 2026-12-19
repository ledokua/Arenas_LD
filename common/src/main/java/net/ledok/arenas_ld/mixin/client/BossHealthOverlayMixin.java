package net.ledok.arenas_ld.mixin.client;

import net.ledok.arenas_ld.client.hud.RunTimerHud;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides vanilla boss bars while the Arenas run HUD shows its own boss HP row. Bosses that carry their own
 * {@code ServerBossEvent} (wither, dragon, modded bosses) would otherwise stack their bar on top of the run timer's HP
 * row. Outside a run, vanilla bars render exactly as normal.
 * <p>
 * 4.61.0 (audit M13): before, every bar was hidden for the whole run, so arena bosses (the HUD has no HP row there)
 * showed no HP at all and the party's "Downed:" bar never rendered. Now bars are hidden only while the HUD has a boss
 * row; otherwise they render, moved down under the run HUD so the two do not overlap.
 */
@Mixin(BossHealthOverlay.class)
public class BossHealthOverlayMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void arenas_ld$hideDuringRun(GuiGraphics guiGraphics, CallbackInfo ci) {
        if (RunTimerHud.showsBossHp()) {
            ci.cancel();
        }
    }

    /**
     * 4.61.0 (audit M13): the first bar's y (vanilla 12) moves under the run HUD while it is on screen. Cosmetic, so
     * not required: if another mod rewrote the method, bars just overlap the HUD.
     */
    @ModifyConstant(method = "render", constant = @Constant(intValue = 12), require = 0)
    private int arenas_ld$belowRunHud(int y) {
        return RunTimerHud.isActive() ? y + RunTimerHud.bottom() : y;
    }
}
