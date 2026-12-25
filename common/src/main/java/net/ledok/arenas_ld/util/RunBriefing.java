package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.config.ArenasLdConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

/**
 * The gray "how this run works" line a player gets at the start of their first few runs of each type (4.47.0):
 * the run details key, that /exit forfeits, what a death costs the timer and what hardcore means. New players used
 * /exit to skip a run and never found the Timeline. Server only: the key is a {@link Component#keybind} the client
 * fills with its own binding, so no client update is needed.
 *
 * <p>Every number comes from the run itself, so the line is never wrong: no penalty part when the controller's death
 * penalty is 0 (or the run has no timer), no hardcore part when hardcore is off. Only the first
 * {@code run_briefing_runs} runs of a type get it, counted by {@link PlayerStatsStore} (which already counts runs at
 * start), instead of a per-session flag that would repeat it after every relog.
 */
public final class RunBriefing {
    private RunBriefing() {
    }

    /**
     * Sends the line when this is one of the player's first runs of {@code mode}. Call it after
     * {@link PlayerStatsStore#recordRunStart}, so the run being started is already counted.
     *
     * @param penaltyTicks what a death takes off the run's timer; 0 or less (or a run with no timer): left out
     * @param detailsKey   whether the run details screen works for this run (dungeons and raids with run stats)
     */
    public static void maybeSend(ServerPlayer player, PlayerStatsStore.Mode mode, int penaltyTicks, boolean hardcore,
                                 boolean detailsKey) {
        int limit = ArenasLdConfig.getInstance().run_briefing_runs;
        if (limit <= 0) {
            return;
        }
        int runs = PlayerStatsStore.get(player.getServer()).stats(player.getUUID()).runs(mode);
        if (runs <= 0 || runs > limit) {
            return; // 0: the run was not counted (a practice run), so it is no "first run" either
        }
        player.sendSystemMessage(line(mode, penaltyTicks, hardcore, detailsKey));
    }

    /** The line itself, parts joined by spaces. */
    public static Component line(PlayerStatsStore.Mode mode, int penaltyTicks, boolean hardcore, boolean detailsKey) {
        String type = mode.name().toLowerCase(java.util.Locale.ROOT);
        MutableComponent line = Component.translatable("message.arenas_ld.briefing.title");
        if (detailsKey) {
            line.append(" ").append(Component.translatable("message.arenas_ld.briefing.details",
                Component.keybind("key.arenas_ld.run_details").withStyle(ChatFormatting.YELLOW)));
        }
        line.append(" ").append(Component.translatable("message.arenas_ld.briefing.exit"));
        // With Prisms_LD's rescue a death in a dungeon or raid costs no time, it puts the player out.
        boolean rescue = mode != PlayerStatsStore.Mode.ARENA && RescueCompat.available();
        if (penaltyTicks >= 20 && !rescue) {
            line.append(" ").append(Component.translatable("message.arenas_ld.briefing.penalty." + type,
                penaltyTicks / 20));
        }
        if (hardcore) {
            line.append(" ").append(Component.translatable("message.arenas_ld.briefing.hardcore")
                .withStyle(ChatFormatting.RED));
        } else if (rescue) {
            line.append(" ").append(ServerTexts.withFallbacks(Component.translatable("message.arenas_ld.briefing.rescue")));
        }
        return line.withStyle(ChatFormatting.GRAY);
    }
}
