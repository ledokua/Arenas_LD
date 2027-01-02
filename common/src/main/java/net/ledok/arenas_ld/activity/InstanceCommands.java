package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.BrokenSave;
import net.ledok.arenas_ld.util.InstanceStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld instance add|check|list|remove|keep|diff|sync|rooms} (op level 2). Instances are copied with WorldEdit or Axiom;
 * {@code add} links a pasted copy to its activity's controller from anywhere (what the Dungeon Tool
 * does by clicking both blocks), and {@code check} verifies an instance's links (see
 * {@link InstanceCheck}). {@code list} shows an activity's instances with their state, and
 * {@code remove} unlinks one through the controller's pending-removal path, so an instance with a
 * run going on is only marked and leaves once that run ends ({@code keep} takes the mark back).
 * {@code diff} and {@code sync} compare an instance's copies with it and write its setup into them (see
 * {@link InstanceSync}). {@code rooms} opens the Instance Overview screen (see {@link InstanceOverview}).
 */
public final class InstanceCommands {
    /** Lines of problems shown per instance before the rest is summed up. */
    private static final int MAX_PROBLEM_LINES = 15;

    static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private InstanceCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return literal("instance")
            .requires(source -> source.hasPermission(2))
            .then(literal("add")
                .then(argument("activity", ResourceLocationArgument.id())
                    .suggests(ACTIVITY_IDS)
                    .then(argument("pos", BlockPosArgument.blockPos())
                        .executes(ctx -> add(ctx, ctx.getSource().getLevel()))
                        .then(argument("dimension", DimensionArgument.dimension())
                            .executes(ctx -> add(ctx, DimensionArgument.getDimension(ctx, "dimension")))))))
            .then(literal("test").then(testNode("room")).then(testNode("wave")))
            .then(literal("list")
                .then(argument("activity", ResourceLocationArgument.id())
                    .suggests(ACTIVITY_IDS)
                    .executes(InstanceCommands::list)))
            .then(removeNode("remove", false))
            .then(removeNode("keep", true))
            .then(literal("accept_loaded")
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> acceptLoaded(ctx, ctx.getSource().getLevel()))
                    .then(argument("dimension", DimensionArgument.dimension())
                        .executes(ctx -> acceptLoaded(ctx, DimensionArgument.getDimension(ctx, "dimension"))))))
            .then(InstanceOverview.roomsNode())
            .then(InstanceSync.diffNode())
            .then(InstanceSync.syncNode())
            .then(literal("check")
                .then(literal("at")
                    .then(argument("pos", BlockPosArgument.blockPos())
                        .executes(ctx -> checkAt(ctx, ctx.getSource().getLevel()))
                        .then(argument("dimension", DimensionArgument.dimension())
                            .executes(ctx -> checkAt(ctx, DimensionArgument.getDimension(ctx, "dimension"))))))
                .then(argument("activity", ResourceLocationArgument.id())
                    .suggests(ACTIVITY_IDS)
                    .executes(InstanceCommands::checkActivity)));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> removeNode(String name, boolean keep) {
        return literal(name)
            .then(argument("activity", ResourceLocationArgument.id())
                .suggests(ACTIVITY_IDS)
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> remove(ctx, ctx.getSource().getLevel().dimension(), keep))
                    .then(argument("dimension", DimensionArgument.dimension())
                        .executes(ctx -> remove(ctx, DimensionArgument.getDimension(ctx, "dimension").dimension(), keep)))));
    }

    /** {@code instance list <activity>}: every instance in pool order with its state. Reads the controller only. */
    private static int list(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        List<Instance> instances = instancesOf(host);
        if (instances.isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.none", id.toString()));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.list_header", id.toString(),
            instances.size()).withStyle(ChatFormatting.GOLD), false);
        for (int i = 0; i < instances.size(); i++) {
            Instance instance = instances.get(i);
            String where = instance.pos().toShortString() + " (" + instance.dimension().location() + ")";
            MutableComponent state = switch (instance.state()) {
                case FREE -> Component.translatable("message.arenas_ld.instance.state_free").withStyle(ChatFormatting.GREEN);
                case RUNNING -> Component.translatable("message.arenas_ld.instance.state_running").withStyle(ChatFormatting.AQUA);
                case COOLDOWN -> Component.translatable("message.arenas_ld.instance.state_cooldown",
                    (instance.cooldownTicks() + 19) / 20).withStyle(ChatFormatting.YELLOW);
            };
            if (instance.pendingRemoval()) {
                state.append(Component.literal(" ")).append(Component.translatable("message.arenas_ld.instance.state_pending")
                    .withStyle(ChatFormatting.RED));
            }
            int number = i + 1;
            source.sendSuccess(() -> Component.literal(" " + number + ". " + where + " ").withStyle(ChatFormatting.GRAY)
                .append(state), false);
        }
        return instances.size();
    }

    /**
     * {@code instance remove|keep <activity> <pos> [dimension]}. The controllers' own removeInstance
     * toggles the pending mark on a running instance, so this checks the mark first: "remove" twice
     * never brings an instance back, and "keep" only ever clears the mark.
     */
    private static int remove(CommandContext<CommandSourceStack> ctx, ResourceKey<Level> dimension, boolean keep) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        String where = pos.toShortString() + " (" + dimension.location() + ")";
        Instance instance = instancesOf(host).stream()
            .filter(i -> i.pos().equals(pos) && i.dimension().equals(dimension)).findFirst().orElse(null);
        if (instance == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.not_linked_here", where, id.toString()));
            return 0;
        }
        AdminLog.touchFromCommand(source.getTextName(), host.asBlockEntity()); // diffed into the admin change log
        if (keep) {
            // Raid and arena removeInstance only toggles the mark while the instance is RUNNING; past
            // that it would remove the instance, the opposite of "keep".
            boolean togglesMark = host.asBlockEntity() instanceof DungeonControllerBlockEntity
                || instance.state() == InstanceStatus.RUNNING;
            if (!instance.pendingRemoval() || !togglesMark) {
                source.sendFailure(Component.translatable("message.arenas_ld.instance.not_pending", where));
                return 0;
            }
            toggleRemoval(host, pos, dimension); // a pending instance: this clears the mark
            host.syncViewers();
            ArenasLdMod.LOGGER.info("{} kept instance {} of {} (pending removal cancelled)", source.getTextName(), where, id);
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.kept", where, id.toString()), true);
            return 1;
        }
        if (instance.pendingRemoval()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.already_pending", where));
            return 0;
        }
        if (!toggleRemoval(host, pos, dimension)) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.not_linked_here", where, id.toString()));
            return 0;
        }
        host.syncViewers();
        boolean stillThere = instancesOf(host).stream()
            .anyMatch(i -> i.pos().equals(pos) && i.dimension().equals(dimension));
        ArenasLdMod.LOGGER.info("{} {} instance {} of {}", source.getTextName(),
            stillThere ? "marked for removal" : "removed", where, id);
        source.sendSuccess(() -> Component.translatable(stillThere ? "message.arenas_ld.instance.removal_pending"
            : "message.arenas_ld.instance.removed", where, id.toString()), true);
        return 1;
    }

    /** The controller's own removeInstance: removes a free instance, toggles the pending mark of a running one. */
    private static boolean toggleRemoval(ActivityHost host, BlockPos pos, ResourceKey<Level> dimension) {
        return switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> c.removeInstance(pos);
            case RaidControllerBlockEntity c -> c.removeInstance(pos, dimension);
            case ArenaControllerBlockEntity c -> c.removeInstance(pos, dimension);
            default -> false;
        };
    }

    private static LiteralArgumentBuilder<CommandSourceStack> testNode(String kind) {
        return literal(kind).then(argument("activity", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS)
            .then(argument("pos", BlockPosArgument.blockPos()).then(argument("dimension", DimensionArgument.dimension())
                .then(argument("number", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                    .executes(ctx -> test(ctx, kind))))));
    }

    private static int test(CommandContext<CommandSourceStack> ctx, String kind) throws CommandSyntaxException {
        var source = ctx.getSource();
        var player = source.getPlayerOrException();
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), ResourceLocationArgument.getId(ctx, "activity"));
        ServerLevel level = DimensionArgument.getDimension(ctx, "dimension");
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        int number = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "number");
        boolean started = switch (host) {
            case ArenaControllerBlockEntity arena when kind.equals("wave") ->
                arena.testWave(player, new InstanceKey(level.dimension(), pos), number);
            case DungeonControllerBlockEntity dungeon when kind.equals("room") ->
                net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle.testRoom(player, level, dungeon, pos, number);
            case null, default -> false;
        };
        if (!started) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.instance.test_failed",
                "Test run could not start. Choose a valid room or wave in a free instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.instance.test_started",
            "Test run started. Rewards and rankings are disabled."), false);
        return 1;
    }

    private static int add(CommandContext<CommandSourceStack> ctx, ServerLevel level) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        BlockEntity spawner = level.getBlockEntity(pos);
        AdminLog.touchFromCommand(source.getTextName(), host.asBlockEntity()); // diffed into the admin change log
        Block expected;
        Boolean added = null;
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity controller -> {
                expected = BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK;
                if (controller.getInstances().contains(pos) && !controller.getInstanceDimension(pos).equals(level.dimension())) {
                    // A dungeon controller holds one instance per position, whatever the dimension.
                    source.sendFailure(Component.translatable("message.arenas_ld.instance.position_taken", id.toString(),
                        controller.getInstanceDimension(pos).location().toString()));
                    return 0;
                }
                if (spawner instanceof DungeonBossSpawnerBlockEntity) {
                    added = controller.addInstance(pos, level.dimension());
                }
            }
            case RaidControllerBlockEntity controller -> {
                expected = BlockRegistry.RAID_BOSS_SPAWNER_BLOCK;
                if (spawner instanceof RaidBossSpawnerBlockEntity) {
                    added = controller.addInstance(pos, level.dimension());
                }
            }
            case ArenaControllerBlockEntity controller -> {
                expected = BlockRegistry.ARENA_SPAWNER_BLOCK;
                if (spawner instanceof ArenaSpawnerBlockEntity) {
                    added = controller.addInstance(pos, level.dimension());
                }
            }
            default -> {
                return 0;
            }
        }
        String where = pos.toShortString() + " (" + level.dimension().location() + ")";
        if (added == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.wrong_block",
                expected.getName(), where));
            return 0;
        }
        if (!added) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.already_linked", where, id.toString()));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.added", where, id.toString()), true);
        InstanceCheck.Report report = InstanceCheck.check(level, pos);
        if (report != null) {
            send(source, report);
        }
        return 1;
    }

    private static int checkAt(CommandContext<CommandSourceStack> ctx, ServerLevel level) {
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        InstanceCheck.Report report = InstanceCheck.check(level, pos);
        if (report == null) {
            ctx.getSource().sendFailure(Component.translatable("message.arenas_ld.instance.not_an_instance",
                pos.toShortString() + " (" + level.dimension().location() + ")"));
            return 0;
        }
        send(ctx.getSource(), report);
        return report.errors() == 0 ? 1 : 0;
    }

    private static int checkActivity(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        MinecraftServer server = source.getServer();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        if (host instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            // Said first: a controller whose save failed to load may list no instances at all.
            BlockPos at = host.asBlockEntity().getBlockPos();
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.instance.broken_activity",
                "The controller of %s failed to load its save (%s). The original data is kept and saved unchanged, so"
                    + " changes made since the restart are not saved. Fix the cause and restart, restore it with"
                    + " /arenasld activity restore %s, or keep what it holds now with /arenasld instance accept_loaded %s.",
                id.toString(), holder.brokenSave().error(), id.toString(),
                at.getX() + " " + at.getY() + " " + at.getZ() + " " + host.asBlockEntity().getLevel().dimension().location()));
        }
        List<Instance> instances = instancesOf(host);
        if (instances.isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.none", id.toString()));
            return 0;
        }
        int clean = 0;
        for (Instance instance : instances) {
            ServerLevel level = server.getLevel(instance.dimension());
            String where = instance.pos().toShortString() + " (" + instance.dimension().location() + ")";
            InstanceCheck.Report report = level == null ? null : InstanceCheck.check(level, instance.pos());
            if (report == null) {
                source.sendFailure(Component.translatable("message.arenas_ld.instance.not_an_instance", where));
                continue;
            }
            send(source, report);
            if (report.errors() == 0) {
                clean++;
            }
        }
        int total = instances.size();
        int ok = clean;
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.checked", ok, total)
            .withStyle(ok == total ? ChatFormatting.GREEN : ChatFormatting.YELLOW), false);
        return clean;
    }

    /**
     * {@code instance accept_loaded <pos> [dimension]}: drops the kept save of the controller, room or spawner at
     * {@code pos} whose save failed to load (see {@link BrokenSave}), so what it holds now is saved from here on.
     * The original data is gone after the next save, so this is for when it can't be fixed or restored.
     */
    private static int acceptLoaded(CommandContext<CommandSourceStack> ctx, ServerLevel level) {
        CommandSourceStack source = ctx.getSource();
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        String where = pos.toShortString() + " (" + level.dimension().location() + ")";
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof BrokenSave.Holder holder) || !holder.brokenSave().has()) {
            source.sendFailure(Component.translatableWithFallback("message.arenas_ld.instance.nothing_kept",
                "Nothing at %s kept a save that failed to load.", where));
            return 0;
        }
        String error = holder.brokenSave().error();
        if (be instanceof ActivityHost) {
            AdminLog.touchFromCommand(source.getTextName(), be); // before the clear, so what is dropped is in the log
        }
        holder.brokenSave().clear();
        if (be instanceof ActivityHost host) {
            host.clearSettingsLoadFailed(); // settings snapshots resume from what it holds now
            SettingsSnapshots.changed(be);
            ActivityRegistry.refresh(host);
        }
        be.setChanged();
        ArenasLdMod.LOGGER.warn("{} accepted what {} at {} loaded; its original save (which failed with: {}) is dropped",
            source.getTextName(), be.getClass().getSimpleName(), where, error);
        Component what = be.getBlockState().getBlock().getName();
        source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.instance.accepted",
            "%s at %s now saves what it holds; its original save is dropped.", what, where), true);
        return 1;
    }

    record Instance(BlockPos pos, ResourceKey<Level> dimension, InstanceStatus state, int cooldownTicks,
                            boolean pendingRemoval) {
    }

    static List<Instance> instancesOf(ActivityHost host) {
        List<Instance> instances = new ArrayList<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> c.getInstances().forEach(pos -> {
                // Dungeons keep no status per instance: a run or a cooldown timer says it.
                int cooldown = c.getInstanceCooldownTimers().getOrDefault(pos, 0);
                InstanceStatus state = c.getActiveRuns().containsKey(pos) ? InstanceStatus.RUNNING
                    : cooldown > 0 ? InstanceStatus.COOLDOWN : InstanceStatus.FREE;
                instances.add(new Instance(pos, c.getInstanceDimension(pos), state, cooldown,
                    c.getPendingInstanceRemovals().contains(pos)));
            });
            case RaidControllerBlockEntity c -> c.getInstances()
                .forEach(inst -> instances.add(new Instance(inst.spawnerPos(), inst.dimension(), inst.status(),
                    inst.cooldownTicksRemaining(), c.getPendingInstanceRemovals().contains(inst.key()))));
            case ArenaControllerBlockEntity c -> c.getInstances()
                .forEach(inst -> instances.add(new Instance(inst.spawnerPos(), inst.dimension(), inst.status(),
                    inst.cooldownTicksRemaining(), c.getPendingInstanceRemovals().contains(inst.key()))));
            default -> {
            }
        }
        return instances;
    }

    static void send(CommandSourceStack source, InstanceCheck.Report report) {
        String where = report.pos().toShortString() + " (" + report.dimension().location() + ")";
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.check_header", report.what(), where)
            .withStyle(ChatFormatting.GOLD), false);
        Component linked = report.linkedTo().isEmpty()
            ? Component.translatable("message.arenas_ld.instance.not_linked").withStyle(ChatFormatting.YELLOW)
            : Component.translatable("message.arenas_ld.instance.linked_to",
                report.linkedTo().stream().map(ResourceLocation::toString).collect(Collectors.joining(", ")))
                .withStyle(ChatFormatting.GRAY);
        source.sendSuccess(() -> Component.literal(" ").append(linked), false);
        source.sendSuccess(() -> Component.literal(" ").append(report.summary()).withStyle(ChatFormatting.GRAY), false);
        if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer && report.testKind() != null
            && report.linkedTo().size() == 1) {
            BlockPos pos = report.pos();
            String command = "/arenasld instance test " + report.testKind() + " " + report.linkedTo().getFirst()
                + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + report.dimension().location() + " ";
            source.sendSuccess(() -> Component.translatableWithFallback("message.arenas_ld.instance.test_button", "[Test Run]")
                .withStyle(style -> style.withColor(ChatFormatting.AQUA)
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND, command))
                    .withHoverEvent(new net.minecraft.network.chat.HoverEvent(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                        Component.translatableWithFallback("message.arenas_ld.instance.test_button.hover",
                            "Enter the room or wave number to test. No rewards or rankings.")))), false);
        }
        List<InstanceCheck.Problem> problems = report.problems();
        for (int i = 0; i < Math.min(problems.size(), MAX_PROBLEM_LINES); i++) {
            InstanceCheck.Problem problem = problems.get(i);
            boolean error = problem.severity() == InstanceCheck.Severity.ERROR;
            MutableComponent line = Component.literal(error ? " ✖ " : " ! ").append(problem.message())
                .withStyle(error ? ChatFormatting.RED : ChatFormatting.YELLOW);
            source.sendSuccess(() -> line, false);
        }
        if (problems.size() > MAX_PROBLEM_LINES) {
            int more = problems.size() - MAX_PROBLEM_LINES;
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.more_problems", more)
                .withStyle(ChatFormatting.GRAY), false);
        }
        if (problems.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.no_problems")
                .withStyle(ChatFormatting.GREEN), false);
        }
    }
}
