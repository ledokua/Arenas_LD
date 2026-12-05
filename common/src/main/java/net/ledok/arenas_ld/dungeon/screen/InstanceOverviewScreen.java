package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.activity.InstanceCheck;
import net.ledok.arenas_ld.dungeon.packet.DbsMoveRoomPayload;
import net.ledok.arenas_ld.dungeon.packet.DbsRemoveRoomPayload;
import net.ledok.arenas_ld.dungeon.packet.DbsSetRoomMarkerPayload;
import net.ledok.arenas_ld.dungeon.packet.MobSpawnerSetNamePayload;
import net.ledok.arenas_ld.dungeon.packet.RoomRemoveSpawnerPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomSetNamePayload;
import net.ledok.arenas_ld.dungeon.packet.RoomSetObjectivePayload;
import net.ledok.arenas_ld.dungeon.packet.SpawnerSetBasicsPayload;
import net.ledok.arenas_ld.dungeon.packet.UpdateDbsEntityDefPayload;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.networking.ModPackets;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ProblemInfo;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.RoomInfo;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.SpawnerInfo;
import net.ledok.arenas_ld.packet.SummonDataPayloads;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.screen.ArenasUi;
import net.ledok.arenas_ld.screen.IdSuggestionDropdown;
import net.ledok.arenas_ld.screen.MobAttributesScreen;
import net.ledok.arenas_ld.screen.MobAttributesScreenHandler;
import net.ledok.arenas_ld.screen.SummonDataEditor;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Toggle;
import net.ledok.vectorlib.client.canvas.widget.Dropdown;
import net.ledok.vectorlib.client.canvas.widget.Label;
import net.ledok.vectorlib.client.canvas.widget.NumberField;
import net.ledok.vectorlib.client.canvas.widget.ScrollPanel;
import net.ledok.vectorlib.client.canvas.widget.SplitView;
import net.ledok.vectorlib.client.canvas.widget.TextField;
import net.ledok.vectorlib.client.canvas.widget.VirtualList;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The Instance Overview (4.48.0): every room of a dungeon instance in one screen, opened from the Dungeon Boss
 * Spawner screen, the controller admin's Instances tab, {@code /arenasld instance rooms} or {@code /arenasld room
 * here}. Client-only and menu-less (like the Dungeon Tool screen), so it works at any distance and in any dimension.
 *
 * <p>Left: the rooms in the boss spawner's order with their objective, spawners, mobs and problem count. Right: the
 * picked room — name, objective, each spawner's mob, count, wave and name, buttons to the attribute, equipment and
 * extra-data editors and the full room and spawner screens, and the checker's problems with Go and Fix. Every edit is
 * sent with the existing editor packets (permission level 2, logged in the admin change log); the server pushes the
 * overview again after each change. Select with tool, Go (teleport, with Back) and Test act on the room.
 *
 * <p>While the builder types in the right pane, server updates refresh only the room list, so nothing they typed is
 * replaced; Apply (or picking another room) shows the latest data again.
 */
public class InstanceOverviewScreen extends CanvasScreen {
    private static final String SPLIT_KEY = "arenas_ld/instance_overview";
    private static final float ROW_H = 34;

    /** The instance asked for by this client (a button or a way back), so its first payload may open the screen. */
    private static @Nullable BlockPos awaiting;
    /** An editor opened from the overview: closing it (see {@link #editorClosed}) brings the overview back. */
    private static @Nullable Return pendingReturn;
    /** When an overview screen last went away: a push already on its way then must not reopen it. */
    private static long lastRemovedMs;

    /** How long an armed way back waits for its editor while the overview is still shown (a refused open). */
    private static final long RETURN_OPEN_MS = 3000;

    private record Return(BlockPos editor, ResourceKey<Level> dimension, BlockPos dbsPos, @Nullable BlockPos room,
                          long armedAt) {
    }

    private Data data;
    private @Nullable BlockPos selected;
    /** Typed in the right pane since its last rebuild: server pushes then leave it alone. */
    private boolean editing;
    private boolean closedSent;
    /** An editor this overview opened is about to replace it: the Close then asks the server to keep the chunks. */
    private boolean toEditor;
    /** Rebuild at the next frame: never from inside the click or drag that asked for it. */
    private boolean rebuildPending;
    private float detailScrollY;
    private @Nullable ScrollPanel detailScroll;
    private @Nullable VirtualList<RoomInfo> roomList;
    private final IdSuggestionDropdown.Group dropdowns = new IdSuggestionDropdown.Group();
    /** Bulk edit (4.48.0): the room list ticks rooms and the right pane shows {@link BulkEditPanel}. */
    private boolean bulkMode;
    private final Set<BlockPos> checked = new LinkedHashSet<>();
    /**
     * The last room ticked without shift: a shift-click ticks the range from it. Kept as a position, not a list
     * index, so a server push that reorders or removes rooms can't shift the range's start to another room.
     */
    private @Nullable BlockPos lastTicked;
    private final BulkEditPanel bulk = new BulkEditPanel(new BulkEditPanel.Host() {
        @Override
        public Data data() {
            return data;
        }

        @Override
        public Set<BlockPos> checked() {
            return checked;
        }

        @Override
        public void selectionChanged() {
            editing = false;
            rebuildPending = true;
        }

        @Override
        public void typing() {
            editing = true;
        }

        @Override
        public boolean canEdit() {
            return InstanceOverviewScreen.this.canEdit();
        }
    });

    private InstanceOverviewScreen(Data data) {
        super(Component.translatable("screen.arenas_ld.overview.title"), VectorCanvas.create(640, 360), Placement.Screen.center());
        canvas.theme(ArenasUi.THEME);
        fillWindow(Insets.of(8));
        this.data = data;
        this.selected = data.select().orElse(data.rooms().isEmpty() ? null : data.rooms().getFirst().pos());
    }

