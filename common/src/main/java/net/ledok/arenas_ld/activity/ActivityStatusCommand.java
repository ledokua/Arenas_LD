package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.api.ArenasApi;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * {@code /arenasld activity status <id>}: {@link ActivityAdmin#status} as chat lines (instances, runs,
 * lobbies, warnings), plus why the queue waits and the last refused start from
 * {@link StartDiagnostics}. Reads only memory and never loads a chunk, so the console (MCP eden)
 * can poll it on the live server.
 */
public final class ActivityStatusCommand {
    private static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS =
        (ctx, builder) -> SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private ActivityStatusCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("status")
            .then(Commands.argument("id", ResourceLocationArgument.id())
                .suggests(ACTIVITY_IDS)
                .executes(ctx -> show(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"))));
    }

    private static int show(CommandSourceStack source, ResourceLocation id) {
        MinecraftServer server = source.getServer();
        ArenasApi.Activity activity = ArenasApi.activity(server, id).orElse(null);
        ArenasApi.ActivityStatus status = ActivityAdmin.status(server, id).orElse(null);
        if (activity == null || status == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        long now = server.overworld() == null ? 0L : server.overworld().getGameTime();
        List<Component> lines = new java.util.ArrayList<>();
        lines.add(Component.translatable("message.arenas_ld.activity.status.header", id.toString(),
            activity.type().name().toLowerCase(Locale.ROOT), activity.name()).withStyle(ChatFormatting.GOLD));

        if (!status.warnings().isEmpty()) {
            MutableComponent warnings = Component.empty();
            boolean first = true;
            for (ArenasApi.Warning warning : status.warnings()) {
                if (!first) warnings.append(", ");
                first = false;
                warnings.append(Component.translatable("message.arenas_ld.activity.status.warning."
                    + warning.name().toLowerCase(Locale.ROOT)));
            }
            lines.add(Component.translatable("message.arenas_ld.activity.status.warnings", warnings)
                .withStyle(ChatFormatting.YELLOW));
        }

        lines.add(Component.translatable("message.arenas_ld.activity.status.instances", status.instances().size()));
        for (ArenasApi.InstanceStatus instance : status.instances()) {
            MutableComponent state = switch (instance.state()) {
                case FREE -> Component.translatable("message.arenas_ld.activity.status.free").withStyle(ChatFormatting.GREEN);
                case RUNNING -> Component.translatable("message.arenas_ld.activity.status.running").withStyle(ChatFormatting.AQUA);
                case COOLDOWN -> Component.translatable("message.arenas_ld.activity.status.cooldown",
                    duration(instance.cooldownTicksLeft())).withStyle(ChatFormatting.GRAY);
            };
            MutableComponent line = Component.literal("  " + where(instance.instance()) + " ").append(state);
            if (instance.pendingRemoval()) {
                line.append(" ").append(Component.translatable("message.arenas_ld.activity.status.pending_removal")
                    .withStyle(ChatFormatting.YELLOW));
            }
            lines.add(line);
        }

        if (status.runs().isEmpty()) {
            lines.add(Component.translatable("message.arenas_ld.activity.status.no_runs"));
        } else {
            lines.add(Component.translatable("message.arenas_ld.activity.status.runs", status.runs().size()));
            for (ArenasApi.RunStatus run : status.runs()) {
                MutableComponent line = Component.literal("  " + where(run.instance()) + " ")
                    .append(Component.translatable("message.arenas_ld.activity.status.run",
                        run.difficulty() == null ? "-" : run.difficulty(), run.phase(), duration(run.ticksElapsed()),
                        run.ticksLeft() < 0 ? "-" : duration(run.ticksLeft()), names(server, run.players())));
                if (run.closing()) {
                    line.append(" ").append(Component.translatable("message.arenas_ld.activity.status.closing")
                        .withStyle(ChatFormatting.GRAY));
                }
                lines.add(line);
            }
        }

        lines.add(Component.translatable("message.arenas_ld.activity.status.lobbies",
            status.openLobbies(), status.queuedLobbies(), status.waitingPlayers()));

        StartDiagnostics.Snapshot diagnostics = StartDiagnostics.snapshot(server, id);
        // A wait remembered from a queue that has since emptied isn't shown (the controller may be unloaded).
        if (diagnostics.queueWait() != null && status.queuedLobbies() > 0) {
            lines.add(Component.translatable("message.arenas_ld.activity.status.queue_wait", diagnostics.queueWait().message(),
                duration(now - diagnostics.waitSinceTick())).withStyle(ChatFormatting.YELLOW));
        }
        if (diagnostics.lastRefusal() != null) {
            lines.add(Component.translatable("message.arenas_ld.activity.status.last_refusal",
                diagnostics.lastRefusal().copy().withStyle(ChatFormatting.RED), duration(now - diagnostics.refusalTick())));
        }
        for (Component line : lines) {
            source.sendSuccess(() -> line, false);
        }
        return 1;
    }

    private static String where(ArenasApi.InstanceRef instance) {
        return instance.pos().toShortString() + " (" + instance.dimension().location() + ")";
    }

    /** m:ss, or h:mm:ss for long runs. */
    private static String duration(long ticks) {
        long seconds = Math.max(0L, ticks) / 20L;
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long rest = seconds % 60L;
        return hours > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, rest)
            : String.format(Locale.ROOT, "%d:%02d", minutes, rest);
    }

    /** Online names first-hand, else the profile cache (no lookup over the network), else a short id. */
    private static String names(MinecraftServer server, List<UUID> players) {
        if (players.isEmpty()) {
            return "-";
        }
        return players.stream().map(uuid -> {
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) return online.getGameProfile().getName();
            var cache = server.getProfileCache();
            return cache == null ? uuid.toString().substring(0, 8)
                : cache.get(uuid).map(com.mojang.authlib.GameProfile::getName).orElse(uuid.toString().substring(0, 8));
        }).collect(Collectors.joining(", "));
    }
}
