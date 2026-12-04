package net.ledok.arenas_ld.dungeon.setup;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.util.ConfigCopy;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.minecraft.commands.Commands.literal;

/**
 * Builder copy/paste with undo (4.48.0), all on the server and in memory:
 * <ul>
 *   <li><b>Clipboard</b>: one per builder — a room ({@link RoomSnapshot}) or a spawner ({@link SpawnerSnapshot}).
 *       Copying reads only loaded blocks. Reward commands stay on the server; the client sees a summary.</li>
 *   <li><b>Preview</b>: a paste is planned first ({@link SetupPaste}); the plan is kept under a random token for
 *       {@link #PLAN_TICKS} ticks and Apply carries only the token, so what is written is exactly what was previewed.
 *       If the target changed in between, nothing is written and a fresh preview is sent.</li>
 *   <li><b>Undo</b>: each paste pushes the target's before- and after-snapshot; {@code /arenasld room undo} (or the
 *       Undo button) writes back, through the same setters, only the parts the paste changed that still hold the
 *       pasted value (later edits are kept and named). At most {@link #UNDO_DEPTH} pastes and
 *       {@link #UNDO_SPAWNERS} spawner snapshots per builder.</li>
 * </ul>
 * Clipboard, plans and undo are dropped on logout and on server stop. Every packet and the command need permission
 * level 2 ({@link BuilderAccess#canBuild}); pastes only write blocks whose chunk is loaded, in the builder's own
 * dimension. Live edits are allowed (LeDok 2026-11-28): a room with a run on it is pasted (and undone) too, and takes
 * the new setup from its next wave.
 */
public final class BuilderSetup {
    /** How long a previewed paste can be applied (60 s). */
    static final int PLAN_TICKS = 1200;
    /** Pastes kept for undo per builder. */
    static final int UNDO_DEPTH = 10;
    /** Spawner snapshots kept for undo per builder in all (older pastes are dropped first). */
    static final int UNDO_SPAWNERS = 512;
    private static final String VIA = "setup_paste";

    /** What a builder copied, and where from. */
    record Clip(@Nullable RoomSnapshot room, @Nullable SpawnerSnapshot spawner, ResourceKey<Level> dimension) {
        Component label() {
            if (room != null) {
                return Component.translatable("screen.arenas_ld.setup.clip.room", room.label(), room.spawners().size());
            }
            return spawnerLabel(spawner);
        }
    }

    /** A previewed paste, applied only by its token. */
    private record Plan(long token, ResourceKey<Level> dimension, BlockPos target, int mask, Clip clip, Object before,
                        Object after, Component label, long tick) {
    }

    /**
     * One paste's before- and after-state: undo reverts only the parts the paste changed and nobody changed since.
     * {@code before}/{@code after} are a {@link RoomSnapshot}, a {@link SpawnerSnapshot}, or (a bulk edit, see
     * {@link BulkEdit}) a {@code List<RoomSnapshot>} each, in the same order.
     */
    private record UndoEntry(ResourceKey<Level> dimension, Object before, Object after, Component label) {
        int size() {
            if (before instanceof List<?> rooms) {
                int size = 0;
                for (Object room : rooms) {
                    size += 1 + ((RoomSnapshot) room).spawners().size();
                }
                return size;
            }
            return before instanceof RoomSnapshot room ? 1 + room.spawners().size() : 1;
        }
    }

    private static final Map<UUID, Clip> CLIPBOARD = new HashMap<>();
    private static final Map<UUID, Plan> PLANS = new HashMap<>();
    private static final Map<UUID, Deque<UndoEntry>> UNDO = new HashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private BuilderSetup() {
    }

    public static void register() {
        ArenasEvents.PLAYER_DISCONNECT.add((player, server) -> forget(player.getUUID()));
        ArenasEvents.SERVER_STOPPED.add(server -> clear());
    }

    private static void forget(UUID player) {
        BulkEdit.forget(player);
        CLIPBOARD.remove(player);
        PLANS.remove(player);
        UNDO.remove(player);
    }