    // ---- opening ----

    /** Asks the server for the overview of the instance at {@code dbsPos}; the screen opens when it arrives. */
    public static void request(Optional<ResourceKey<Level>> dimension, BlockPos dbsPos, Optional<BlockPos> select) {
        request(dimension, dbsPos, select, true);
    }

    /** {@code check}: also run the instance-wide checks (on open; a way back from an editor skips them). */
    private static void request(Optional<ResourceKey<Level>> dimension, BlockPos dbsPos, Optional<BlockPos> select,
                                boolean check) {
        awaiting = dbsPos.immutable();
        ArenasNetwork.sendToServer(new InstanceOverviewPayloads.Request(dimension, dbsPos, select, check));
    }

    /** An overview from the server: shown in the open screen, or opened when asked for (or nothing else is open). */
    public static void onPayload(Data payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof InstanceOverviewScreen screen) {
            screen.update(payload);
            return;
        }
        boolean asked = payload.dbsPos().equals(awaiting);
        // Unasked (a command such as /arenasld room here): only onto an empty screen, and never right after the
        // builder closed an overview (a refresh sent just before the server heard of it).
        if (asked || (mc.screen == null && System.currentTimeMillis() - lastRemovedMs > 2000)) {
            awaiting = null;
            mc.setScreen(new InstanceOverviewScreen(payload));
        }
    }

    /**
     * A room, spawner or boss spawner screen closed (its {@code onClose}): when the overview opened it, the overview
     * comes back with the same room picked. Any other editor closing forgets the way back.
     */
    public static void editorClosed(BlockPos editorPos) {
        Return back = pendingReturn;
        pendingReturn = null;
        if (back != null && back.editor().equals(editorPos)) {
            request(Optional.of(back.dimension()), back.dbsPos(), Optional.ofNullable(back.room()), false);
        }
    }

    public static void clear() {
        awaiting = null;
        pendingReturn = null;
    }

    private void armReturn(BlockPos editor) {
        toEditor = true;
        pendingReturn = new Return(editor.immutable(), data.dimension(), data.dbsPos(), selected, System.currentTimeMillis());
    }

    @Override
    protected void init() {
        super.init();
        toEditor = false;
        if (closedSent) {
            // Back from a sub-screen (the attribute editor): the server stopped pushing when we left.
            closedSent = false;
            ArenasNetwork.sendToServer(new InstanceOverviewPayloads.Request(Optional.of(data.dimension()), data.dbsPos(),
                Optional.ofNullable(selected), false));
        }
    }

    @Override
    public void removed() {
        lastRemovedMs = System.currentTimeMillis();
        closedSent = true;
        ArenasNetwork.sendToServer(new InstanceOverviewPayloads.Close(toEditor));
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_TAB && input.focusNext(hasShiftDown())) {
            ArenasUi.revealFocus(input);
            return true;
        }
        if (ArenasUi.swallowsInventoryKey(input, keyCode, scanCode, modifiers)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    protected void onCanvasResized(float width, float height) {
        build();
    }

    @Override
    protected void onCanvasFrame(float partialTick) {
        if (rebuildPending) {
            rebuildPending = false;
            build();
        }
        // An editor that opens replaces this screen. Still here a while after arming: the server refused it (not
        // loaded, gone), so forget the way back, or closing that block's screen later would reopen the overview.
        Return armed = pendingReturn;
        if (armed != null && System.currentTimeMillis() - armed.armedAt() > RETURN_OPEN_MS) {
            pendingReturn = null;
            toEditor = false;
        }
    }

    /**
     * A paste or undo was sent from this screen: unapplied typing in the detail pane is dropped, so the push the write
     * causes rebuilds the pane (never a later Apply sending the values from before the paste).
     */
    void setupWriteSent() {
        editing = false;
    }

    private void update(Data payload) {
        boolean otherInstance = !payload.dbsPos().equals(data.dbsPos()) || !payload.dimension().equals(data.dimension());
        data = payload;
        if (otherInstance) {
            checked.clear();
            lastTicked = null;
        } else {
            checked.removeIf(pos -> payload.room(pos) == null);
        }
        if (otherInstance || payload.select().isPresent()) {
            selected = payload.select().orElse(payload.rooms().isEmpty() ? null : payload.rooms().getFirst().pos());
            editing = false;
        } else if (selected != null && payload.room(selected) == null) {
            selected = payload.rooms().isEmpty() ? null : payload.rooms().getFirst().pos();
            editing = false;
        }
        if (editing && roomList != null) {
            roomList.items(List.copyOf(payload.rooms()));
            roomList.refreshRows();
            return;
        }
        build();
    }

    // ---- build ----

    private void build() {
        if (detailScroll != null) {
            detailScrollY = detailScroll.scrollY();
        }
        canvas.clear();
        detailScroll = null;
        roomList = null;
        float cw = canvas.width();
        float ch = canvas.height();

        Flex root = canvas.add(Flex.column().gap(4).padding(Insets.of(6)));
        root.sizing(Sizing.fill(), Sizing.fill());
        root.background(ArenasUi.flatOutline(ArenasUi.PANEL, ArenasUi.HAIRLINE));
        root.item(header());
        Flex notes = notes();
        if (notes != null) {
            root.item(notes);
        }

        Flex left = Flex.column().gap(2);
        Flex right = Flex.column();
        SplitView split = SplitView.row(left, right).first(230).min(160, 260).remember(SPLIT_KEY);
        split.sizing(Sizing.fill(), Sizing.expand());
        split.onRelease(() -> rebuildPending = true);
        root.item(split);

        buildList(left);
        buildDetail(right);

        root.layoutIn(cw, ch);
        if (detailScroll != null) {
            detailScroll.scrollTo(detailScrollY);
        }
    }

    private Flex header() {
        Flex header = Flex.row().gap(4).alignItems(Align.CENTER);
        header.sizing(Sizing.fill(), Sizing.fixed(20));
        MutableComponent title = Component.translatable("screen.arenas_ld.overview.title");
        if (data.activity().isPresent()) {
            title = Component.translatable("screen.arenas_ld.overview.title_activity", data.activity().get().toString(),
                data.instanceNumber(), data.instanceCount());
        }
        Label titleLabel = ArenasUi.label(100, title, ArenasUi.INK);
        titleLabel.sizing(Sizing.expand(), Sizing.content());
        header.item(titleLabel);

        Component state = data.loading() ? Component.translatable("screen.arenas_ld.overview.loading")
            : data.held() ? Component.translatable("screen.arenas_ld.overview.held")
            : Component.translatable("screen.arenas_ld.overview.free");
        Label stateLabel = ArenasUi.label(110, state, data.loading() ? ArenasUi.INK_DIM : data.held() ? ArenasUi.WARN : ArenasUi.GOOD);
        stateLabel.tooltip(Component.translatable(data.held() ? "screen.arenas_ld.overview.held.hint"
            : "screen.arenas_ld.overview.free.hint"));
        header.item(stateLabel);

        Button prev = ArenasUi.button(Component.literal("◀"), 20, 18, () ->
            data.previous().ifPresent(pos -> request(Optional.empty(), pos, Optional.empty())));
        prev.enabled(data.previous().isPresent());
        prev.tooltip(Component.translatable("screen.arenas_ld.overview.previous"));
        header.item(prev);
        Button next = ArenasUi.button(Component.literal("▶"), 20, 18, () ->
            data.next().ifPresent(pos -> request(Optional.empty(), pos, Optional.empty())));
        next.enabled(data.next().isPresent());
        next.tooltip(Component.translatable("screen.arenas_ld.overview.next"));
        header.item(next);

        Button bulkToggle = ArenasUi.button(Component.translatable(bulkMode ? "screen.arenas_ld.bulk.done"
            : "screen.arenas_ld.bulk.toggle"), () -> {
            bulkMode = !bulkMode;
            editing = false;
            rebuildPending = true;
        });
        bulkToggle.tooltip(Component.translatable("screen.arenas_ld.bulk.toggle.hint"));
        header.item(bulkToggle);

        Button check = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.check"), () -> {
            editing = false;
            ArenasNetwork.sendToServer(new InstanceOverviewPayloads.Request(Optional.of(data.dimension()), data.dbsPos(),
                Optional.ofNullable(selected), true));
        });
        check.tooltip(Component.translatable("screen.arenas_ld.overview.check.hint"));
        header.item(check);

        header.item(SetupClipboard.undoButton());
        if (data.back()) {
            Button back = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.back"), () -> {
                action(ActionKind.BACK, data.dbsPos(), Optional.empty(), -1);
                onClose();
            });
            back.tooltip(Component.translatable("screen.arenas_ld.overview.back.hint"));
            header.item(back);
        }
        header.item(ArenasUi.closeButton(this::onClose));
        return header;
    }

    /** Instance-wide problems, and why editing is off in another dimension. */
    private @Nullable Flex notes() {
        Flex notes = Flex.column().gap(1);
        notes.sizing(Sizing.fill(), Sizing.content());
        boolean any = false;
        if (!canEdit()) {
            notes.item(ArenasUi.label(200, Component.translatable("screen.arenas_ld.overview.other_dimension",
                data.dimension().location().toString()), ArenasUi.WARN));
            any = true;
        }
        List<ProblemInfo> problems = data.instanceProblems();
        int shown = Math.min(3, problems.size());
        for (int i = 0; i < shown; i++) {
            ProblemInfo problem = problems.get(i);
            notes.item(ArenasUi.label(200, Component.literal(problem.error() ? "✖ " : "! ").append(problem.message()),
                problem.error() ? ArenasUi.DANGER : ArenasUi.WARN));
            any = true;
        }
        if (problems.size() > shown) {
            Label more = ArenasUi.label(200, Component.translatable("message.arenas_ld.instance.more_problems",
                problems.size() - shown), ArenasUi.INK_DIM);
            more.tooltip(() -> problems.stream().map(ProblemInfo::message).toList());
            notes.item(more);
            any = true;
        }
        if (!data.checked() && !data.loading()) {
            notes.item(ArenasUi.label(200, Component.translatable("screen.arenas_ld.overview.not_checked"), ArenasUi.INK_DIM));
            any = true;
        }
        return any ? notes : null;
    }

    // ---- left: the rooms ----

    private void buildList(Flex left) {
        left.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.rooms", data.rooms().size())));
        VirtualList<RoomInfo> list = new VirtualList<>(100, 100, ROW_H, this::roomRow);
        list.sizing(Sizing.fill(), Sizing.expand());
        list.emptyText(Component.translatable(data.loading() ? "screen.arenas_ld.overview.loading"
            : "screen.arenas_ld.overview.no_rooms"));
        list.barWidth(4);
        list.items(List.copyOf(data.rooms()));
        left.item(list);
        roomList = list;
        int index = selected == null ? -1 : indexOf(selected);
        if (index >= 0) {
            list.scrollToIndex(index);
        }
    }

    private Flex roomRow(RoomInfo room, int index, float width) {
        boolean isSelected = room.pos().equals(selected);
        Flex row = Flex.column().gap(1).padding(Insets.of(1, 2, 1, 2));
        row.sizing(Sizing.fixed(width), Sizing.fixed(ROW_H - 2));
        if (bulkMode) {
            isSelected = checked.contains(room.pos());
        }
        row.backgroundFill(isSelected ? ArenasUi.ROW_BG : ArenasUi.PANEL_2, isSelected ? ArenasUi.ACCENT : ArenasUi.HAIRLINE, 1);

        String name = !room.loaded() ? Component.translatable("screen.arenas_ld.overview.not_loaded").getString()
            : room.name().isBlank() ? room.pos().toShortString() : room.name();
        StringBuilder badges = new StringBuilder();
        if (data.startRoom().map(room.pos()::equals).orElse(false)) {
            badges.append("S ");
        }
        if (data.finalRoom().map(room.pos()::equals).orElse(false)) {
            badges.append("F ");
        }
        long errors = room.errors();
        long warnings = room.problems().size() - errors;
        if (errors > 0) {
            badges.append("✖").append(errors).append(' ');
        } else if (warnings > 0) {
            badges.append("!").append(warnings).append(' ');
        } else if (room.loaded()) {
            badges.append("✔");
        }
        String box = !bulkMode ? "" : checked.contains(room.pos()) ? "☑ " : "☐ ";
        Button pick = new Button(width - 4, 16, Component.literal(box + (index + 1) + ". " + name), () -> {
            if (bulkMode) {
                tick(room.pos(), index);
            } else {
                pick(room.pos());
            }
        });
        pick.secondary(Component.literal(badges.toString().trim()));
        pick.secondaryColor(errors > 0 ? ArenasUi.DANGER : warnings > 0 ? ArenasUi.WARN : ArenasUi.GOOD);
        pick.tooltipWhenCut(true);
        pick.sizing(Sizing.fill(), Sizing.fixed(16));
        row.item(pick);

        Component status = room.loaded()
            ? Component.translatable("screen.arenas_ld.overview.row_status", objectiveShort(room.objective()),
                room.spawners().size(), room.mobTotal(), room.waves())
            : Component.literal(room.pos().toShortString());
        Label line = ArenasUi.label(width - 6, status, ArenasUi.INK_DIM);
        line.sizing(Sizing.fill(), Sizing.content());
        row.item(line);
        return row;
    }

    /** Bulk mode: ticks or unticks a room; shift-click sets the whole range from the last plain click to this state. */
    private void tick(BlockPos room, int index) {
        boolean on = !checked.contains(room);
        int anchor = lastTicked == null ? -1 : indexOf(lastTicked);
        if (lastTicked != null && anchor < 0) {
            lastTicked = null; // that room is no longer in the list
        }
        if (hasShiftDown() && anchor >= 0) {
            int from = Math.min(anchor, index);
            int to = Math.max(anchor, index);
            for (int i = from; i <= to; i++) {
                BlockPos pos = data.rooms().get(i).pos();
                if (on) {
                    checked.add(pos);
                } else {
                    checked.remove(pos);
                }
            }
        } else {
            if (on) {
                checked.add(room);
            } else {
                checked.remove(room);
            }
            lastTicked = room.immutable();
        }
        editing = false;
        rebuildPending = true;
    }

    private void pick(BlockPos room) {
        selected = room;
        editing = false;
        detailScrollY = 0;
        rebuildPending = true;
    }

    // ---- right: the picked room ----

    private void buildDetail(Flex right) {
        Flex content = Flex.column().gap(4).padding(Insets.of(2, 8, 6, 6));
        content.sizing(Sizing.fill(), Sizing.content());
        RoomInfo room = selected == null ? null : data.room(selected);
        if (bulkMode) {
            bulk.build(content);
        } else if (room == null) {
            content.item(ArenasUi.label(200, Component.translatable(data.loading() ? "screen.arenas_ld.overview.loading"
                : "screen.arenas_ld.overview.pick_room"), ArenasUi.INK_DIM));
        } else {
            roomDetail(content, room);
        }
        ScrollPanel scroll = new ScrollPanel(100, 100, content);
        scroll.sizing(Sizing.fill(), Sizing.expand());
        scroll.barWidth(5);
        scroll.wheelStep(20);
        right.item(scroll);
        detailScroll = scroll;
    }

    private void roomDetail(Flex content, RoomInfo room) {
        int index = indexOf(room.pos());
        boolean edit = canEdit() && room.loaded();

        // Title, order and markers.
        Flex title = row();
        Label name = ArenasUi.label(100, Component.translatable("screen.arenas_ld.overview.room_title", index + 1,
            data.rooms().size(), room.name().isBlank() ? room.pos().toShortString() : room.name()), ArenasUi.INK);
        name.sizing(Sizing.expand(), Sizing.content());
        title.item(name);
        Button up = small(Component.literal("▲"), () -> moveRoom(room.pos(), -1));
        up.enabled(canEdit() && index > 0);
        up.tooltip(Component.translatable("screen.arenas_ld.overview.move_up"));
        title.item(up);
        Button down = small(Component.literal("▼"), () -> moveRoom(room.pos(), 1));
        down.enabled(canEdit() && index < data.rooms().size() - 1);
        down.tooltip(Component.translatable("screen.arenas_ld.overview.move_down"));
        title.item(down);
        boolean isStart = data.startRoom().map(room.pos()::equals).orElse(false);
        boolean isFinal = data.finalRoom().map(room.pos()::equals).orElse(false);
        Button start = ArenasUi.button(Component.translatable(isStart ? "screen.arenas_ld.overview.start_on"
            : "screen.arenas_ld.overview.start_off"), () -> structural(new DbsSetRoomMarkerPayload(data.dbsPos(), room.pos(), false)));
        start.enabled(canEdit());
        start.tooltip(Component.translatable("screen.arenas_ld.overview.start.hint"));
        title.item(start);
        Button fin = ArenasUi.button(Component.translatable(isFinal ? "screen.arenas_ld.overview.final_on"
            : "screen.arenas_ld.overview.final_off"), () -> structural(new DbsSetRoomMarkerPayload(data.dbsPos(), room.pos(), true)));
        fin.enabled(canEdit());
        fin.tooltip(Component.translatable("screen.arenas_ld.overview.final.hint"));
        title.item(fin);
        content.item(title);

        // Room actions.
        Flex actions = row();
        Button select = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.select"), () -> {
            action(ActionKind.SELECT, room.pos(), Optional.empty(), -1);
            onClose();
        });
        select.enabled(room.loaded() && holdsTool() && canEdit());
        select.tooltip(Component.translatable(holdsTool() ? "screen.arenas_ld.overview.select.hint"
            : "screen.arenas_ld.overview.need_tool"));
        actions.item(select);
        Button go = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.go"), () -> {
            action(ActionKind.GO, room.pos(), Optional.empty(), -1);
            onClose();
        });
        go.enabled(room.loaded() && !data.held());
        go.tooltip(Component.translatable(data.held() ? "screen.arenas_ld.overview.go_held" : "screen.arenas_ld.overview.go.hint"));
        actions.item(go);
        Button test = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.test"), () -> {
            action(ActionKind.TEST, room.pos(), Optional.empty(), -1);
            onClose();
        });
        test.enabled(room.loaded() && !data.held() && data.activity().isPresent());
        test.tooltip(Component.translatable("screen.arenas_ld.overview.test.hint"));
        actions.item(test);
        Button full = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.full_editor"), () -> {
            armReturn(room.pos());
            send(new ModPackets.OpenBlockMenuPayload(room.pos()));
        });
        full.enabled(edit);
        full.tooltip(Component.translatable("screen.arenas_ld.overview.full_editor.hint"));
        actions.item(full);
        // Copy / paste (4.48.0): the clipboard is on the server; Paste… opens a preview first.
        Button copyRoom = SetupClipboard.copyButton(Component.translatable("screen.arenas_ld.setup.copy"),
            data.dimension(), room.pos());
        copyRoom.enabled(room.loaded());
        actions.item(copyRoom);
        Button pasteRoom = SetupClipboard.pasteButton(Component.translatable("screen.arenas_ld.setup.paste"), room.pos(),
            SetupPayloads.State.ROOM);
        pasteRoom.enabled(edit);
        actions.item(pasteRoom);
        content.item(actions);

        if (!room.loaded()) {
            content.item(ArenasUi.label(200, Component.translatable("screen.arenas_ld.overview.room_not_loaded",
                room.pos().toShortString()), ArenasUi.WARN));
            problems(content, room);
            return;
        }

        // Name.
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.section.name")));
        Flex nameRow = row();
        TextField nameField = ArenasUi.textField(100, room.name(), 64);
        nameField.sizing(Sizing.expand(), Sizing.fixed(18));
        nameField.onChange(text -> editing = true);
        nameField.enabled(edit);
        nameRow.item(nameField);
        Runnable setName = () -> {
            editing = false;
            send(new RoomSetNamePayload(room.pos(), nameField.text()));
        };
        nameField.onSubmit(setName);
        Button setNameButton = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.set"), setName);
        setNameButton.enabled(edit);
        nameRow.item(setNameButton);
        content.item(nameRow);

        objective(content, room, edit);
        status(content, room, edit);
        spawners(content, room, edit);
        problems(content, room);
    }

    private void objective(Flex content, RoomInfo room, boolean edit) {
        RoomObjectiveConfig current = room.objective();
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.section.objective")));
        RoomObjectiveConfig.Type[] chosen = {current.type()};
        Flex first = row();
        Dropdown<RoomObjectiveConfig.Type> type = new Dropdown<>(140, Arrays.asList(RoomObjectiveConfig.Type.values()),
            current.type(), InstanceOverviewScreen::typeName, picked -> {
                chosen[0] = picked;
                editing = true;
            });
        type.enabled(edit);
        type.sizing(Sizing.fixed(140), Sizing.fixed(18));
        first.item(type);
        NumberField entry = number(first, "screen.arenas_ld.overview.entry", current.entryPercent(), 1, 100, edit);
        NumberField cap = number(first, "screen.arenas_ld.overview.mob_cap", current.maxAliveMobs(), 0,
            RoomObjectiveConfig.MAX_MOB_CAP, edit);
        boolean[] autoStart = {current.autoStart()};
        Toggle auto = new Toggle(150, Component.translatable("screen.arenas_ld.room.auto_start"), autoStart[0], on -> {
            autoStart[0] = on;
            editing = true;
        });
        auto.tooltip(Component.translatable("screen.arenas_ld.room.auto_start.hint"));
        auto.enabled(edit);
        auto.sizing(Sizing.content(), Sizing.content());
        first.item(auto);
        content.item(first);
        Flex second = row();
        NumberField survive = number(second, "screen.arenas_ld.overview.survive", current.surviveSeconds(), 1, 3600, edit);
        NumberField interval = number(second, "screen.arenas_ld.overview.interval", current.surviveWaveIntervalSeconds(),
            5, 600, edit);
        Label protectLabel = ArenasUi.label(60, Component.translatable("screen.arenas_ld.overview.protect_mob"), ArenasUi.INK_MID);
        protectLabel.sizing(Sizing.content(), Sizing.content());
        second.item(protectLabel);
        TextField protectMob = ArenasUi.textField(100, current.protectMobId(), 256);
        protectMob.sizing(Sizing.expand(), Sizing.fixed(18));
        protectMob.onChange(text -> editing = true);
        protectMob.enabled(edit);
        second.item(protectMob);
        Button apply = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.apply"), () -> {
            editing = false;
            // The protect position and goal zone stay the server's (RoomObjectiveConfig.sanitized).
            send(new RoomSetObjectivePayload(room.pos(), new RoomObjectiveConfig(chosen[0], (int) survive.value(),
                (int) interval.value(), protectMob.text().trim(), current.protectStationary(), current.protectOffset(),
                current.protectAttributes(), (int) entry.value(), current.zoneCornerA(), current.zoneCornerB(),
                (int) cap.value(), autoStart[0])));
        });
        apply.enabled(edit);
        apply.tooltip(Component.translatable("screen.arenas_ld.overview.objective.hint"));
        second.item(apply);
        content.item(second);
    }

    private void status(Flex content, RoomInfo room, boolean edit) {
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.section.markers")));
        RoomObjectiveConfig objective = room.objective();
        MutableComponent line = Component.translatable("screen.arenas_ld.overview.markers", room.doors(), room.respawns(),
            Component.translatable(room.rewardSet() ? "screen.arenas_ld.overview.yes" : "screen.arenas_ld.overview.no"));
        if (objective.type() == RoomObjectiveConfig.Type.REACH_ZONE) {
            line.append(Component.literal(" · ")).append(Component.translatable(objective.hasZone()
                ? "screen.arenas_ld.overview.zone_set" : "screen.arenas_ld.overview.zone_missing"));
        }
        if (objective.type() == RoomObjectiveConfig.Type.PROTECT) {
            line.append(Component.literal(" · ")).append(Component.translatable(room.protectSet()
                ? "screen.arenas_ld.overview.protect_set" : "screen.arenas_ld.overview.protect_missing"));
        }
        content.item(ArenasUi.label(200, line, ArenasUi.INK_MID));

        Flex tools = row();
        tools.item(toolButton(room, "screen.arenas_ld.overview.tool.link", DungeonToolItem.Mode.LINK, Optional.empty(), edit));
        tools.item(toolButton(room, "screen.arenas_ld.overview.tool.doors", DungeonToolItem.Mode.ROOM_DOOR, Optional.empty(), edit));
        tools.item(toolButton(room, "screen.arenas_ld.overview.tool.respawns", DungeonToolItem.Mode.RESPAWN_POSITION,
            Optional.empty(), edit));
        if (objective.type() == RoomObjectiveConfig.Type.REACH_ZONE) {
            tools.item(toolButton(room, "screen.arenas_ld.overview.tool.zone", DungeonToolItem.Mode.GOAL_ZONE, Optional.empty(), edit));
        }
        if (objective.type() == RoomObjectiveConfig.Type.PROTECT) {
            tools.item(toolButton(room, "screen.arenas_ld.overview.tool.protect", DungeonToolItem.Mode.PROTECT_POSITION,
                Optional.empty(), edit));
        }
        content.item(tools);
    }

    private void spawners(Flex content, RoomInfo room, boolean edit) {
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.section.spawners",
            room.spawners().size())));
        if (room.spawners().isEmpty()) {
            content.item(ArenasUi.label(200, Component.translatable("screen.arenas_ld.dungeon_tool.no_spawners"), ArenasUi.INK_DIM));
        }
        for (SpawnerInfo spawner : room.spawners()) {
            Flex box = Flex.column().gap(2).padding(Insets.of(3));
            box.sizing(Sizing.fill(), Sizing.content());
            box.backgroundFill(ArenasUi.PANEL_2, ArenasUi.HAIRLINE, 1);
            if (!spawner.loaded()) {
                Flex line = row();
                Label label = ArenasUi.label(100, Component.translatable(spawner.missing()
                    ? "screen.arenas_ld.overview.spawner_missing" : "screen.arenas_ld.overview.spawner_not_loaded",
                    spawner.pos().toShortString()), spawner.missing() ? ArenasUi.DANGER : ArenasUi.WARN);
                label.sizing(Sizing.expand(), Sizing.content());
                line.item(label);
                line.item(unlinkButton(room, spawner, edit));
                box.item(line);
                content.item(box);
                continue;
            }
            Flex first = row();
            TextField nameField = null;
            if (spawner.boss()) {
                Label bossLabel = ArenasUi.label(70, Component.translatable("screen.arenas_ld.overview.boss"), ArenasUi.ACCENT);
                bossLabel.sizing(Sizing.fixed(70), Sizing.content());
                first.item(bossLabel);
            } else {
                nameField = ArenasUi.textField(80, spawner.name(), 64);
                nameField.hint(Component.translatable("screen.arenas_ld.overview.spawner_name").getString());
                nameField.sizing(Sizing.fixed(80), Sizing.fixed(18));
                nameField.onChange(text -> editing = true);
                nameField.enabled(edit);
                first.item(nameField);
            }
            IdSuggestionDropdown.Field mobField = IdSuggestionDropdown.textBox(100, spawner.mobId(), 256);
            mobField.sizing(Sizing.expand(), Sizing.fixed(18));
            mobField.changeListeners.add(text -> editing = true);
            mobField.enabled(edit);
            first.item(mobField);
            IdSuggestionDropdown dropdown = new IdSuggestionDropdown(BuiltInRegistries.ENTITY_TYPE, mobField, dropdowns);
            Button chevron = dropdown.chevron();
            chevron.enabled(edit);
            first.item(chevron);
            NumberField count = null;
            if (!spawner.boss()) {
                count = number(first, "screen.arenas_ld.overview.count", spawner.count(), 0,
                    net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition.MAX_SPAWN_COUNT, edit);
            }
            NumberField wave = number(first, "screen.arenas_ld.overview.wave", spawner.wave(), 1,
                net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition.MAX_WAVE, edit);
            TextField finalName = nameField;
            NumberField finalCount = count;
            Button apply = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.apply"), () -> {
                editing = false;
                String mob = mobField.text().trim();
                if (spawner.boss()) {
                    send(new UpdateDbsEntityDefPayload(spawner.pos(), mob, (int) wave.value()));
                    return;
                }
                // Positions are left out, so the server keeps the ones placed with the Dungeon Tool.
                send(new SpawnerSetBasicsPayload(spawner.pos(), mob, (int) finalCount.value(), (int) wave.value(),
                    Optional.empty()));
                if (finalName != null && !finalName.text().equals(spawner.name())) {
                    send(new MobSpawnerSetNamePayload(spawner.pos(), finalName.text()));
                }
            });
            apply.enabled(edit);
            first.item(apply);
            box.item(first);
            box.item(dropdown.panel());

            Flex second = row();
            Label positions = ArenasUi.label(90, Component.translatable("screen.arenas_ld.overview.positions",
                spawner.positions()), spawner.positions() > 0 ? ArenasUi.INK_MID : ArenasUi.INK_DIM);
            positions.sizing(Sizing.expand(), Sizing.content());
            second.item(positions);
            // Details left out of the overview (too large to send) are edited in the spawner's own screen, never
            // from the overview's empty copy, which would wipe them on Save.
            Button attributes = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.attributes",
                spawner.attributeCount()), () -> {
                if (spawner.attributesOmitted()) {
                    openSpawnerScreen(spawner);
                } else {
                    openAttributes(spawner);
                }
            });
            attributes.enabled(edit);
            if (spawner.attributesOmitted()) {
                attributes.tooltip(Component.translatable("screen.arenas_ld.overview.too_large"));
            }
            second.item(attributes);
            Button equipment = ArenasUi.button(Component.translatable(spawner.hasEquipment()
                ? "screen.arenas_ld.overview.equipment_set" : "screen.arenas_ld.overview.equipment"), () -> {
                armReturn(spawner.pos());
                send(new ModPackets.OpenEquipmentEditorPayload(spawner.pos()));
            });
            equipment.enabled(edit);
            second.item(equipment);
            Button extra = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.extra_data"), () -> {
                if (spawner.nbtOmitted()) {
                    openSpawnerScreen(spawner);
                } else {
                    SummonDataEditor.open(canvas, spawner.mobId(), spawner.nbt(), spawner.splitStrength(),
                        (nbt, strength) -> send(new SummonDataPayloads.Set(spawner.pos(), nbt, strength)));
                }
            });
            extra.enabled(edit);
            if (spawner.nbtOmitted()) {
                extra.tooltip(Component.translatable("screen.arenas_ld.overview.too_large"));
            }
            second.item(extra);
            Button open = small(Component.literal("⚙"), () -> openSpawnerScreen(spawner));
            open.enabled(edit);
            open.tooltip(Component.translatable("screen.arenas_ld.overview.open_spawner"));
            second.item(open);
            second.item(toolButton(room, "screen.arenas_ld.overview.tool.place", DungeonToolItem.Mode.MOB_SPAWN_POSITION,
                Optional.of(spawner.pos()), edit));
            Button copyMob = SetupClipboard.copyButton(Component.translatable("screen.arenas_ld.setup.copy"), data.dimension(),
                spawner.pos());
            copyMob.enabled(spawner.loaded());
            second.item(copyMob);
            Button pasteMob = SetupClipboard.pasteButton(Component.translatable("screen.arenas_ld.setup.paste"), spawner.pos(),
                SetupPayloads.State.SPAWNER);
            pasteMob.enabled(edit);
            second.item(pasteMob);
            second.item(unlinkButton(room, spawner, edit));
            box.item(second);
            content.item(box);
        }
    }

    private void problems(Flex content, RoomInfo room) {
        if (room.problems().isEmpty()) {
            if (room.loaded()) {
                content.item(ArenasUi.label(200, Component.translatable("message.arenas_ld.instance.no_problems"), ArenasUi.GOOD));
            }
            return;
        }
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.overview.section.problems",
            room.problems().size())));
        for (ProblemInfo problem : room.problems()) {
            Flex line = row();
            Label text = ArenasUi.label(100, Component.literal(problem.error() ? "✖ " : "! ").append(problem.message()),
                problem.error() ? ArenasUi.DANGER : ArenasUi.WARN);
            text.sizing(Sizing.expand(), Sizing.content());
            line.item(text);
            if (problem.target().isPresent()) {
                Button go = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.go"), () -> {
                    action(ActionKind.GO, room.pos(), problem.target(), -1);
                    onClose();
                });
                go.enabled(!data.held());
                line.item(go);
            }
            Button fix = fixButton(room, problem);
            if (fix != null) {
                line.item(fix);
            }
            content.item(line);
        }
    }

    /** The fix for a problem kind: a tool mode to place what is missing, or an unlink of what is gone. */
    private @Nullable Button fixButton(RoomInfo room, ProblemInfo problem) {
        InstanceCheck.Kind[] kinds = InstanceCheck.Kind.values();
        InstanceCheck.Kind kind = problem.kind() >= 0 && problem.kind() < kinds.length ? kinds[problem.kind()] : InstanceCheck.Kind.OTHER;
        Button fix = switch (kind) {
            case RESPAWN_MISSING -> toolButton(room, "screen.arenas_ld.overview.fix", DungeonToolItem.Mode.RESPAWN_POSITION,
                Optional.empty(), canEdit());
            case ZONE_MISSING -> toolButton(room, "screen.arenas_ld.overview.fix", DungeonToolItem.Mode.GOAL_ZONE,
                Optional.empty(), canEdit());
            case DOOR_MISSING -> toolButton(room, "screen.arenas_ld.overview.fix", DungeonToolItem.Mode.ROOM_DOOR,
                Optional.empty(), canEdit());
            case SPAWNER_MISSING -> problem.target().map(target -> {
                Button unlink = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.unlink"),
                    () -> structural(new RoomRemoveSpawnerPayload(room.pos(), target)));
                unlink.enabled(canEdit());
                return unlink;
            }).orElse(null);
            case ROOM_MISSING -> {
                Button remove = ArenasUi.button(Component.translatable("screen.arenas_ld.overview.remove_room"),
                    () -> structural(new DbsRemoveRoomPayload(data.dbsPos(), room.pos())));
                remove.enabled(canEdit());
                yield remove;
            }
            default -> null;
        };
        if (fix != null) {
            fix.tooltip(Component.translatable("screen.arenas_ld.overview.fix.hint." + kind.name().toLowerCase(Locale.ROOT)));
        }
        return fix;
    }

    // ---- pieces ----

    private Button toolButton(RoomInfo room, String key, DungeonToolItem.Mode mode, Optional<BlockPos> target, boolean edit) {
        Button button = ArenasUi.button(Component.translatable(key), () -> {
            action(ActionKind.SELECT, room.pos(), target, mode.ordinal());
            onClose();
        });
        button.enabled(edit && holdsTool());
        button.tooltip(holdsTool()
            ? Component.translatable("screen.arenas_ld.overview.tool.hint", mode.getName())
            : Component.translatable("screen.arenas_ld.overview.need_tool"));
        return button;
    }

    private Button unlinkButton(RoomInfo room, SpawnerInfo spawner, boolean edit) {
        Button unlink = small(Component.literal("✕"), () -> structural(new RoomRemoveSpawnerPayload(room.pos(), spawner.pos())));
        unlink.enabled(edit || (canEdit() && !spawner.loaded()));
        unlink.tooltip(Component.translatable("screen.arenas_ld.overview.unlink.hint"));
        return unlink;
    }

    /** The spawner's own screen (closing it comes back here). */
    private void openSpawnerScreen(SpawnerInfo spawner) {
        armReturn(spawner.pos());
        send(new ModPackets.OpenBlockMenuPayload(spawner.pos()));
    }

    private void openAttributes(SpawnerInfo spawner) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        // Built from the overview's copy of the list; Save sends UpdateAttributesPayload for this position. The editor
        // has no server menu (container id 0 is the inventory), and closing it comes straight back here.
        toEditor = true;
        mc.setScreen(new MobAttributesScreen(new MobAttributesScreenHandler(0, spawner.pos(), spawner.attributes()),
            mc.player.getInventory(), Component.translatable("screen.arenas_ld.overview.attributes_title"))
            .returnTo(this));
    }

    private NumberField number(Flex row, String labelKey, long value, long min, long max, boolean edit) {
        Label label = ArenasUi.label(40, Component.translatable(labelKey), ArenasUi.INK_MID);
        label.sizing(Sizing.content(), Sizing.content());
        row.item(label);
        NumberField field = new NumberField(44, Math.clamp(value, min, max), v -> editing = true);
        field.range(min, max);
        field.sizing(Sizing.fixed(44), Sizing.fixed(18));
        field.wheelNeedsFocus(true);
        field.enabled(edit);
        row.item(field);
        return field;
    }

    private static Flex row() {
        Flex row = Flex.row().gap(3).alignItems(Align.CENTER);
        row.sizing(Sizing.fill(), Sizing.content());
        return row;
    }

    private static Button small(Component label, Runnable onClick) {
        return ArenasUi.button(label, 18, 18, onClick);
    }

    /**
     * Moves the room by {@code delta} in the order, from its index in the latest data (not the one captured when the
     * pane was built: pushes refresh only the list while the builder types, so that index can be stale).
     */
    private void moveRoom(BlockPos room, int delta) {
        int from = indexOf(room);
        int to = from + delta;
        if (from < 0 || to < 0 || to >= data.rooms().size()) {
            return;
        }
        structural(new DbsMoveRoomPayload(data.dbsPos(), from, to));
    }

    /** An edit that changes the room order, markers or links: the pane is rebuilt from the next push. */
    private void structural(net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        editing = false;
        send(payload);
    }

    private void action(ActionKind kind, BlockPos room, Optional<BlockPos> target, int mode) {
        send(new InstanceOverviewPayloads.Action(kind, data.dimension(), data.dbsPos(), room, target, mode));
    }

    private static void send(net.minecraft.network.protocol.common.custom.CustomPacketPayload payload) {
        ArenasNetwork.sendToServer(payload);
    }

    private int indexOf(BlockPos room) {
        for (int i = 0; i < data.rooms().size(); i++) {
            if (data.rooms().get(i).pos().equals(room)) {
                return i;
            }
        }
        return -1;
    }

    /** Edits go through the editors' packets, which act in the sender's dimension. */
    private boolean canEdit() {
        var player = Minecraft.getInstance().player;
        return player != null && player.level().dimension().equals(data.dimension());
    }

    private static boolean holdsTool() {
        var player = Minecraft.getInstance().player;
        return player != null && (player.getMainHandItem().getItem() instanceof DungeonToolItem
            || player.getOffhandItem().getItem() instanceof DungeonToolItem);
    }

    private static Component typeName(RoomObjectiveConfig.Type type) {
        return Component.translatable("screen.arenas_ld.overview.objective." + type.getSerializedName());
    }

    private static Component objectiveShort(RoomObjectiveConfig objective) {
        return switch (objective.type()) {
            case SURVIVE -> Component.translatable("screen.arenas_ld.overview.short.survive", objective.surviveSeconds(),
                objective.surviveWaveIntervalSeconds());
            case REACH_ZONE -> Component.translatable("screen.arenas_ld.overview.short.reach_zone", objective.clampedEntryPercent());
            default -> typeName(objective.type());
        };
    }
}
