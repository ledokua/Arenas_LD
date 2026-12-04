package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.stats.RunEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * The chat line a player gets on going down in a run (4.47.0): what took them down, what it cost the run's timer and
 * when they are back, with a link to the run details (whose Timeline tab shows the hit). The cause comes from the run
 * event log ({@link RunEvents#currentCause}), so without run stats there is none and the old plain line is sent; a cause with nothing worth naming gets the
 * recap without "by X".
 */
public final class DownedRecap {
    /** The few damage types with no attacker worth naming; any other one leaves the "by X" part out. */
    private static final Map<String, String> CAUSES = Map.of(
        "minecraft:fall", "fall",
        "minecraft:lava", "lava",
        "minecraft:in_fire", "fire",
        "minecraft:on_fire", "fire",
        "minecraft:drown", "drown",
        "minecraft:out_of_world", "void");

    private DownedRecap() {
    }

    /**
     * @param fallback     the old "you're downed" line, sent when the run keeps no event log (no stats)
     * @param penaltyTicks what the run timer lost to this down (0 or less: nothing)
     * @param backInTicks  ticks until the player is back; -1 when they come back with the next wave
     * @param detailsLink  whether {@code /arenasld run details} works for this run (dungeons and raids)
     */
    public static Component line(ServerPlayer player, Component fallback, int penaltyTicks, long backInTicks,
                                 boolean detailsLink) {
        RunEvents.Cause cause = RunEvents.currentCause(player);
        if (cause == null) {
            return fallback;
        }
        // An unclear cause (poison, wither, a cactus, generic damage) still costs time and has a back-in time worth
        // telling, so only the "by X" part is left out.
        Component name = causeName(cause);
        MutableComponent line = (name == null
            ? Component.translatable("message.arenas_ld.run.downed")
            : Component.translatable("message.arenas_ld.run.downed_by", name))
            .withStyle(ChatFormatting.RED);
        if (penaltyTicks > 0) {
            line.append(" ").append(Component.translatable("message.arenas_ld.run.downed_penalty",
                seconds(penaltyTicks)).withStyle(ChatFormatting.GOLD));
        }
        line.append(" ").append((backInTicks >= 0
            ? Component.translatable("message.arenas_ld.run.downed_back_in", seconds(backInTicks))
            : Component.translatable("message.arenas_ld.run.downed_next_wave")).withStyle(ChatFormatting.GRAY));
        if (detailsLink) {
            line.append(" ").append(Component.translatable("message.arenas_ld.run.downed_timeline").withStyle(style -> style
                .withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/arenasld run details"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    Component.translatable("message.arenas_ld.run.downed_timeline.hover")))));
        }
        return line;
    }

    /** The attacker's name (a player's name, a mob's type name), or a named damage type; null when neither. */
    static @Nullable Component causeName(RunEvents.Cause cause) {
        String attacker = cause.attacker();
        if (attacker.startsWith("player:")) {
            return Component.literal(attacker.substring("player:".length()));
        }
        if (attacker.startsWith("boss:")) {
            attacker = attacker.substring("boss:".length());
        }
        if (!attacker.isEmpty()) {
            String id = attacker;
            return EntityType.byString(id).<Component>map(EntityType::getDescription)
                .orElseGet(() -> Component.literal(id));
        }
        String key = CAUSES.get(cause.damageType());
        return key == null ? null : Component.translatable("message.arenas_ld.run.cause." + key);
    }

    /** Whole seconds, rounded up (a 0.5 s wait still reads "1 s"). */
    private static long seconds(long ticks) {
        return (ticks + 19) / 20;
    }
}
