package net.ledok.arenas_ld.screen;

import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.networking.ModPackets;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.ScrollPanel;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.ledok.vectorlib.client.presentation.Placement;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import net.ledok.arenas_ld.platform.ArenasNetwork;

/**
 * The Dungeon Tool's mode picker, opened by RMB in air. Client-only (no menu): picking a mode
 * sends {@link ModPackets.SetDungeonToolModePayload} for the hand that opened the screen and
 * closes. The active mode is marked; shift+scroll cycling still works for muscle memory.
 *
 * <p>When the tool's source is a room controller, the screen also lists the room's linked
 * spawners (by their builder-given name when they have one). Picking one makes it the room's
 * acting spawner and switches the tool to MOB_SPAWN_POSITION, so world clicks edit that
 * spawner's spawn positions without walking over to it; the gear button opens the spawner's own
 * settings screen, as if the block were right-clicked. Above the list, the room's own row has a gear button
 * that opens the Room Controller screen from anywhere (4.48.0).
 */
public class DungeonToolScreen extends CanvasScreen {

    private static final float W = 210;
    /** Fixed: the mode sections (the last one, Copy settings, adds a header and a button: 5 + 10 + 5 + 18). */
    private static final float H = 305;
    private static final int SPAWNER_ROW_H = 18;
    private static final int SPAWNER_ROW_GAP = 3;
    private static final int SPAWNER_MAX_VISIBLE = 6;

    private final InteractionHand hand;

    public DungeonToolScreen(InteractionHand hand) {
        super(Component.translatable("screen.arenas_ld.dungeon_tool.title"),
            VectorCanvas.create(W, computeHeight(hand)), Placement.Screen.center());
        this.hand = hand;
        canvas.theme(ArenasUi.THEME);
        buildUi();
    }

