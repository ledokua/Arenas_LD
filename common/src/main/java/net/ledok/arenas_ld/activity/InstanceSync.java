package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.util.BrokenSave;
import net.ledok.arenas_ld.util.ConfigCopy;
import net.ledok.arenas_ld.util.InstanceStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * Instance sync (4.47.0): writes one instance's setup into the activity's other instances, the copies pasted
 * from it with WorldEdit or Axiom, so a retune during a season doesn't mean re-pasting and re-linking every copy.
 *
 * <ul>
 *   <li>{@code /arenasld instance diff <activity> [from]}: read-only, lists which blocks of each copy differ
 *       from instance {@code from} (default 1) and in which parts.</li>
 *   <li>{@code /arenasld instance sync <activity> <from>}: the same preview, and arms a confirm for
 *       {@link #PREVIEW_SECONDS}; {@code ... confirm} writes. Nothing is ever written without the preview.</li>
 *   <li>{@code /arenasld instance sync undo}: puts back what the caller's last sync replaced.</li>
 * </ul>
 *
 * <p>What is copied per block is exactly the Dungeon Tool's copy-settings field list (each block entity's
 * {@code copyConfigFrom}, names included), so positions, links and run state stay each copy's own. The match is
 * strict on purpose: a copy whose structure differs in any way (room list, Start/Final markers, a room's spawner
 * or door offsets, a spawner's type) is skipped as a whole and the first difference is named, because a partial
 * sync of a copy that was changed on purpose would leave it half one thing and half the other. Copies with a run
 * on them (or being prepared), or marked for removal, are skipped too; a source with a run is fine, it is only
 * read.
 *
 * <p>The preview runs each paste on a throwaway copy of the target block (loaded from its save), so the parts
 * it lists are what the paste really changes. The confirm re-plans from scratch and writes only if the plan is
 * the same as the preview's; otherwise it shows the new preview. Like {@code instance check}, both load the
 * chunks of every instance, so this is an admin command, not something to spam.
 *
 * <p>Every written block goes through the admin change log first ({@link AdminLog}), and the undo keeps a
 * throwaway copy of each block as it was; it reverts with the same field list, so a position edited since the
 * sync is not touched. Both the armed preview and the undo live in memory and are gone after a restart.
 */
public final class InstanceSync {
    /** How long a preview stays confirmable. */
    static final int PREVIEW_SECONDS = 120;
    /** Changed blocks listed per copy before the rest is summed up. */
    private static final int MAX_BLOCK_LINES = 8;
    /** The admin log's "via" for every write here. */
    private static final String VIA = "instance_sync";

    /** Per actor (command source name): the preview that a confirm may write. */
    private static final Map<String, Armed> ARMED = new ConcurrentHashMap<>();
    /** Per actor: what the last sync replaced. */
    private static final Map<String, LastSync> UNDO = new ConcurrentHashMap<>();

    private InstanceSync() {
    }

    // ── commands ─────────────────────────────────────────────────────────────

    static LiteralArgumentBuilder<CommandSourceStack> diffNode() {
        return literal("diff")
            .then(argument("activity", ResourceLocationArgument.id())
                .suggests(InstanceCommands.ACTIVITY_IDS)
                .executes(ctx -> preview(ctx, 1, false))
                .then(argument("from", IntegerArgumentType.integer(1))
                    .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "from"), false))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> syncNode() {
        return literal("sync")
            .then(literal("undo").executes(InstanceSync::undo))
            .then(argument("activity", ResourceLocationArgument.id())
                .suggests(InstanceCommands.ACTIVITY_IDS)
                .then(argument("from", IntegerArgumentType.integer(1))
                    .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "from"), true))
                    .then(literal("confirm")
                        .executes(ctx -> confirm(ctx, IntegerArgumentType.getInteger(ctx, "from"))))));
    }

    /** {@code diff} ({@code arm} false) and {@code sync} without confirm: show the plan, arm it for a confirm. */
    private static int preview(CommandContext<CommandSourceStack> ctx, int from, boolean arm) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        Plan plan = planFor(source, id, from);
        if (plan == null) {
            return 0;
        }
        show(source, id, plan, false);
        int changing = plan.changingCopies();
        int total = plan.copies().size();
        if (changing == 0) {
            ARMED.remove(source.getTextName());
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.sync.nothing", from)
                .withStyle(ChatFormatting.GREEN), false);
            return 0;
        }
        if (!arm) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.sync.footer_diff", changing, total,
                id.toString(), from).withStyle(ChatFormatting.YELLOW), false);
            return changing;
        }
        arm(source, id, from, plan);
        return changing;
    }

    private static void arm(CommandSourceStack source, ResourceLocation id, int from, Plan plan) {
        MinecraftServer server = source.getServer();
        ARMED.put(source.getTextName(), new Armed(server, id, from, plan.fingerprint(), server.getTickCount()));
        String command = "/arenasld instance sync " + id + " " + from + " confirm";
        MutableComponent footer = Component.translatable("message.arenas_ld.instance.sync.footer_preview",
            plan.changingCopies(), plan.copies().size(), PREVIEW_SECONDS).withStyle(ChatFormatting.YELLOW);
        if (source.getEntity() instanceof ServerPlayer) {
            footer.append(" ").append(Component.translatable("message.arenas_ld.instance.sync.confirm_button")
                .withStyle(style -> style.withColor(ChatFormatting.AQUA)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.translatable("message.arenas_ld.instance.sync.confirm_button.hover")))));
        } else {
            footer.append(" " + command);
        }
        source.sendSuccess(() -> footer, false);
    }

    /** {@code sync <activity> <from> confirm}: re-plans, and writes only what the caller's preview showed. */
    private static int confirm(CommandContext<CommandSourceStack> ctx, int from) {
        CommandSourceStack source = ctx.getSource();
        MinecraftServer server = source.getServer();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        String actor = source.getTextName();
        Armed armed = ARMED.remove(actor);
        if (armed == null || armed.server() != server || !armed.activity().equals(id) || armed.from() != from
            || server.getTickCount() - armed.tick() > PREVIEW_SECONDS * 20L) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.not_previewed", id.toString(), from,
                PREVIEW_SECONDS));
            return 0;
        }
        Plan plan = planFor(source, id, from);
        if (plan == null) {
            return 0;
        }
        if (!plan.fingerprint().equals(armed.fingerprint())) {
            // A run started, a block was edited or a copy changed in between: show what a confirm would do now.
            source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.changed_since"));
            show(source, id, plan, false);
            if (plan.changingCopies() > 0) {
                arm(source, id, from, plan);
            }
            return 0;
        }

        String uuid = source.getEntity() instanceof ServerPlayer player ? player.getUUID().toString() : null;
        HolderLookup.Provider registries = server.registryAccess();
        List<UndoEntry> undo = new ArrayList<>();
        List<InstanceKey> roots = new ArrayList<>();
        int blocks = 0;
        int copies = 0;
        for (CopyDiff copy : plan.copies()) {
            if (copy.changing().isEmpty()) {
                continue;
            }
            int changedHere = 0;
            for (Pair pair : copy.changing()) {
                BlockEntity target = pair.target();
                BlockEntity before = cloneOf(target, registries);
                if (before == null) {
                    continue; // the preview read it a moment ago; never write a block the undo can't put back
                }
                AdminLog.touch(actor, uuid, target, VIA);
                if (copy(pair.source(), target, registries).any()) {
                    undo.add(new UndoEntry(target.getLevel().dimension(), target.getBlockPos().immutable(), before));
                    changedHere++;
                }
            }
            if (changedHere > 0) {
                blocks += changedHere;
                copies++;
                roots.add(new InstanceKey(copy.instance().dimension(), copy.instance().pos()));
            }
        }
        if (!undo.isEmpty()) {
            UNDO.put(actor, new LastSync(server, id, plan.type(), List.copyOf(roots), List.copyOf(undo)));
        }
        int written = blocks;
        int synced = copies;
        ArenasLdMod.LOGGER.info("{} synced {} blocks in {} copies of {} from instance {}", actor, written, synced, id, from);
        AdminLog.action(server, actor, id, "instance_sync", written, synced, from);
        show(source, id, plan, true);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.sync.done", written, synced,
            id.toString()).withStyle(ChatFormatting.GREEN), true);
        // What was written is a setup the copy never had: check each one again, and show only those with errors.
        for (InstanceKey root : roots) {
            ServerLevel level = server.getLevel(root.dimension());
            InstanceCheck.Report report = level == null ? null : InstanceCheck.check(level, root.pos());
            if (report != null && report.errors() > 0) {
                InstanceCommands.send(source, report);
            }
        }
        return written;
    }

    /** {@code sync undo}: reverts the caller's last sync with the same field list, unless a run is on a copy now. */
    private static int undo(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        MinecraftServer server = source.getServer();
        String actor = source.getTextName();
        LastSync last = UNDO.get(actor);
        if (last == null || last.server() != server) {
            UNDO.remove(actor);
            source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.undo.none"));
            return 0;
        }
        for (InstanceKey root : last.roots()) {
            if (ActivityRegistry.instanceHeld(server, last.type(), root)) {
                source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.undo.busy"));
                return 0;
            }
        }
        UNDO.remove(actor);
        String uuid = source.getEntity() instanceof ServerPlayer player ? player.getUUID().toString() : null;
        HolderLookup.Provider registries = server.registryAccess();
        int restored = 0;
        for (UndoEntry entry : last.entries()) {
            ServerLevel level = server.getLevel(entry.dimension());
            BlockEntity target = level == null ? null : level.getBlockEntity(entry.pos());
            if (target == null || target.getClass() != entry.before().getClass()) {
                continue; // the block is gone or replaced since: nothing of ours to put back
            }
            AdminLog.touch(actor, uuid, target, VIA + "_undo");
            if (copy(entry.before(), target, registries).any()) {
                restored++;
            }
        }
        int count = restored;
        ArenasLdMod.LOGGER.info("{} undid the instance sync of {}: {} blocks restored", actor, last.activity(), count);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.sync.undo.done", count)
            .withStyle(ChatFormatting.GREEN), true);
        return count;
    }

    // ── planning ─────────────────────────────────────────────────────────────

    /** One block to write: the copy's block entity and the source instance's block it takes its setup from. */
    record Pair(BlockEntity source, BlockEntity target) {
    }

    /**
     * One copy compared with the source: why it is skipped (null if not), the blocks that would change, a line
     * per changed block, and a fingerprint of the changes for the confirm.
     */
    record CopyDiff(InstanceCommands.Instance instance, int number, @Nullable Component skipped, List<Pair> changing,
                    List<Component> lines, List<String> fingerprint) {
    }

    record Plan(ArenasApi.ActivityType type, InstanceCommands.Instance source, int from, List<CopyDiff> copies) {
        int changingCopies() {
            return (int) copies.stream().filter(c -> !c.changing().isEmpty()).count();
        }

        List<String> fingerprint() {
            List<String> out = new ArrayList<>();
            copies.forEach(c -> out.addAll(c.fingerprint()));
            return out;
        }
    }

    private record Armed(MinecraftServer server, ResourceLocation activity, int from, List<String> fingerprint, long tick) {
    }

    private record UndoEntry(ResourceKey<Level> dimension, BlockPos pos, BlockEntity before) {
    }

    private record LastSync(MinecraftServer server, ResourceLocation activity, ArenasApi.ActivityType type,
                            List<InstanceKey> roots, List<UndoEntry> entries) {
    }

    /** The plan for {@code id} from instance {@code from}, or null after telling the source why there is none. */
    private static @Nullable Plan planFor(CommandSourceStack source, ResourceLocation id, int from) {
        MinecraftServer server = source.getServer();
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return null;
        }
        List<InstanceCommands.Instance> instances = InstanceCommands.instancesOf(host);
        if (instances.isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.none", id.toString()));
            return null;
        }
        if (from > instances.size()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.no_source", id.toString(), from,
                instances.size()));
            return null;
        }
        InstanceCommands.Instance sourceInstance = instances.get(from - 1);
        ServerLevel sourceLevel = server.getLevel(sourceInstance.dimension());
        BlockEntity sourceRoot = sourceLevel == null ? null : sourceLevel.getBlockEntity(sourceInstance.pos());
        if (!(sourceRoot instanceof DungeonBossSpawnerBlockEntity || sourceRoot instanceof RaidBossSpawnerBlockEntity
            || sourceRoot instanceof ArenaSpawnerBlockEntity)) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.sync.source_unreadable", from,
                where(sourceInstance)));
            return null;
        }
        HolderLookup.Provider registries = server.registryAccess();
        List<CopyDiff> copies = new ArrayList<>();
        for (int i = 0; i < instances.size(); i++) {
            if (i == from - 1) {
                continue;
            }
            copies.add(compare(server, host.activityType(), sourceLevel, sourceRoot, instances.get(i), i + 1, registries));
        }
        return new Plan(host.activityType(), sourceInstance, from, copies);
    }

    private static CopyDiff compare(MinecraftServer server, ArenasApi.ActivityType type, ServerLevel sourceLevel,
                                    BlockEntity sourceRoot, InstanceCommands.Instance copy, int number,
                                    HolderLookup.Provider registries) {
        if (copy.pendingRemoval()) {
            return skipped(copy, number, Component.translatable("message.arenas_ld.instance.sync.skip.pending"));
        }
        if (copy.state() == InstanceStatus.RUNNING
            || ActivityRegistry.instanceHeld(server, type, new InstanceKey(copy.dimension(), copy.pos()))) {
            return skipped(copy, number, Component.translatable("message.arenas_ld.instance.sync.skip.running"));
        }
        ServerLevel level = server.getLevel(copy.dimension());
        if (level == null) {
            return skipped(copy, number, Component.translatable("message.arenas_ld.instance.sync.skip.no_level"));
        }
        List<Pair> pairs = new ArrayList<>();
        Component mismatch = match(sourceLevel, sourceRoot, level, level.getBlockEntity(copy.pos()), pairs);
        if (mismatch != null) {
            return skipped(copy, number,
                Component.translatable("message.arenas_ld.instance.sync.skip.structure", mismatch));
        }
        List<Pair> changing = new ArrayList<>();
        List<Component> lines = new ArrayList<>();
        List<String> fingerprint = new ArrayList<>();
        for (Pair pair : pairs) {
            // A dry run on a throwaway copy: the parts listed are what the real paste will change.
            BlockEntity dry = cloneOf(pair.target(), registries);
            if (dry == null) {
                return skipped(copy, number, Component.translatable("message.arenas_ld.instance.sync.skip.unreadable"));
            }
            ConfigCopy result = copy(pair.source(), dry, registries);
            if (result.any()) {
                changing.add(pair);
                lines.add(Component.translatable("message.arenas_ld.instance.sync.block", label(pair.target()),
                    pair.target().getBlockPos().toShortString(), result.summary()));
                fingerprint.add(number + "@" + copy.dimension().location() + "/" + pair.target().getBlockPos().asLong()
                    + ":" + String.join(",", result.parts()));
            }
        }
        return new CopyDiff(copy, number, null, changing, lines, fingerprint);
    }

    private static CopyDiff skipped(InstanceCommands.Instance copy, int number, Component why) {
        return new CopyDiff(copy, number, why, List.of(), List.of(), List.of());
    }

    /**
     * Pairs every configurable block of the source instance with the copy's block at the same offset, into
     * {@code pairs}. Returns the first structural difference (and leaves {@code pairs} unusable), or null on a
     * full match.
     */
    private static @Nullable Component match(ServerLevel sourceLevel, BlockEntity sourceRoot, ServerLevel level,
                                             @Nullable BlockEntity targetRoot, List<Pair> pairs) {
        if (targetRoot == null || targetRoot.getClass() != sourceRoot.getClass()) {
            return Component.translatable("message.arenas_ld.instance.sync.structure.wrong_block",
                sourceRoot.getBlockState().getBlock().getName());
        }
        pairs.add(new Pair(sourceRoot, targetRoot));
        if (sourceRoot instanceof DungeonBossSpawnerBlockEntity s && targetRoot instanceof DungeonBossSpawnerBlockEntity t) {
            Component mismatch = matchDungeon(sourceLevel, s, level, t, pairs);
            if (mismatch != null) {
                return mismatch;
            }
        }
        // Strict: no block may be in both instances (two instances sharing a room), and none may hold a save that
        // failed to load (a write there wouldn't be saved, and a source like that holds defaults, not its setup).
        Set<BlockEntity> sourceBlocks = Collections.newSetFromMap(new IdentityHashMap<>());
        pairs.forEach(pair -> sourceBlocks.add(pair.source()));
        for (Pair pair : pairs) {
            if (sourceBlocks.contains(pair.target())) {
                return Component.translatable("message.arenas_ld.instance.sync.structure.shared");
            }
            for (BlockEntity be : List.of(pair.source(), pair.target())) {
                if (be instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
                    return Component.translatable("message.arenas_ld.instance.sync.structure.broken_save",
                        be.getBlockState().getBlock().getName(), be.getBlockPos().toShortString());
                }
            }
        }
        return null;
    }

    private static @Nullable Component matchDungeon(ServerLevel sourceLevel, DungeonBossSpawnerBlockEntity s,
                                                    ServerLevel level, DungeonBossSpawnerBlockEntity t, List<Pair> pairs) {
        if (!s.getRoomOffsets().equals(t.getRoomOffsets())) {
            return Component.translatable("message.arenas_ld.instance.sync.structure.rooms", t.getRoomOffsets().size(),
                s.getRoomOffsets().size());
        }
        if (!Objects.equals(relative(s.getAbsoluteStartRoomPos(), s.getBlockPos()),
                relative(t.getAbsoluteStartRoomPos(), t.getBlockPos()))
            || !Objects.equals(relative(s.getAbsoluteFinalRoomPos(), s.getBlockPos()),
                relative(t.getAbsoluteFinalRoomPos(), t.getBlockPos()))) {
            return Component.translatable("message.arenas_ld.instance.sync.structure.markers");
        }
        Set<BlockEntity> paired = Collections.newSetFromMap(new IdentityHashMap<>());
        paired.add(t);
        List<BlockPos> sourceRooms = s.getRooms();
        List<BlockPos> targetRooms = t.getRooms();
        for (int i = 0; i < sourceRooms.size(); i++) {
            int index = i + 1;
            if (!(sourceLevel.getBlockEntity(sourceRooms.get(i)) instanceof RoomControllerBlockEntity sr)) {
                return Component.translatable("message.arenas_ld.instance.sync.structure.source_room_missing", index);
            }
            if (!(level.getBlockEntity(targetRooms.get(i)) instanceof RoomControllerBlockEntity tr)) {
                return Component.translatable("message.arenas_ld.instance.sync.structure.room_missing", index);
            }
            String label = sr.getRoomName().isBlank() ? "#" + index : sr.getRoomName();
            if (!sr.getSpawnerOffsets().equals(tr.getSpawnerOffsets())) {
                return Component.translatable("message.arenas_ld.instance.sync.structure.spawners", label);
            }
            if (!relative(sr.getDoorPositions(), sr.getBlockPos()).equals(relative(tr.getDoorPositions(), tr.getBlockPos()))) {
                return Component.translatable("message.arenas_ld.instance.sync.structure.doors", label);
            }
            if (paired.add(tr)) {
                pairs.add(new Pair(sr, tr));
            }
            List<BlockPos> sourceSpawners = sr.getSpawnerPositions();
            List<BlockPos> targetSpawners = tr.getSpawnerPositions();
            for (int j = 0; j < sourceSpawners.size(); j++) {
                BlockEntity sb = sourceLevel.getBlockEntity(sourceSpawners.get(j));
                BlockEntity tb = level.getBlockEntity(targetSpawners.get(j));
                boolean spawner = sb instanceof MobSpawnerBlockEntity || sb instanceof DungeonBossSpawnerBlockEntity;
                // A room boss that is the instance's own boss spawner must be the copy's own one as well.
                if (!spawner || tb == null || sb.getClass() != tb.getClass() || (sb == s) != (tb == t)) {
                    return Component.translatable("message.arenas_ld.instance.sync.structure.spawner", label,
                        sr.getSpawnerOffsets().get(j).toShortString());
                }
                if (paired.add(tb)) {
                    pairs.add(new Pair(sb, tb));
                }
            }
        }
        return null;
    }

    private static @Nullable BlockPos relative(@Nullable BlockPos absolute, BlockPos origin) {
        return absolute == null ? null : absolute.subtract(origin);
    }

    private static List<BlockPos> relative(List<BlockPos> absolute, BlockPos origin) {
        return absolute.stream().map(pos -> pos.subtract(origin)).toList();
    }

    /** Pastes {@code source}'s setup onto {@code target} (same class): the copy-settings field list, names included. */
    static ConfigCopy copy(BlockEntity source, BlockEntity target, HolderLookup.Provider registries) {
        return switch (target) {
            case MobSpawnerBlockEntity t -> t.copyConfigFrom((MobSpawnerBlockEntity) source, true);
            case RoomControllerBlockEntity t -> t.copyConfigFrom((RoomControllerBlockEntity) source, true);
            case DungeonBossSpawnerBlockEntity t -> t.copyConfigFrom((DungeonBossSpawnerBlockEntity) source);
            case RaidBossSpawnerBlockEntity t -> t.copyConfigFrom((RaidBossSpawnerBlockEntity) source);
            case ArenaSpawnerBlockEntity t -> t.copyConfigFrom((ArenaSpawnerBlockEntity) source, registries);
            default -> throw new IllegalArgumentException("not a copyable block: " + target.getClass().getSimpleName());
        };
    }

    /**
     * A throwaway copy of {@code be} loaded from its save, with no level: writes to it reach nothing else (its
     * {@code setChanged} and block updates need a level). Null if its save doesn't load back.
     */
    private static @Nullable BlockEntity cloneOf(BlockEntity be, HolderLookup.Provider registries) {
        BlockEntity copy = BlockEntity.loadStatic(be.getBlockPos(), be.getBlockState(), be.saveWithFullMetadata(registries),
            registries);
        if (copy == null || copy.getClass() != be.getClass()
            || (copy instanceof BrokenSave.Holder holder && holder.brokenSave().has())) {
            return null;
        }
        return copy;
    }

    // ── output ───────────────────────────────────────────────────────────────

    private static void show(CommandSourceStack source, ResourceLocation id, Plan plan, boolean applied) {
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.sync.header", id.toString(), plan.from(),
            where(plan.source())).withStyle(ChatFormatting.GOLD), false);
        for (CopyDiff copy : plan.copies()) {
            MutableComponent state;
            if (copy.skipped() != null) {
                state = Component.translatable("message.arenas_ld.instance.sync.skipped", copy.skipped())
                    .withStyle(ChatFormatting.RED);
            } else if (copy.changing().isEmpty()) {
                state = Component.translatable("message.arenas_ld.instance.sync.in_sync").withStyle(ChatFormatting.GREEN);
            } else {
                state = Component.translatable(applied ? "message.arenas_ld.instance.sync.changed"
                    : "message.arenas_ld.instance.sync.would_change", copy.changing().size()).withStyle(ChatFormatting.AQUA);
            }
            MutableComponent line = Component.literal(" " + copy.number() + ". " + where(copy.instance()) + ": ")
                .withStyle(ChatFormatting.GRAY).append(state);
            source.sendSuccess(() -> line, false);
            for (int i = 0; i < Math.min(copy.lines().size(), MAX_BLOCK_LINES); i++) {
                Component block = copy.lines().get(i);
                source.sendSuccess(() -> Component.literal("    ").append(block).withStyle(ChatFormatting.GRAY), false);
            }
            if (copy.lines().size() > MAX_BLOCK_LINES) {
                int more = copy.lines().size() - MAX_BLOCK_LINES;
                source.sendSuccess(() -> Component.literal("   ").append(
                    Component.translatable("message.arenas_ld.instance.more_problems", more)).withStyle(ChatFormatting.GRAY), false);
            }
        }
    }

    /** The block's name, with the builder-given name of a room or spawner when it has one. */
    private static Component label(BlockEntity be) {
        MutableComponent name = be.getBlockState().getBlock().getName().copy();
        String given = switch (be) {
            case RoomControllerBlockEntity room -> room.getRoomName();
            case MobSpawnerBlockEntity spawner -> spawner.getSpawnerName();
            default -> "";
        };
        return given.isBlank() ? name : name.append(" \"" + given + "\"");
    }

    private static String where(InstanceCommands.Instance instance) {
        return instance.pos().toShortString() + " (" + instance.dimension().location() + ")";
    }
}
