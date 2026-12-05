package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.setup.BulkOp;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.RoomInfo;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.SpawnerInfo;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.screen.ArenasUi;
import net.ledok.arenas_ld.screen.IdSuggestionDropdown;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Dropdown;
import net.ledok.vectorlib.client.canvas.widget.Label;
import net.ledok.vectorlib.client.canvas.widget.Modal;
import net.ledok.vectorlib.client.canvas.widget.NumberField;
import net.ledok.vectorlib.client.canvas.widget.ScrollPanel;
import net.ledok.vectorlib.client.canvas.widget.TextField;
import net.ledok.vectorlib.client.canvas.widget.Toggle;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The Instance Overview's bulk edit pane (4.48.0): shown in place of the room details while "Bulk edit" is on. The
 * builder ticks rooms in the list (shift-click for a range; All / None / Invert, or by objective or mob id here),
 * picks one operation and its values, and presses Preview. The server answers with a before → after table of absolute
 * values ({@link #onPlan}); Apply sends only the preview's token, and the edit goes on the paste undo stack.
 *
 * <p>The values typed here live in this object, so the overview's rebuilds (server pushes, ticking rooms) keep them.
 * Plain VectorLib widgets only (Toggle rows as checkboxes, Dropdown, NumberField, ScrollPanel, Modal).
 */
public final class BulkEditPanel {
    private static final int TABLE_W = 560;

    /** What the screen gives the pane: its data, the ticked rooms, and hooks back into it. */
    interface Host {
        Data data();

        Set<BlockPos> checked();

        /** The tick set changed: rebuild the screen (never from inside the click). */
        void selectionChanged();

        /** A value was typed: server pushes leave the pane alone until the next rebuild. */
        void typing();

        boolean canEdit();
    }

    // ---- what the builder picked (kept across rebuilds) ----
    private int op = BulkOp.OBJECTIVE;
    private int fields;
    private RoomObjectiveConfig.Type type = RoomObjectiveConfig.Type.SURVIVE;
    private long survive = 60;
    private long interval = 15;
    private String protectMob = "minecraft:villager";
    private long entry = RoomObjectiveConfig.DEFAULT_ENTRY_PERCENT;
    private long mobCap = 40;
    private boolean autoStart = true;
    private String fromMob = "";
    private String toMob = "";
    private long percent = 150;
    private boolean capAtPositions;
    private boolean setWave;
    private long waveValue = 1;
    private String filterMob = "";
    private long filterWave;
    private RoomObjectiveConfig.Type pickType = RoomObjectiveConfig.Type.SURVIVE;
    private String pickMob = "";

    private final Host host;
    private final IdSuggestionDropdown.Group dropdowns = new IdSuggestionDropdown.Group();

    BulkEditPanel(Host host) {
        this.host = host;
    }

    // ---- the pane ----

    void build(Flex content) {
        Data data = host.data();
        Set<BlockPos> checked = host.checked();
        boolean edit = host.canEdit();

        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.bulk.title")));
        content.item(ArenasUi.label(300, Component.translatable("screen.arenas_ld.bulk.intro"), ArenasUi.INK_MID));

        // Selection.
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.bulk.selection", checked.size(),
            data.rooms().size())));
        Flex tick = row();
        tick.item(ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.all"), () -> select(r -> true, false)));
        tick.item(ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.none"), () -> {
            checked.clear();
            host.selectionChanged();
        }));
        tick.item(ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.invert"), () -> {
            for (RoomInfo room : data.rooms()) {
                if (!checked.remove(room.pos())) {
                    checked.add(room.pos());
                }
            }
            host.selectionChanged();
        }));
        content.item(tick);

        Flex byType = row();
        Dropdown<RoomObjectiveConfig.Type> typePick = new Dropdown<>(130, Arrays.asList(RoomObjectiveConfig.Type.values()),
            pickType, BulkEditPanel::typeName, picked -> pickType = picked);
        typePick.sizing(Sizing.fixed(130), Sizing.fixed(18));
        byType.item(typePick);
        Button addType = ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.tick_objective"), () ->
            select(room -> room.loaded() && room.objective().type() == pickType, true));
        addType.tooltip(Component.translatable("screen.arenas_ld.bulk.tick.hint"));
        byType.item(addType);
        content.item(byType);

        Flex byMob = row();
        IdSuggestionDropdown.Field mobPick = IdSuggestionDropdown.textBox(100, pickMob, 256);
        mobPick.hint(Component.translatable("screen.arenas_ld.bulk.mob_id").getString());
        mobPick.sizing(Sizing.expand(), Sizing.fixed(18));
        mobPick.changeListeners.add(text -> pickMob = text);
        byMob.item(mobPick);
        IdSuggestionDropdown mobDrop = new IdSuggestionDropdown(BuiltInRegistries.ENTITY_TYPE, mobPick, dropdowns);
        byMob.item(mobDrop.chevron());
        Button addMob = ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.tick_mob"), () ->
            select(room -> hasMob(room, pickMob), true));
        addMob.tooltip(Component.translatable("screen.arenas_ld.bulk.tick.hint"));
        byMob.item(addMob);
        content.item(byMob);
        content.item(mobDrop.panel());

        // Operation.
        content.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.bulk.operation")));
        Dropdown<Integer> opPick = new Dropdown<>(220, List.of(BulkOp.OBJECTIVE, BulkOp.REPLACE_MOB, BulkOp.SCALE_COUNTS,
            BulkOp.WAVES, BulkOp.PASTE_MOB, BulkOp.REWARD), op,
            id -> Component.translatable("screen.arenas_ld.bulk.op." + BulkOp.IDS.get(id)), picked -> {
                op = picked;
                host.selectionChanged();
            });
        opPick.sizing(Sizing.fixed(220), Sizing.fixed(18));
        content.item(opPick);
        content.item(ArenasUi.label(300, Component.translatable("screen.arenas_ld.bulk.op." + BulkOp.IDS.get(op) + ".hint"),
            ArenasUi.INK_DIM));
        switch (op) {
            case BulkOp.OBJECTIVE -> objectiveFields(content);
            case BulkOp.REPLACE_MOB -> replaceFields(content);
            case BulkOp.SCALE_COUNTS -> scaleFields(content);
            case BulkOp.WAVES -> waveFields(content);
            case BulkOp.PASTE_MOB -> {
                content.item(clipLine(SetupPayloads.State.SPAWNER));
                filterFields(content);
            }
            case BulkOp.REWARD -> content.item(clipLine(SetupPayloads.State.ROOM));
            default -> {
            }
        }

        Flex footer = row();
        footer.spacer();
        Button preview = ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.preview"), () -> {
            List<BlockPos> rooms = new ArrayList<>();
            for (RoomInfo room : data.rooms()) {
                if (checked.contains(room.pos())) {
                    rooms.add(room.pos());
                }
            }
            ArenasNetwork.sendToServer(new SetupPayloads.BulkPreview(data.dbsPos(), List.copyOf(rooms), currentOp()));
        });
        preview.enabled(edit && !checked.isEmpty() && (op != BulkOp.OBJECTIVE || fields != 0));
        preview.tooltip(Component.translatable(checked.isEmpty() ? "screen.arenas_ld.bulk.preview.none"
            : "screen.arenas_ld.bulk.preview.hint"));
        footer.item(preview);
        content.item(footer);
        content.item(ArenasUi.label(300, Component.translatable("screen.arenas_ld.setup.memory_only"), ArenasUi.INK_DIM));
    }

    private void objectiveFields(Flex content) {
        Flex typeRow = row();
        typeRow.item(fieldToggle(BulkOp.F_TYPE, "type"));
        Dropdown<RoomObjectiveConfig.Type> typeField = new Dropdown<>(130,
            Arrays.asList(RoomObjectiveConfig.Type.values()), type, BulkEditPanel::typeName, picked -> {
                type = picked;
                host.typing();
            });
        typeField.sizing(Sizing.fixed(130), Sizing.fixed(18));
        typeRow.item(typeField);
        content.item(typeRow);
        content.item(numberRow(BulkOp.F_SURVIVE, "survive", survive, 1, 3600, v -> survive = v));
        content.item(numberRow(BulkOp.F_INTERVAL, "interval", interval, 5, 600, v -> interval = v));
        Flex protectRow = row();
        protectRow.item(fieldToggle(BulkOp.F_PROTECT_MOB, "protect_mob"));
        TextField protect = ArenasUi.textField(120, protectMob, 256);
        protect.sizing(Sizing.expand(), Sizing.fixed(18));
        protect.onChange(text -> {
            protectMob = text;
            host.typing();
        });
        protectRow.item(protect);
        content.item(protectRow);
        content.item(numberRow(BulkOp.F_ENTRY, "entry", entry, 1, 100, v -> entry = v));
        content.item(numberRow(BulkOp.F_MOB_CAP, "mob_cap", mobCap, 0, RoomObjectiveConfig.MAX_MOB_CAP, v -> mobCap = v));
        Flex autoRow = row();
        autoRow.item(fieldToggle(BulkOp.F_AUTO_START, "auto_start"));
        Toggle autoValue = new Toggle(110, Component.translatable("screen.arenas_ld.bulk.auto_start.value"), autoStart, on -> {
            autoStart = on;
            host.typing();
        });
        autoValue.tooltip(Component.translatable("screen.arenas_ld.room.auto_start.hint"));
        autoValue.sizing(Sizing.fixed(110), Sizing.content());
        autoRow.item(autoValue);
        content.item(autoRow);
    }

    private void replaceFields(Flex content) {
        Flex from = row();
        from.item(caption("screen.arenas_ld.bulk.from"));
        IdSuggestionDropdown.Field fromField = IdSuggestionDropdown.textBox(100, fromMob, 256);
        fromField.sizing(Sizing.expand(), Sizing.fixed(18));
        fromField.changeListeners.add(text -> {
            fromMob = text;
            host.typing();
        });
        from.item(fromField);
        IdSuggestionDropdown fromDrop = new IdSuggestionDropdown(BuiltInRegistries.ENTITY_TYPE, fromField, dropdowns);
        from.item(fromDrop.chevron());
        content.item(from);
        content.item(fromDrop.panel());
        Flex to = row();
        to.item(caption("screen.arenas_ld.bulk.to"));
        IdSuggestionDropdown.Field toField = IdSuggestionDropdown.textBox(100, toMob, 256);
        toField.sizing(Sizing.expand(), Sizing.fixed(18));
        toField.changeListeners.add(text -> {
            toMob = text;
            host.typing();
        });
        to.item(toField);
        IdSuggestionDropdown toDrop = new IdSuggestionDropdown(BuiltInRegistries.ENTITY_TYPE, toField, dropdowns);
        to.item(toDrop.chevron());
        content.item(to);
        content.item(toDrop.panel());
        Flex wave = row();
        number(wave, "screen.arenas_ld.bulk.only_wave", filterWave, 0, EntityDefinition.MAX_WAVE, v -> filterWave = v);
        content.item(wave);
    }

    private void scaleFields(Flex content) {
        Flex factor = row();
        number(factor, "screen.arenas_ld.bulk.percent", percent, BulkOp.MIN_PERCENT, BulkOp.MAX_PERCENT, v -> percent = v);
        content.item(factor);
        Toggle cap = new Toggle(300, Component.translatable("screen.arenas_ld.bulk.cap_positions"), capAtPositions, on -> {
            capAtPositions = on;
            host.typing();
        });
        cap.tooltip(Component.translatable("screen.arenas_ld.bulk.cap_positions.hint"));
        content.item(cap);
        filterFields(content);
    }

    private void waveFields(Flex content) {
        Flex mode = row();
        Dropdown<Boolean> modePick = new Dropdown<>(130, List.of(false, true), setWave,
            set -> Component.translatable(set ? "screen.arenas_ld.bulk.wave_set" : "screen.arenas_ld.bulk.wave_shift"),
            picked -> {
                setWave = picked;
                host.selectionChanged();
            });
        modePick.sizing(Sizing.fixed(130), Sizing.fixed(18));
        mode.item(modePick);
        int max = EntityDefinition.MAX_WAVE;
        number(mode, "screen.arenas_ld.bulk.value", setWave ? Math.max(1, waveValue) : waveValue, setWave ? 1 : -max, max,
            v -> waveValue = v);
        content.item(mode);
        filterFields(content);
    }

    /** "Only spawners of mob … in wave …" (blank / 0 = any). */
    private void filterFields(Flex content) {
        Flex filter = row();
        filter.item(caption("screen.arenas_ld.bulk.only_mob"));
        IdSuggestionDropdown.Field mob = IdSuggestionDropdown.textBox(100, filterMob, 256);
        mob.hint(Component.translatable("screen.arenas_ld.bulk.any_mob").getString());
        mob.sizing(Sizing.expand(), Sizing.fixed(18));
        mob.changeListeners.add(text -> {
            filterMob = text;
            host.typing();
        });
        filter.item(mob);
        IdSuggestionDropdown drop = new IdSuggestionDropdown(BuiltInRegistries.ENTITY_TYPE, mob, dropdowns);
        filter.item(drop.chevron());
        number(filter, "screen.arenas_ld.bulk.only_wave", filterWave, 0, EntityDefinition.MAX_WAVE, v -> filterWave = v);
        content.item(filter);
        content.item(drop.panel());
    }

    private BulkOp currentOp() {
        BulkOp.SpawnerFilter filter = new BulkOp.SpawnerFilter(filterMob.trim(), (int) filterWave);
        return switch (op) {
            case BulkOp.REPLACE_MOB -> new BulkOp.ReplaceMob(fromMob.trim(), toMob.trim(), (int) filterWave);
            case BulkOp.SCALE_COUNTS -> new BulkOp.ScaleCounts((int) percent, filter, capAtPositions);
            case BulkOp.WAVES -> new BulkOp.Waves(setWave, (int) waveValue, filter);
            case BulkOp.PASTE_MOB -> new BulkOp.PasteMob(filter);
            case BulkOp.REWARD -> new BulkOp.SetReward();
            default -> new BulkOp.SetObjective(fields, new RoomObjectiveConfig(type, (int) survive, (int) interval,
                protectMob.trim(), true, Optional.empty(), List.of(), (int) entry, Optional.empty(), Optional.empty(),
                (int) mobCap, autoStart));
        };
    }

    // ---- selection helpers ----

    /** Ticks every room that passes {@code test}; {@code add}: keep the rooms already ticked. */
    private void select(java.util.function.Predicate<RoomInfo> test, boolean add) {
        Set<BlockPos> checked = host.checked();
        if (!add) {
            checked.clear();
        }
        for (RoomInfo room : host.data().rooms()) {
            if (test.test(room)) {
                checked.add(room.pos());
            }
        }
        host.selectionChanged();
    }

    private static boolean hasMob(RoomInfo room, String mob) {
        if (mob.isBlank()) {
            return false;
        }
        for (SpawnerInfo spawner : room.spawners()) {
            if (spawner.loaded() && sameMob(mob, spawner.mobId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameMob(String a, String b) {
        ResourceLocation x = ResourceLocation.tryParse(a.trim().toLowerCase(Locale.ROOT));
        ResourceLocation y = ResourceLocation.tryParse(b.trim().toLowerCase(Locale.ROOT));
        return x != null ? x.equals(y) : a.trim().equalsIgnoreCase(b.trim());
    }

    // ---- pieces ----

    private Toggle fieldToggle(int bit, String field) {
        Toggle toggle = new Toggle(110, Component.translatable("screen.arenas_ld.bulk.field." + field), (fields & bit) != 0,
            on -> {
                fields = on ? fields | bit : fields & ~bit;
                host.selectionChanged();
            });
        toggle.tooltip(Component.translatable("screen.arenas_ld.bulk.field_toggle.hint"));
        toggle.sizing(Sizing.fixed(110), Sizing.content());
        return toggle;
    }

    private Flex numberRow(int bit, String field, long value, long min, long max, java.util.function.LongConsumer set) {
        Flex row = row();
        row.item(fieldToggle(bit, field));
        NumberField number = new NumberField(56, Math.clamp(value, min, max), v -> {
            set.accept(v);
            host.typing();
        });
        number.range(min, max);
        number.sizing(Sizing.fixed(56), Sizing.fixed(18));
        number.wheelNeedsFocus(true);
        row.item(number);
        return row;
    }

    private void number(Flex row, String labelKey, long value, long min, long max, java.util.function.LongConsumer set) {
        row.item(caption(labelKey));
        NumberField number = new NumberField(50, Math.clamp(value, min, max), v -> {
            set.accept(v);
            host.typing();
        });
        number.range(min, max);
        number.sizing(Sizing.fixed(50), Sizing.fixed(18));
        number.wheelNeedsFocus(true);
        row.item(number);
    }

    private static Label caption(String key) {
        Label label = ArenasUi.label(60, Component.translatable(key), ArenasUi.INK_MID);
        label.sizing(Sizing.content(), Sizing.content());
        return label;
    }

    private static Label clipLine(int needs) {
        SetupPayloads.State state = SetupClipboard.state();
        boolean fits = state.kind() == needs;
        Component text = state.kind() == SetupPayloads.State.EMPTY
            ? Component.translatable("screen.arenas_ld.setup.clipboard_empty")
            : Component.translatable("screen.arenas_ld.setup.clipboard", state.clip());
        Label label = ArenasUi.label(300, text, fits ? ArenasUi.GOOD : ArenasUi.WARN);
        if (!fits) {
            label.tooltip(Component.translatable(needs == SetupPayloads.State.ROOM
                ? "message.arenas_ld.bulk.need_room_clip" : "message.arenas_ld.bulk.need_spawner_clip"));
        }
        return label;
    }

    private static Flex row() {
        Flex row = Flex.row().gap(3).alignItems(Align.CENTER);
        row.sizing(Sizing.fill(), Sizing.content());
        return row;
    }

    private static Component typeName(RoomObjectiveConfig.Type type) {
        return Component.translatable("screen.arenas_ld.overview.objective." + type.getSerializedName());
    }

    // ---- the preview dialog ----

    private static @Nullable Modal dialog;

    /** A bulk preview from the server: replaces an open one, on the open canvas screen. */
    public static void onPlan(SetupPayloads.BulkPlan plan) {
        if (!(Minecraft.getInstance().screen instanceof CanvasScreen screen)) {
            return;
        }
        if (dialog != null) {
            dialog.close();
        }
        VectorCanvas canvas = screen.canvas();
        Flex panel = Flex.column().gap(4).padding(Insets.of(10));
        panel.sizing(Sizing.fixed(TABLE_W), Sizing.content());
        panel.backgroundFill(ArenasUi.PANEL, ArenasUi.HAIRLINE_HI, 1);
        panel.item(TextNode.of(plan.title()).color(ArenasUi.INK).shadow(false).maxWidth(TABLE_W - 20));
        for (Component note : plan.notes()) {
            panel.item(TextNode.of(note).color(ArenasUi.WARN).shadow(false).maxWidth(TABLE_W - 20));
        }
        panel.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.bulk.changes", plan.rooms(),
            plan.spawners(), plan.totalRows())));

        Flex table = Flex.column().gap(1).padding(Insets.of(2));
        table.sizing(Sizing.fill(), Sizing.content());
        table.item(tableRow(Component.translatable("screen.arenas_ld.bulk.col.room"),
            Component.translatable("screen.arenas_ld.bulk.col.block"), Component.translatable("screen.arenas_ld.bulk.col.field"),
            Component.translatable("screen.arenas_ld.bulk.col.before"), Component.translatable("screen.arenas_ld.bulk.col.after"),
            true, false));
        boolean alt = false;
        for (SetupPayloads.BulkRow row : plan.rows()) {
            table.item(tableRow(row.room(), row.block(), row.field(), row.before(), row.after(), false, alt));
            alt = !alt;
        }
        if (plan.totalRows() > plan.rows().size()) {
            table.item(ArenasUi.label(TABLE_W - 40, Component.translatable("message.arenas_ld.instance.more_problems",
                plan.totalRows() - plan.rows().size()), ArenasUi.INK_DIM));
        }
        ScrollPanel scroll = new ScrollPanel(100, 100, table);
        scroll.sizing(Sizing.fill(), Sizing.fixed(Math.min(200, 16 + 13 * Math.max(1, plan.rows().size() + 1))));
        scroll.barWidth(4);
        scroll.wheelStep(13);
        panel.item(scroll);
        panel.item(TextNode.of(Component.translatable("screen.arenas_ld.bulk.compound_note"))
            .color(ArenasUi.INK_DIM).shadow(false).maxWidth(TABLE_W - 20));

        Flex footer = Flex.row().gap(6).alignItems(Align.CENTER);
        footer.sizing(Sizing.fill(), Sizing.content());
        footer.spacer();
        Modal[] modal = new Modal[1];
        Button apply = ArenasUi.button(Component.translatable("screen.arenas_ld.bulk.apply"), 90, 18, () -> {
            if (Minecraft.getInstance().screen instanceof InstanceOverviewScreen overview) {
                overview.setupWriteSent();
            }
            ArenasNetwork.sendToServer(new SetupPayloads.BulkApply(plan.token()));
            modal[0].close();
        });
        apply.enabled(plan.changes() > 0);
        footer.item(apply);
        footer.item(ArenasUi.button(Component.translatable("screen.arenas_ld.setup.cancel"), 90, 18, () -> modal[0].close()));
        panel.item(footer);
        modal[0] = Modal.open(canvas, ArenasUi.fitDialog(panel));
        Modal opened = modal[0];
        dialog = opened;
        opened.onClose(() -> {
            if (dialog == opened) {
                dialog = null;
            }
        });
    }

    private static Flex tableRow(Component room, Component block, Component field, Component before, Component after,
                                 boolean head, boolean alt) {
        Flex row = Flex.row().gap(4).alignItems(Align.CENTER).padding(Insets.of(1, 2, 1, 2));
        row.sizing(Sizing.fill(), Sizing.fixed(12));
        if (!head) {
            row.backgroundFill(alt ? ArenasUi.ROW_BG_ALT : ArenasUi.ROW_BG);
        }
        int dim = head ? ArenasUi.INK_DIM : ArenasUi.INK_MID;
        row.item(cell(110, room, dim));
        row.item(cell(130, block, dim));
        row.item(cell(80, field, head ? ArenasUi.INK_DIM : ArenasUi.INK));
        row.item(cell(100, before, head ? ArenasUi.INK_DIM : ArenasUi.WARN));
        row.item(cell(100, after, head ? ArenasUi.INK_DIM : ArenasUi.GOOD));
        return row;
    }

    private static Label cell(float width, Component text, int color) {
        Label label = ArenasUi.label(width, text, color);
        label.sizing(Sizing.fixed(width), Sizing.content());
        return label;
    }

    public static void clear() {
        dialog = null;
    }
}