    /** Server stopped: everything goes. */
    public static void clear() {
        BulkEdit.clear();
        CLIPBOARD.clear();
        PLANS.clear();
        UNDO.clear();
    }

    // ---- copy ----

    /** Copies the room or spawner at {@code pos} in {@code dimension} (loaded only) to the builder's clipboard. */
    public static void copy(ServerPlayer player, ResourceKey<Level> dimension, BlockPos pos) {
        if (!allowed(player)) {
            return;
        }
        ServerLevel level = player.server.getLevel(dimension);
        if (level == null) {
            return;
        }
        BlockEntity be = BuilderAccess.ifLoaded(level, pos);
        if (be == null) {
            tell(player, Component.translatable("message.arenas_ld.builder.not_loaded", pos.toShortString()));
            return;
        }
        Clip clip;
        MutableComponent message;
        if (be instanceof RoomControllerBlockEntity room) {
            RoomSnapshot snapshot = RoomSnapshot.capture(level, room);
            clip = new Clip(snapshot, null, dimension);
            message = Component.translatable("message.arenas_ld.setup.copied", clip.label());
            if (!snapshot.unloaded().isEmpty()) {
                message.append(" ").append(Component.translatable("message.arenas_ld.setup.copied_unloaded",
                    snapshot.unloaded().size()));
            }
        } else {
            SpawnerSnapshot snapshot = SpawnerSnapshot.capture(be);
            if (snapshot == null) {
                tell(player, Component.translatable("message.arenas_ld.setup.cannot_copy"));
                return;
            }
            clip = new Clip(null, snapshot, dimension);
            message = Component.translatable("message.arenas_ld.setup.copied", clip.label());
        }
        CLIPBOARD.put(player.getUUID(), clip);
        PLANS.remove(player.getUUID());
        player.displayClientMessage(Component.empty().append(message).withStyle(ChatFormatting.YELLOW), true);
        sendState(player, message, false);
    }

    // ---- preview ----

    /**
     * Plans a paste of the clipboard onto {@code target} (in the builder's dimension) and sends the preview.
     * {@code mask} -1 = the defaults for this target; other bits are limited to what the target allows.
     */
    public static void preview(ServerPlayer player, BlockPos target, int mask) {
        preview(player, target, mask, null);
    }

