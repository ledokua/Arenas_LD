package net.ledok.arenas_ld.client.hud;

import net.ledok.arenas_ld.client.ArenasClientConfig;
import net.ledok.arenas_ld.packet.LobbyBadgePayload;
import net.ledok.arenas_ld.screen.ArenasParchment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.effect.MobEffectInstance;

/**
 * The "you're in a lobby" badge: "Lobby: Forgotten Caves (2/4, 1 ready)", top-left (or top-right under the
 * effect icons, or hidden: {@code lobby_badge} in the client config). Clicking it with the chat open opens the
 * lobby's screen ({@code /arenasld lobby open}). While the lobby waits in the instance queue a second line shows its
 * place, and on its turn an accent "Your turn: Start (0:17)" counting down to when priority passes on (with one
 * ping when the turn comes), so a party with the screen closed doesn't lose its turn.
 */
public final class LobbyBadgeHud {
    private static final int PAD = 3;
    private static LobbyBadgePayload badge = LobbyBadgePayload.NONE;
    /** Where it was drawn last frame (GUI pixels), for the chat click; width 0 when not drawn. */
    private static int x, y, w, h;

    private LobbyBadgeHud() {
    }

    public static void onPayload(LobbyBadgePayload payload) {
        boolean turnStarted = payload.inLobby() && payload.isTurn() && !(badge.inLobby() && badge.isTurn());
        badge = payload;
        if (turnStarted && !"hidden".equals(ArenasClientConfig.get().lobby_badge)) {
            Minecraft.getInstance().getSoundManager()
                .play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING.value(), 1.4f, 0.6f));
        }
    }

    public static void clear() {
        badge = LobbyBadgePayload.NONE;
        w = 0;
    }

    public static void render(GuiGraphics graphics, int screenWidth) {
        Minecraft mc = Minecraft.getInstance();
        String mode = ArenasClientConfig.get().lobby_badge;
        if (!badge.inLobby() || "hidden".equals(mode) || mc.options.hideGui || mc.player == null) {
            w = 0;
            return;
        }
        Font font = mc.font;
        int available = Math.max(1, screenWidth - PAD * 2 - 4);
        Component text = fit(font, Component.translatable("hud.arenas_ld.lobby_badge", badge.activity(),
            badge.members(), badge.maxMembers(), badge.ready()), available);
        Component queue = queueLine(mc);
        if (queue != null) {
            queue = fit(font, queue, available);
        }
        w = Math.max(font.width(text), queue == null ? 0 : font.width(queue)) + PAD * 2;
        h = font.lineHeight * (queue == null ? 1 : 2) + PAD * 2 - 1;
        if ("top_right".equals(mode)) {
            x = screenWidth - w - 2;
            y = 2 + effectRows(mc) * 26;
        } else {
            x = 2;
            y = 2;
        }
        graphics.fill(x, y, x + w, y + h, 0xE6D8C69E);
        graphics.renderOutline(x, y, w, h, ArenasParchment.ACCENT);
        graphics.drawString(font, text, x + PAD, y + PAD, ArenasParchment.INK, false);
        if (queue != null) {
            int color = badge.isTurn() ? ArenasParchment.GOOD : ArenasParchment.INK_MID;
            graphics.drawString(font, queue, x + PAD, y + PAD + font.lineHeight, color, false);
        }
    }

    /** "Your turn: Start (0:17)" on the lobby's turn, "#2 in queue" while it waits, else null (no second line). */
    private static Component queueLine(Minecraft mc) {
        if (badge.isTurn()) {
            if (badge.turnDeadlineTick() == 0 || mc.level == null) {
                return Component.translatable("hud.arenas_ld.lobby_badge.turn");
            }
            // Counted on the client against its own game time: the server sends the deadline once, not each second.
            long ticksLeft = Math.max(0L, badge.turnDeadlineTick() - mc.level.getGameTime());
            long seconds = (ticksLeft + 19) / 20;
            return Component.translatable("hud.arenas_ld.lobby_badge.turn_timed",
                String.format("%d:%02d", seconds / 60, seconds % 60));
        }
        if (badge.queuePlace() > 0) {
            return Component.translatable("hud.arenas_ld.lobby_badge.queue", badge.queuePlace());
        }
        return null;
    }

    private static Component fit(Font font, Component text, int available) {
        if (font.width(text) <= available) {
            return text;
        }
        int shortened = available - font.width("…");
        return Component.literal(font.plainSubstrByWidth(text.getString(), Math.max(0, shortened)) + "…");
    }

    /** Whether the GUI point is on the badge (it was drawn last frame). */
    public static boolean contains(double mouseX, double mouseY) {
        return w > 0 && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    /** The rows of effect icons vanilla draws top-right (beneficial, then harmful). */
    private static int effectRows(Minecraft mc) {
        boolean good = false, bad = false;
        for (MobEffectInstance effect : mc.player.getActiveEffects()) {
            if (!effect.showIcon()) {
                continue;
            }
            if (effect.getEffect().value().isBeneficial()) {
                good = true;
            } else {
                bad = true;
            }
        }
        return (good ? 1 : 0) + (bad ? 1 : 0);
    }
}