    /** Vanilla-like at any GUI scale: 1:1 when the menu fits the window, shrunk to fit when not
     *  (this is the one fixed-size screen — the container screens reflow via fillWindow). */
    @Override
    protected void init() {
        super.init();
        placement(ArenasUi.fitCenter(canvas.width(), canvas.height(), width, height));
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_TAB && input.focusNext(hasShiftDown())) {
            ArenasUi.revealFocus(input);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void buildUi() {
        DungeonToolItem.Mode current = DungeonToolItem.selectedMode(currentData(hand));

        Flex root = canvas.add(Flex.column().gap(5).padding(Insets.of(10)));
        root.sizing(Sizing.fill(), Sizing.fill());
        root.background(ArenasUi.flatOutline(ArenasUi.PANEL, ArenasUi.HAIRLINE));

        Flex header = root.item(Flex.row().alignItems(Align.CENTER));
        header.sizing(Sizing.fill(), Sizing.content());
        var title = ArenasUi.label(100, Component.translatable("screen.arenas_ld.dungeon_tool.title"), ArenasUi.INK);
        title.sizing(Sizing.expand(), Sizing.content());
        header.item(title);
        header.item(ArenasUi.closeButton(this::onClose));

        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.link")));
        root.item(modeButton(DungeonToolItem.Mode.LINK, current));

        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.doors")));
        root.item(modeButton(DungeonToolItem.Mode.ROOM_DOOR, current));

        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.positions")));
        root.item(modeButton(DungeonToolItem.Mode.MOB_SPAWN_POSITION, current));
        root.item(modeButton(DungeonToolItem.Mode.ENTRANCE_POSITION, current));
        root.item(modeButton(DungeonToolItem.Mode.RESPAWN_POSITION, current));
        root.item(modeButton(DungeonToolItem.Mode.PROTECT_POSITION, current));
        root.item(modeButton(DungeonToolItem.Mode.GOAL_ZONE, current));

        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.copy")));
        root.item(modeButton(DungeonToolItem.Mode.COPY_SETTINGS, current));

        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.file")));
        root.item(modeButton(DungeonToolItem.Mode.DUNGEON_FILE, current));

        buildSpawnerSection(root);
        buildFileSection(root);
    }

    // ---- Dungeon file (4.55.0) ----

    /** The file view of the tool's selected boss spawner, in file mode; null otherwise. */
    @Nullable
    private static net.ledok.arenas_ld.packet.DungeonFileViewPayload fileView(InteractionHand hand) {
        DungeonToolDataComponent data = currentData(hand);
        var view = net.ledok.arenas_ld.client.DungeonFileViewClient.view();
        if (DungeonToolItem.selectedMode(data) != DungeonToolItem.Mode.DUNGEON_FILE || view == null
                || data.sourcePos().isEmpty() || !view.anchor().equals(data.sourcePos().get())) {
            return null;
        }
        return view;
    }

    /** The raid file view of the tool's selected raid spawner, in file mode (4.57.0); null otherwise. */
    @Nullable
    private static net.ledok.arenas_ld.packet.RaidFileViewPayload raidView(InteractionHand hand) {
        DungeonToolDataComponent data = currentData(hand);
        var view = net.ledok.arenas_ld.client.DungeonFileViewClient.raidView();
        if (DungeonToolItem.selectedMode(data) != DungeonToolItem.Mode.DUNGEON_FILE || view == null
                || data.sourcePos().isEmpty() || !view.anchor().equals(data.sourcePos().get())) {
            return null;
        }
        return view;
    }

    /** One row of action buttons; a click sends the action and closes the screen. */
    private Flex actionRow(java.util.List<net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action> offered,
                           net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action current) {
        Flex actions = Flex.row().gap(3);
        actions.sizing(Sizing.fill(), Sizing.fixed(SPAWNER_ROW_H));
        for (var action : offered) {
            Component label = action == current ? Component.literal("▶").append(action.label()) : action.label();
            Button button = new Button(35, SPAWNER_ROW_H, label, () -> {
                ArenasNetwork.sendToServer(new ModPackets.SetDungeonToolFileTargetPayload(
                    "", action.ordinal(), hand == InteractionHand.MAIN_HAND));
                onClose();
            }).tooltipWhenCut(true);
            button.sizing(Sizing.expand(), Sizing.fixed(SPAWNER_ROW_H));
            actions.item(button);
        }
        return actions;
    }

    private void buildFileSection(Flex root) {
        var raid = raidView(hand);
        if (raid != null) {
            var currentAction = net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.of(currentData(hand).fileAction());
            root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.raid_file.header",
                raid.fileId())));
            root.item(actionRow(net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.RAID, currentAction));
            var info = net.ledok.vectorlib.client.canvas.widget.Label.of(W - 20, Component.translatable(
                "screen.arenas_ld.dungeon_tool.raid_file.info", raid.bossMob(), raid.respawns().size(),
                Component.translatable(raid.boxA().isPresent() ? "screen.arenas_ld.dungeon_tool.raid_file.box_set"
                    : "screen.arenas_ld.dungeon_tool.raid_file.box_none"))).tooltipWhenCut(true);
            root.item(info);
            return;
        }
        var view = fileView(hand);
        if (view == null) {
            return;
        }
        DungeonToolDataComponent data = currentData(hand);
        String picked = data.fileRoom().orElse("");
        var current = net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.of(data.fileAction());
        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.file.header", view.fileId())));
        root.item(actionRow(net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.DUNGEON, current));

        Flex list = Flex.column().gap(SPAWNER_ROW_GAP);
        list.sizing(Sizing.fill(), Sizing.content());
        for (var room : view.rooms()) {
            Component text = Component.literal(room.key().equals(picked) ? "▶ " : "").append(room.label());
            if (room.key().equals(view.startRoom())) {
                text = text.copy().append(Component.translatable("screen.arenas_ld.dungeon_tool.file.start"));
            }
            if (room.key().equals(view.finalRoom())) {
                text = text.copy().append(Component.translatable("screen.arenas_ld.dungeon_tool.file.final"));
            }
            if (room.autoStart()) {
                text = text.copy().append(Component.translatable("screen.arenas_ld.dungeon_tool.file.auto_start"));
            }
            Button pick = new Button(W - 20, SPAWNER_ROW_H, text, () -> {
                ArenasNetwork.sendToServer(new ModPackets.SetDungeonToolFileTargetPayload(
                    room.key(), current.ordinal(), hand == InteractionHand.MAIN_HAND));
                onClose();
            }).tooltipWhenCut(true);
            pick.sizing(Sizing.fill(), Sizing.fixed(SPAWNER_ROW_H));
            list.item(pick);
        }
        if (view.rooms().size() > SPAWNER_MAX_VISIBLE) {
            ScrollPanel scroll = new ScrollPanel(100, SPAWNER_ROW_H, list);
            scroll.sizing(Sizing.fill(), Sizing.fixed(visibleListHeight(view.rooms().size())));
            scroll.barWidth(4);
            scroll.wheelStep(SPAWNER_ROW_H + SPAWNER_ROW_GAP);
            root.item(scroll);
        } else if (!view.rooms().isEmpty()) {
            root.item(list);
        }
        root.item(new Button(W - 20, SPAWNER_ROW_H, Component.translatable("screen.arenas_ld.dungeon_tool.file.new_room"),
            () -> {
                ArenasNetwork.sendToServer(new ModPackets.SetDungeonToolFileTargetPayload(
                    "+", current.ordinal(), hand == InteractionHand.MAIN_HAND));
                onClose();
            }));
    }


    private Button modeButton(DungeonToolItem.Mode mode, DungeonToolItem.Mode current) {
        Component label = mode == current
            ? Component.literal("▶ ").append(mode.getName())
            : mode.getName();
        return new Button(W - 20, 18, label, () -> {
            ArenasNetwork.sendToServer(new ModPackets.SetDungeonToolModePayload(
                mode.ordinal(), hand == InteractionHand.MAIN_HAND));
            onClose();
        }).tooltipWhenCut(true);
    }

    // ---- Room spawner list ----

    private void buildSpawnerSection(Flex root) {
        List<BlockPos> spawners = roomSpawners(hand);
        if (spawners == null) {
            return;
        }
        root.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.dungeon_tool.section.spawners")));
        root.item(roomRow());

        Flex list = Flex.column().gap(SPAWNER_ROW_GAP);
        list.sizing(Sizing.fill(), Sizing.content());
        if (spawners.isEmpty()) {
            Flex emptyRow = Flex.row().alignItems(Align.CENTER);
            emptyRow.sizing(Sizing.fill(), Sizing.fixed(SPAWNER_ROW_H));
            emptyRow.item(ArenasUi.text(Component.translatable("screen.arenas_ld.dungeon_tool.no_spawners"), ArenasUi.INK_DIM));
            list.item(emptyRow);
        } else {
            BlockPos selected = currentData(hand).spawnerPos().orElse(null);
            for (BlockPos pos : spawners) {
                list.item(spawnerRow(pos, pos.equals(selected)));
            }
        }

        if (spawners.size() > SPAWNER_MAX_VISIBLE) {
            ScrollPanel scroll = new ScrollPanel(100, SPAWNER_ROW_H, list);
            scroll.sizing(Sizing.fill(), Sizing.fixed(visibleListHeight(spawners.size())));
            scroll.barWidth(4);
            scroll.wheelStep(SPAWNER_ROW_H + SPAWNER_ROW_GAP);
            root.item(scroll);
        } else {
            root.item(list);
        }
    }

    private Flex spawnerRow(BlockPos pos, boolean selected) {
        Flex row = Flex.row().gap(SPAWNER_ROW_GAP).alignItems(Align.CENTER);
        row.sizing(Sizing.fill(), Sizing.fixed(SPAWNER_ROW_H));

        Component label = spawnerLabel(pos);
        if (selected) {
            label = Component.literal("▶ ").append(label);
        }
        Button pick = new Button(W - 20 - 21, SPAWNER_ROW_H, label, () -> {
            ArenasNetwork.sendToServer(new ModPackets.SetDungeonToolSpawnerPayload(
                pos, hand == InteractionHand.MAIN_HAND));
            onClose();
        });
        pick.sizing(Sizing.expand(), Sizing.fixed(SPAWNER_ROW_H));
        row.item(pick);

        row.item(countBadge(pos));

        // Opens the spawner's own settings screen, as if the block were right-clicked.
        row.item(new Button(18, SPAWNER_ROW_H, Component.literal("⚙"), () -> {
            ArenasNetwork.sendToServer(new ModPackets.OpenBlockMenuPayload(pos));
            onClose();
        }));
        return row;
    }

    /**
     * The selected room itself (4.48.0): its name, and a gear button that opens the room's screen from here, so the
     * room's name, objective and rewards are edited without walking back to its controller.
     */
    private Flex roomRow() {
        Flex row = Flex.row().gap(SPAWNER_ROW_GAP).alignItems(Align.CENTER);
        row.sizing(Sizing.fill(), Sizing.fixed(SPAWNER_ROW_H));
        BlockPos roomPos = currentData(hand).sourcePos().orElse(BlockPos.ZERO);
        var mc = Minecraft.getInstance();
        RoomControllerBlockEntity room = mc.level == null ? null : DungeonToolItem.sourceRoom(mc.level, currentData(hand));
        String name = room == null ? "" : room.getRoomName();
        Component label = Component.translatable("screen.arenas_ld.dungeon_tool.room",
            name == null || name.isBlank() ? roomPos.toShortString() : name);
        var text = ArenasUi.label(100, label, ArenasUi.INK);
        text.sizing(Sizing.expand(), Sizing.content());
        row.item(text);
        Button gear = new Button(18, SPAWNER_ROW_H, Component.literal("⚙"), () -> {
            ArenasNetwork.sendToServer(new ModPackets.OpenBlockMenuPayload(roomPos));
            onClose();
        });
        gear.tooltip(Component.translatable("screen.arenas_ld.dungeon_tool.room_settings"));
        row.item(gear);
        return row;
    }

    /** How many spawn positions the spawner has placed; dim zero, "?" for an unloaded chunk. */
    private static Flex countBadge(BlockPos pos) {
        int count = spawnPositionCount(pos);
        Flex badge = Flex.row().alignItems(Align.CENTER).justify(net.ledok.vectorlib.client.canvas.layout.Justify.CENTER);
        badge.sizing(Sizing.fixed(20), Sizing.fixed(SPAWNER_ROW_H));
        badge.backgroundFill(ArenasUi.PANEL_2, ArenasUi.HAIRLINE, 1);
        String text = count < 0 ? "?" : String.valueOf(count);
        badge.item(ArenasUi.text(Component.literal(text), count > 0 ? ArenasUi.INK : ArenasUi.INK_DIM));
        return badge;
    }

    /** -1 when the spawner's chunk is not loaded client-side. */
    private static int spawnPositionCount(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        BlockEntity be = level == null ? null : level.getBlockEntity(pos);
        if (be instanceof MobSpawnerBlockEntity spawner) {
            return spawner.getEntityDefinition().spawnOffsets().size();
        }
        if (be instanceof DungeonBossSpawnerBlockEntity dbs) {
            return dbs.getEntityDefinition().spawnOffsets().size();
        }
        return -1;
    }

    private static Component spawnerLabel(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        BlockEntity be = level == null ? null : level.getBlockEntity(pos);
        if (be instanceof MobSpawnerBlockEntity spawner && !spawner.getSpawnerName().isEmpty()) {
            return Component.literal(spawner.getSpawnerName());
        }
        if (be instanceof DungeonBossSpawnerBlockEntity) {
            return Component.translatable("screen.arenas_ld.dungeon_tool.boss_spawner", pos.toShortString());
        }
        return Component.literal(pos.toShortString());
    }

    /** The linked spawners of the tool's selected room, or null when the source isn't a room here. */
    @Nullable
    private static List<BlockPos> roomSpawners(InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return null;
        }
        RoomControllerBlockEntity room = DungeonToolItem.sourceRoom(mc.level, currentData(hand));
        return room == null ? null : room.getSpawnerPositions();
    }

    private static float visibleListHeight(int spawnerCount) {
        int rows = Math.max(1, Math.min(spawnerCount, SPAWNER_MAX_VISIBLE));
        return rows * SPAWNER_ROW_H + (rows - 1) * SPAWNER_ROW_GAP;
    }

    /** The canvas is fixed at construction, so the spawner section's height is decided up front. */
    private static float computeHeight(InteractionHand hand) {
        float height = H;
        List<BlockPos> spawners = roomSpawners(hand);
        if (spawners != null) {
            // gap + section header (one text line) + gap + the room row + gap + the list itself.
            height += 5 + 10 + 5 + SPAWNER_ROW_H + 5 + visibleListHeight(spawners.size());
        }
        var view = fileView(hand);
        if (view != null) {
            // gap + header + gap + actions + (gap + room list) + gap + new-room button.
            height += 5 + 10 + 5 + SPAWNER_ROW_H + 5 + SPAWNER_ROW_H;
            if (!view.rooms().isEmpty()) {
                height += 5 + visibleListHeight(view.rooms().size());
            }
        }
        return height;
    }

    private static DungeonToolDataComponent currentData(InteractionHand hand) {
        var player = Minecraft.getInstance().player;
        if (player == null) {
            return DungeonToolDataComponent.DEFAULT;
        }
        ItemStack stack = player.getItemInHand(hand);
        if (!(stack.getItem() instanceof DungeonToolItem)) {
            return DungeonToolDataComponent.DEFAULT;
        }
        return stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
    }
}