    private static void preview(ServerPlayer player, BlockPos target, int mask, @Nullable Component note) {
        if (!allowed(player)) {
            return;
        }
        Clip clip = CLIPBOARD.get(player.getUUID());
        if (clip == null) {
            tell(player, Component.translatable("message.arenas_ld.setup.clipboard_empty"));
            return;
        }
        ServerLevel level = player.serverLevel();
        if (!BuilderAccess.ready(level, target)) {
            tell(player, Component.translatable("message.arenas_ld.builder.not_loaded", target.toShortString()));
            return;
        }
        BlockEntity be = level.getBlockEntity(target);
        List<Component> lines = new ArrayList<>();
        int[] changed = {0};
        int allowed;
        int chosen;
        boolean sameLayout = false;
        Object before;
        Object after;
        Component targetLabel;
        if (clip.room() != null) {
            if (!(be instanceof RoomControllerBlockEntity room)) {
                tell(player, Component.translatable("message.arenas_ld.setup.needs_room"));
                return;
            }
            RoomSnapshot dst = RoomSnapshot.capture(level, room);
            if (dst.pos().equals(clip.room().pos()) && level.dimension().equals(clip.dimension())) {
                tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.same_block"));
                return;
            }
            sameLayout = clip.room().sameLayout(dst);
            allowed = PasteOption.mask(PasteOption.OBJECTIVE, PasteOption.REWARD, PasteOption.NAME, PasteOption.MOBS,
                PasteOption.WAVES, PasteOption.COUNTS, PasteOption.SPAWNER_NAMES)
                | (sameLayout ? PasteOption.POSITIONS.bit() : 0);
            // Counts follow positions: spawnCount 0 means "unconfigured" and each placed position adds 1, so a
            // count is pasted by default only together with the positions it belongs to.
            int defaults = PasteOption.mask(PasteOption.OBJECTIVE, PasteOption.REWARD, PasteOption.MOBS, PasteOption.WAVES)
                | (sameLayout ? PasteOption.mask(PasteOption.POSITIONS, PasteOption.COUNTS) : 0);
            chosen = (mask < 0 ? defaults : mask) & allowed;
            lines.add(Component.translatable(sameLayout ? "screen.arenas_ld.setup.same_layout"
                : "screen.arenas_ld.setup.other_layout").withStyle(sameLayout ? ChatFormatting.GREEN : ChatFormatting.GRAY));
            after = SetupPaste.pasteRoom(clip.room(), dst, chosen, lines, changed);
            before = dst;
            targetLabel = Component.translatable("screen.arenas_ld.setup.target.room", dst.label());
        } else {
            SpawnerSnapshot dst = SpawnerSnapshot.capture(be);
            if (dst == null) {
                tell(player, Component.translatable("message.arenas_ld.setup.needs_spawner"));
                return;
            }
            if (dst.pos().equals(clip.spawner().pos()) && level.dimension().equals(clip.dimension())) {
                tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.same_block"));
                return;
            }
            allowed = PasteOption.mask(PasteOption.MOBS, PasteOption.WAVES)
                | (dst.boss() ? 0 : PasteOption.mask(PasteOption.COUNTS, PasteOption.NAME));
            // Keep the target's count when it has spawn positions: each placed position counted +1 there.
            int defaults = PasteOption.mask(PasteOption.MOBS, PasteOption.WAVES)
                | (!dst.boss() && dst.def().spawnOffsets().isEmpty() ? PasteOption.COUNTS.bit() : 0);
            chosen = (mask < 0 ? defaults : mask) & allowed;
            SpawnerSnapshot result = SetupPaste.pasteSpawner(clip.spawner(), dst, chosen, false);
            var parts = SetupPaste.spawnerParts(dst, result);
            if (parts.any()) {
                changed[0] = 1;
                lines.add(Component.translatable("screen.arenas_ld.setup.line.single", dst.label(),
                    dst.pos().toShortString(), parts.summary()));
            }
            before = dst;
            after = result;
            targetLabel = Component.translatable("screen.arenas_ld.setup.target.spawner", dst.label(),
                dst.pos().toShortString());
        }
        if (changed[0] == 0) {
            lines.add(Component.translatable("screen.arenas_ld.setup.nothing").withStyle(ChatFormatting.GRAY));
        }
        long token = RANDOM.nextLong();
        PLANS.put(player.getUUID(), new Plan(token, level.dimension(), target.immutable(), chosen, clip, before, after,
            targetLabel, player.server.getTickCount()));
        List<Component> shown = lines.size() > SetupPaste.MAX_LINES
            ? new ArrayList<>(lines.subList(0, SetupPaste.MAX_LINES)) : lines;
        if (lines.size() > SetupPaste.MAX_LINES) {
            shown.add(Component.translatable("message.arenas_ld.instance.more_problems", lines.size() - SetupPaste.MAX_LINES));
        }
        ArenasNetwork.sendToPlayer(player, new SetupPayloads.Plan(token, target.immutable(), clip.room() != null,
            Component.translatable("screen.arenas_ld.setup.title", clip.label(), targetLabel),
            allowed, chosen, sameLayout, List.copyOf(shown), changed[0], note == null ? Component.empty() : note));
    }

    // ---- apply ----

