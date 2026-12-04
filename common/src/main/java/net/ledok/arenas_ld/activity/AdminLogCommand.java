package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.api.ArenasApi;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Predicate;

/**
 * {@code /arenasld activity log}: the newest lines of the persistent {@link AdminLog}, all of them,
 * one activity's, or those about blocks near the sender (rooms and spawners carry no activity id).
 */
public final class AdminLogCommand {
    private static final int DEFAULT_COUNT = 10;
    private static final int DEFAULT_RADIUS = 32;
    /** Changed values shown per line in a player's chat (hover the line for all); the console gets them all. */
    private static final int CHAT_CHANGES = 5;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS =
        (ctx, builder) -> SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private AdminLogCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("log")
            .executes(ctx -> show(ctx.getSource(), e -> true, DEFAULT_COUNT,
                Component.translatable("message.arenas_ld.admin_log.filter.all")))
            .then(Commands.literal("all")
                .then(Commands.argument("count", IntegerArgumentType.integer(1, AdminLog.MAX_SHOWN))
                    .executes(ctx -> show(ctx.getSource(), e -> true, IntegerArgumentType.getInteger(ctx, "count"),
                        Component.translatable("message.arenas_ld.admin_log.filter.all")))))
            .then(Commands.literal("near")
                .executes(ctx -> near(ctx.getSource(), DEFAULT_RADIUS))
                .then(Commands.argument("radius", IntegerArgumentType.integer(1, 512))
                    .executes(ctx -> near(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "radius")))))
            .then(Commands.argument("id", ResourceLocationArgument.id())
                .suggests(ACTIVITY_IDS)
                .executes(ctx -> activity(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"), DEFAULT_COUNT))
                .then(Commands.argument("count", IntegerArgumentType.integer(1, AdminLog.MAX_SHOWN))
                    .executes(ctx -> activity(ctx.getSource(), ResourceLocationArgument.getId(ctx, "id"),
                        IntegerArgumentType.getInteger(ctx, "count")))));
    }

    private static int activity(CommandSourceStack source, ResourceLocation id, int count) {
        String wanted = id.toString();
        return show(source, e -> wanted.equals(e.activity), count,
            Component.translatable("message.arenas_ld.admin_log.filter.activity", wanted));
    }

    private static int near(CommandSourceStack source, int radius) {
        BlockPos pos = BlockPos.containing(source.getPosition());
        return show(source, AdminLog.near(source.getLevel().dimension(), pos, radius), DEFAULT_COUNT,
            Component.translatable("message.arenas_ld.admin_log.filter.near", radius, pos.toShortString()));
    }

    private static int show(CommandSourceStack source, Predicate<AdminLog.Entry> filter, int count, Component what) {
        boolean chat = source.getEntity() instanceof ServerPlayer;
        // Read off the server thread; the answer comes a moment later.
        AdminLog.read(source.getServer(), filter, count, entries -> {
            if (entries.isEmpty()) {
                source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin_log.empty", what)
                    .withStyle(ChatFormatting.GRAY), false);
                return;
            }
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin_log.header", what, entries.size())
                .withStyle(ChatFormatting.GOLD), false);
            for (AdminLog.Entry entry : entries) {
                for (Component line : lines(entry, chat)) {
                    source.sendSuccess(() -> line, false);
                }
            }
        });
        return 1;
    }

    private static List<Component> lines(AdminLog.Entry entry, boolean chat) {
        MutableComponent head = Component.literal(TIME.format(Instant.ofEpochMilli(entry.time)) + " ")
            .withStyle(ChatFormatting.DARK_GRAY)
            .append(Component.literal(entry.actor == null ? "?" : entry.actor).withStyle(ChatFormatting.WHITE))
            .append(" ");
        if ("action".equals(entry.kind)) {
            Object[] args = new Object[1 + (entry.args == null ? 0 : entry.args.size())];
            args[0] = entry.activity == null ? "" : entry.activity;
            for (int i = 1; i < args.length; i++) {
                args[i] = entry.args.get(i - 1);
            }
            head.append(Component.translatable("message.arenas_ld.admin_log.action." + entry.key, args)
                .withStyle(ChatFormatting.YELLOW));
            return List.of(head);
        }
        head.append(Component.translatable(entry.removed ? "message.arenas_ld.admin_log.edited_removed"
            : "message.arenas_ld.admin_log.edited", target(entry)).withStyle(ChatFormatting.YELLOW));
        MutableComponent hover = Component.translatable("message.arenas_ld.admin_log.hover.where",
            entry.block == null ? "?" : entry.block, where(entry));
        if (entry.via != null && !entry.via.isEmpty()) {
            hover.append("\n").append(Component.translatable("message.arenas_ld.admin_log.hover.via",
                String.join(", ", entry.via)));
        }
        List<AdminLog.Change> changes = entry.changes == null ? List.of() : entry.changes;
        int shown = chat ? Math.min(changes.size(), CHAT_CHANGES) : changes.size();
        for (AdminLog.Change change : changes) {
            hover.append("\n").append(change(change));
        }
        head.withStyle(Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover)));
        List<Component> lines = new java.util.ArrayList<>();
        lines.add(head);
        for (int i = 0; i < shown; i++) {
            lines.add(Component.literal("  ").append(change(changes.get(i))).withStyle(ChatFormatting.GRAY));
        }
        int more = changes.size() - shown + entry.more;
        if (more > 0) {
            lines.add(Component.translatable("message.arenas_ld.admin_log.more_changes", more)
                .withStyle(ChatFormatting.DARK_GRAY));
        }
        return lines;
    }

    private static Component change(AdminLog.Change change) {
        Component old = change.old() == null ? Component.translatable("message.arenas_ld.admin_log.none")
            : Component.literal(change.old());
        Component now = change.now() == null ? Component.translatable("message.arenas_ld.admin_log.gone")
            : Component.literal(change.now());
        return Component.translatable("message.arenas_ld.admin_log.change", change.path(), old, now);
    }

    private static String target(AdminLog.Entry entry) {
        if (entry.activity != null) {
            return entry.activity;
        }
        String block = entry.block == null ? "?" : entry.block;
        int colon = block.indexOf(':');
        return (colon >= 0 ? block.substring(colon + 1) : block) + " " + where(entry);
    }

    private static String where(AdminLog.Entry entry) {
        if (entry.pos == null || entry.pos.length != 3) {
            return "-";
        }
        return entry.pos[0] + ", " + entry.pos[1] + ", " + entry.pos[2] + " (" + entry.dim + ")";
    }
}