    /** Writes the plan previewed under {@code token}, if nothing changed since; else sends a fresh preview. */
    public static void apply(ServerPlayer player, long token) {
        if (!allowed(player)) {
            return;
        }
        UUID uuid = player.getUUID();
        Plan plan = PLANS.get(uuid);
        if (plan == null || plan.token() != token
                || player.server.getTickCount() - plan.tick() > PLAN_TICKS) {
            PLANS.remove(uuid);
            tell(player, Component.translatable("message.arenas_ld.setup.plan_expired"));
            return;
        }
        if (CLIPBOARD.get(uuid) != plan.clip()) {
            PLANS.remove(uuid);
            tell(player, Component.translatable("message.arenas_ld.setup.clipboard_changed"));
            return;
        }
        ServerLevel level = player.serverLevel();
        if (!level.dimension().equals(plan.dimension()) || !BuilderAccess.ready(level, plan.target())) {
            tell(player, Component.translatable("message.arenas_ld.builder.not_loaded", plan.target().toShortString()));
            return;
        }
        BlockEntity be = level.getBlockEntity(plan.target());
        Object now = be instanceof RoomControllerBlockEntity room ? RoomSnapshot.capture(level, room)
            : SpawnerSnapshot.capture(be);
        if (!plan.before().equals(now)) {
            // Someone (or a tool click) changed the target since the preview: show what a paste would do now.
            preview(player, plan.target(), plan.mask(), Component.translatable("message.arenas_ld.setup.changed_since")
                .withStyle(ChatFormatting.YELLOW));
            return;
        }
        PLANS.remove(uuid);
        SetupPaste.Written written = plan.after() instanceof RoomSnapshot room
            ? SetupPaste.writeRoom(player, level, room, VIA)
            : SetupPaste.writeSpawner(player, level, (SpawnerSnapshot) plan.after(), VIA);
        int dropped = written.changed() > 0
            ? pushUndo(uuid, new UndoEntry(plan.dimension(), plan.before(), plan.after(), plan.label())) : 0;
        ArenasLdMod.LOGGER.info("{} pasted {} onto {} at {}: {} blocks changed", player.getGameProfile().getName(),
            plan.clip().label().getString(), plan.label().getString(), plan.target().toShortString(), written.changed());
        MutableComponent message = Component.translatable("message.arenas_ld.setup.pasted", plan.label(), written.changed());
        if (written.skipped() > 0) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.skipped", written.skipped()));
        }
        if (written.changed() > 0) {
            message.append(" ").append(undoLink());
            if (dropped > 0) {
                message.append(" ").append(Component.translatable("message.arenas_ld.setup.undo.dropped", dropped)
                    .withStyle(ChatFormatting.YELLOW));
            }
            if (be instanceof RoomControllerBlockEntity room && room.isActivated() && !room.isCleared()) {
                message.append(" ").append(Component.translatable("message.arenas_ld.dungeon_tool.copy.live_note"));
            }
        }
        player.sendSystemMessage(message.withStyle(ChatFormatting.GREEN));
        sendState(player, message, false);
    }

    // ---- undo ----

    /** Writes back what the builder's last paste replaced. Returns the number of blocks restored. */
    public static int undo(ServerPlayer player) {
        if (!allowed(player)) {
            return 0;
        }
        Deque<UndoEntry> stack = UNDO.get(player.getUUID());
        UndoEntry entry = stack == null ? null : stack.pollFirst();
        if (entry == null) {
            tell(player, Component.translatable("message.arenas_ld.setup.undo.none"));
            return 0;
        }
        ServerLevel level = player.server.getLevel(entry.dimension());
        if (entry.before() instanceof List<?> rooms) {
            return undoBulk(player, stack, entry, level, rooms);
        }
        BlockPos main = entry.before() instanceof RoomSnapshot room ? room.pos() : ((SpawnerSnapshot) entry.before()).pos();
        if (level == null || !BuilderAccess.ready(level, main)) {
            // Not loaded (never loaded for this): keep the entry for a later try, from closer by or the overview.
            stack.addFirst(entry);
            tell(player, Component.translatable("message.arenas_ld.setup.undo.not_loaded", main.toShortString()));
            return 0;
        }
        // Only what the paste changed and nobody changed since goes back; later edits to other parts (or to the
        // same parts, by anyone) are kept and named.
        ConfigCopy kept = new ConfigCopy();
        SetupPaste.Written written;
        if (entry.before() instanceof RoomSnapshot before) {
            RoomSnapshot restore = level.getBlockEntity(main) instanceof RoomControllerBlockEntity room
                ? SetupPaste.revertRoom(before, (RoomSnapshot) entry.after(), RoomSnapshot.capture(level, room),
                    spawner -> SetupPaste.current(level, spawner), kept)
                : before;
            written = SetupPaste.writeRoom(player, level, restore, VIA + "_undo");
        } else {
            SpawnerSnapshot before = (SpawnerSnapshot) entry.before();
            SpawnerSnapshot now = SetupPaste.current(level, before);
            written = SetupPaste.writeSpawner(player, level,
                now == null ? before : SetupPaste.revertSpawner(before, (SpawnerSnapshot) entry.after(), now, kept),
                VIA + "_undo");
        }
        MutableComponent message = Component.translatable("message.arenas_ld.setup.undo.done", entry.label(),
            written.changed());
        if (written.skipped() > 0) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.skipped", written.skipped()));
        }
        if (kept.any()) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.undo.kept", kept.summary())
                .withStyle(ChatFormatting.YELLOW));
        }
        player.sendSystemMessage(message.withStyle(ChatFormatting.GREEN));
        ArenasLdMod.LOGGER.info("{} undid a paste onto {}: {} blocks restored", player.getGameProfile().getName(),
            entry.label().getString(), written.changed());
        sendState(player, message, false);
        return written.changed();
    }

    /**
     * Undo of a bulk edit: every room goes back as a paste's undo would (only the parts the edit changed and nobody
     * changed since). All its rooms must be loaded, else the entry stays for a later try.
     */
    private static int undoBulk(ServerPlayer player, Deque<UndoEntry> stack, UndoEntry entry, @Nullable ServerLevel level,
                                List<?> befores) {
        List<?> afters = (List<?>) entry.after();
        for (Object before : befores) {
            BlockPos pos = ((RoomSnapshot) before).pos();
            if (level == null || !BuilderAccess.ready(level, pos)) {
                stack.addFirst(entry);
                tell(player, Component.translatable("message.arenas_ld.setup.undo.not_loaded", pos.toShortString()));
                return 0;
            }
        }
        ConfigCopy kept = new ConfigCopy();
        SetupPaste.Written written = new SetupPaste.Written(0, 0);
        for (int i = 0; i < befores.size(); i++) {
            RoomSnapshot before = (RoomSnapshot) befores.get(i);
            RoomSnapshot restore = level.getBlockEntity(before.pos()) instanceof RoomControllerBlockEntity room
                ? SetupPaste.revertRoom(before, (RoomSnapshot) afters.get(i), RoomSnapshot.capture(level, room),
                    spawner -> SetupPaste.current(level, spawner), kept)
                : before;
            written = written.plus(SetupPaste.writeRoom(player, level, restore, BulkEdit.VIA + "_undo"));
        }
        MutableComponent message = Component.translatable("message.arenas_ld.bulk.undo.done", entry.label(),
            written.changed());
        if (written.skipped() > 0) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.skipped", written.skipped()));
        }
        if (kept.any()) {
            message.append(" ").append(Component.translatable("message.arenas_ld.setup.undo.kept", kept.summary())
                .withStyle(ChatFormatting.YELLOW));
        }
        player.sendSystemMessage(message.withStyle(ChatFormatting.GREEN));
        ArenasLdMod.LOGGER.info("{} undid a bulk edit ({}): {} blocks restored", player.getGameProfile().getName(),
            entry.label().getString(), written.changed());
        sendState(player, message, false);
        return written.changed();
    }

    /**
     * A bulk edit was written ({@link BulkEdit}): its before- and after-snapshots go on the builder's undo stack.
     * Returns how many older undo steps that pushed out (the applied message says so).
     */
    static int pushBulkUndo(UUID player, ResourceKey<Level> dimension, List<RoomSnapshot> before,
                            List<RoomSnapshot> after, Component label) {
        return pushUndo(player, new UndoEntry(dimension, List.copyOf(before), List.copyOf(after), label));
    }

    /** The builder's clipboard (for the bulk edits that read it), or null. */
    static @Nullable Clip clip(UUID player) {
        return CLIPBOARD.get(player);
    }

    /**
     * Puts {@code entry} on top of the builder's undo stack and drops the oldest steps past {@link #UNDO_DEPTH} or
     * {@link #UNDO_SPAWNERS} (the new entry always stays). Returns how many older steps were dropped for size, so
     * the caller can tell the builder instead of their history vanishing silently.
     */
    private static int pushUndo(UUID player, UndoEntry entry) {
        Deque<UndoEntry> stack = UNDO.computeIfAbsent(player, k -> new ArrayDeque<>());
        stack.addFirst(entry);
        while (stack.size() > UNDO_DEPTH) {
            stack.pollLast();
        }
        int total = 0;
        int dropped = 0;
        for (Iterator<UndoEntry> it = stack.iterator(); it.hasNext(); ) {
            UndoEntry e = it.next();
            total += e.size();
            if (total > UNDO_SPAWNERS && e != entry) {
                it.remove();
                dropped++;
            }
        }
        return dropped;
    }

    /** {@code /arenasld room undo}: the command form of the Undo button. */
    public static LiteralArgumentBuilder<CommandSourceStack> undoNode() {
        return literal("undo").executes(ctx -> undo(ctx.getSource().getPlayerOrException()));
    }

    // ---- state ----

    /** The builder's clipboard summary and undo depth, for the screens' buttons. */
    public static void sendState(ServerPlayer player) {
        sendState(player, Component.empty(), false);
    }

    /**
     * As {@link #sendState(ServerPlayer)}, with the result of the action that sent it: an open screen shows it as a
     * toast, since the action bar and chat are drawn under the screen.
     */
    static void sendState(ServerPlayer player, Component notice, boolean warn) {
        Clip clip = CLIPBOARD.get(player.getUUID());
        Deque<UndoEntry> stack = UNDO.get(player.getUUID());
        UndoEntry last = stack == null ? null : stack.peekFirst();
        int kind = clip == null ? SetupPayloads.State.EMPTY : clip.room() != null ? SetupPayloads.State.ROOM
            : SetupPayloads.State.SPAWNER;
        ArenasNetwork.sendToPlayer(player, new SetupPayloads.State(kind, clip == null ? Component.empty() : clip.label(),
            stack == null ? 0 : stack.size(), last == null ? Component.empty() : last.label(), notice, warn));
    }

    // ---- helpers ----

    static boolean allowed(ServerPlayer player) {
        if (!BuilderAccess.canBuild(player)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.room_controller.no_permission")
                .withStyle(ChatFormatting.RED));
            return false;
        }
        return true;
    }

    /** "Zombie ×4 · wave 2 (+3 attributes, equipment)" for a copied spawner. */
    static Component spawnerLabel(SpawnerSnapshot spawner) {
        MutableComponent label = Component.translatable(spawner.boss() ? "screen.arenas_ld.setup.clip.boss"
            : "screen.arenas_ld.setup.clip.spawner", spawner.label(), Math.max(1, spawner.def().spawnCount()),
            spawner.def().wave());
        int attributes = spawner.def().attributes().size();
        boolean equipment = !spawner.def().equipment().equals(new net.ledok.arenas_ld.util.EquipmentData());
        if (attributes > 0 || equipment) {
            label.append(" ").append(Component.translatable(equipment ? "screen.arenas_ld.setup.clip.extras_equipment"
                : "screen.arenas_ld.setup.clip.extras", attributes));
        }
        return label;
    }

    static Component undoLink() {
        return Component.translatable("message.arenas_ld.setup.undo_link").withStyle(style -> style
            .withColor(ChatFormatting.AQUA)
            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/arenasld room undo"))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                Component.translatable("message.arenas_ld.setup.undo_hint"))));
    }

    /** A refusal: on the action bar, and as a warning toast on an open screen (via the state). */
    static void tell(ServerPlayer player, Component message) {
        player.displayClientMessage(Component.empty().append(message).withStyle(ChatFormatting.YELLOW), true);
        sendState(player, message, true);
    }

    /** Whether the block entity is something the clipboard can hold. */
    static boolean copyable(@Nullable BlockEntity be) {
        return be instanceof RoomControllerBlockEntity || be instanceof MobSpawnerBlockEntity
            || be instanceof DungeonBossSpawnerBlockEntity;
    }
}
