package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.setup.PasteOption;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.screen.ArenasUi;
import net.ledok.vectorlib.client.canvas.TextNode;
import net.ledok.vectorlib.client.canvas.VectorCanvas;
import net.ledok.vectorlib.client.canvas.layout.Align;
import net.ledok.vectorlib.client.canvas.layout.Flex;
import net.ledok.vectorlib.client.canvas.layout.Insets;
import net.ledok.vectorlib.client.canvas.layout.Sizing;
import net.ledok.vectorlib.client.canvas.widget.Button;
import net.ledok.vectorlib.client.canvas.widget.Modal;
import net.ledok.vectorlib.client.canvas.widget.ScrollPanel;
import net.ledok.vectorlib.client.canvas.widget.Toast;
import net.ledok.vectorlib.client.canvas.widget.Toggle;
import net.ledok.vectorlib.client.presentation.CanvasHandledScreen;
import net.ledok.vectorlib.client.presentation.CanvasScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Client side of room/spawner copy/paste with undo (4.48.0): the Copy, Paste… and Undo buttons the Instance Overview,
 * the Room Controller screen and the Mob Spawner screen share, and the paste dialog. The clipboard itself is on the
 * server; this keeps only the summary it sends ({@link SetupPayloads.State}) for tooltips.
 *
 * <p>Paste… asks the server for a preview; the dialog shows what would change and the parts to paste. Ticking a part
 * asks for a new preview; Paste sends only the preview's token, so the server writes exactly what was shown.
 */
public final class SetupClipboard {
    private static final int W = 380;
    /** How long Paste waits for a re-preview before it may apply the one shown (a lost answer never locks it). */
    private static final long WAIT_MS = 3000;

    private static SetupPayloads.State state = SetupPayloads.State.NONE;
    private static @Nullable Dialog dialog;

    private SetupClipboard() {
    }

    /**
     * The clipboard summary, with the result of the action that sent it: shown as a toast on an open canvas screen
     * (the server also puts it on the action bar or in chat, which only show with no screen open). A refusal while
     * the paste dialog waits for a new preview ends the wait.
     */
    public static void onState(SetupPayloads.State payload) {
        state = payload;
        if (!payload.hasNotice()) {
            return;
        }
        if (dialog != null && dialog.open && dialog.outstanding > 0) {
            dialog.refused();
        }
        notice(payload.notice(), payload.warn());
    }

    /** A toast on the open canvas screen, if any. */
    private static void notice(Component message, boolean warn) {
        VectorCanvas canvas = canvasOf(Minecraft.getInstance().screen);
        if (canvas != null) {
            Toast.text(canvas, message, warn ? ArenasUi.WARN : ArenasUi.GOOD);
        }
    }

    public static void clear() {
        state = SetupPayloads.State.NONE;
        dialog = null;
    }

    // ---- buttons ----

    /** Copies the room or spawner at {@code pos} (in {@code dimension}) to the server-side clipboard. */
    public static Button copyButton(Component label, ResourceKey<Level> dimension, BlockPos pos) {
        Button button = ArenasUi.button(label, () -> ArenasNetwork.sendToServer(new SetupPayloads.Copy(dimension, pos.immutable())));
        button.tooltip(() -> List.of(Component.translatable("screen.arenas_ld.setup.copy.hint"), clipLine()));
        return button;
    }

    /**
     * Opens the paste dialog for the block at {@code target} (a preview is asked for first). {@code fits}: the
     * clipboard kind the target takes ({@link SetupPayloads.State#ROOM} or {@link SetupPayloads.State#SPAWNER}); with
     * an empty clipboard or the other kind the click only explains why, without asking the server.
     */
    public static Button pasteButton(Component label, BlockPos target, int fits) {
        Button button = ArenasUi.button(label, () -> {
            Component why = refusal(fits);
            if (why != null) {
                notice(why, true);
                return;
            }
            ArenasNetwork.sendToServer(new SetupPayloads.Preview(target.immutable(), -1));
        });
        button.tooltip(() -> {
            Component why = refusal(fits);
            return why == null
                ? List.of(Component.translatable("screen.arenas_ld.setup.paste.hint"), clipLine())
                : List.of(Component.translatable("screen.arenas_ld.setup.paste.hint"), clipLine(), why);
        });
        return button;
    }

    /** Why the clipboard can't go onto a target that takes {@code fits}, or null when it can. */
    private static @Nullable Component refusal(int fits) {
        if (state.kind() == SetupPayloads.State.EMPTY) {
            return Component.translatable("message.arenas_ld.setup.clipboard_empty");
        }
        if (state.kind() != fits) {
            return Component.translatable(state.kind() == SetupPayloads.State.ROOM
                ? "message.arenas_ld.setup.needs_room" : "message.arenas_ld.setup.needs_spawner");
        }
        return null;
    }

    /** Undoes the builder's last paste. */
    public static Button undoButton() {
        Button button = ArenasUi.button(Component.translatable("screen.arenas_ld.setup.undo"), () -> {
            writeSent();
            ArenasNetwork.sendToServer(new SetupPayloads.Undo());
        });
        button.tooltip(() -> state.undoDepth() == 0
            ? List.of(Component.translatable("screen.arenas_ld.setup.undo.none"),
                Component.translatable("screen.arenas_ld.setup.memory_only"))
            : List.of(Component.translatable("screen.arenas_ld.setup.undo.hint", state.undoLabel(), state.undoDepth()),
                Component.translatable("screen.arenas_ld.setup.memory_only")));
        return button;
    }

    /** A paste or undo is on its way: an open overview lets the next push rebuild its detail pane (typed values go). */
    private static void writeSent() {
        if (Minecraft.getInstance().screen instanceof InstanceOverviewScreen overview) {
            overview.setupWriteSent();
        }
    }

    private static Component clipLine() {
        return state.kind() == SetupPayloads.State.EMPTY
            ? Component.translatable("screen.arenas_ld.setup.clipboard_empty")
            : Component.translatable("screen.arenas_ld.setup.clipboard", state.clip());
    }

    // ---- the dialog ----

    /** A preview from the server: shown in the open dialog for the same target, else in a new one on this screen. */
    public static void onPlan(SetupPayloads.Plan plan) {
        VectorCanvas canvas = canvasOf(Minecraft.getInstance().screen);
        if (canvas == null) {
            return;
        }
        if (dialog != null && dialog.open && dialog.canvas == canvas && dialog.target.equals(plan.target())) {
            dialog.answered(plan);
            return;
        }
        if (dialog != null && dialog.open) {
            dialog.modal.close();
        }
        dialog = new Dialog(canvas, plan);
    }

    private static @Nullable VectorCanvas canvasOf(@Nullable Screen screen) {
        if (screen instanceof CanvasScreen canvasScreen) {
            return canvasScreen.canvas();
        }
        if (screen instanceof CanvasHandledScreen<?> handled) {
            return handled.canvas();
        }
        return null;
    }

    private static final class Dialog {
        final VectorCanvas canvas;
        final BlockPos target;
        final Flex panel;
        final Modal modal;
        boolean open = true;
        /** The preview shown. */
        SetupPayloads.Plan plan;
        /** The parts asked for: every tick builds on the last one asked, not on the preview shown. */
        int pendingMask;
        /** New previews asked for and not yet answered (or refused): Paste waits for the last one. */
        int outstanding;
        long sentAt;

        Dialog(VectorCanvas canvas, SetupPayloads.Plan plan) {
            this.canvas = canvas;
            this.target = plan.target();
            this.plan = plan;
            panel = Flex.column().gap(4).padding(Insets.of(10));
            panel.sizing(Sizing.fixed(W), Sizing.content());
            panel.backgroundFill(ArenasUi.PANEL, ArenasUi.HAIRLINE_HI, 1);
            show(plan);
            modal = Modal.open(canvas, ArenasUi.fitDialog(panel));
            modal.onClose(() -> open = false);
        }

        /** A preview arrived: shown only when it answers the last request (older ones are already replaced). */
        void answered(SetupPayloads.Plan plan) {
            if (outstanding > 0) {
                outstanding--;
            }
            if (outstanding == 0) {
                show(plan);
            }
        }

        /** The server refused a re-preview (not loaded, clipboard changed…): back to the preview still valid. */
        void refused() {
            outstanding = 0;
            show(plan);
        }

        private boolean waiting() {
            return outstanding > 0 && System.currentTimeMillis() - sentAt < WAIT_MS;
        }

        void show(SetupPayloads.Plan plan) {
            this.plan = plan;
            outstanding = 0;
            pendingMask = plan.mask();
            panel.clear();
            panel.item(TextNode.of(plan.title()).color(ArenasUi.INK).shadow(false).maxWidth(W - 20));
            if (!plan.note().getString().isEmpty()) {
                panel.item(TextNode.of(plan.note()).color(ArenasUi.WARN).shadow(false).maxWidth(W - 20));
            }

            panel.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.setup.parts")));
            for (PasteOption option : PasteOption.values()) {
                if (!option.in(plan.allowed())) {
                    continue;
                }
                Toggle toggle = new Toggle(W - 20, Component.translatable("screen.arenas_ld.setup.option." + option.id()),
                    option.in(plan.mask()), on -> {
                        pendingMask = on ? pendingMask | option.bit() : pendingMask & ~option.bit();
                        outstanding++;
                        sentAt = System.currentTimeMillis();
                        ArenasNetwork.sendToServer(new SetupPayloads.Preview(plan.target(), pendingMask));
                    });
                toggle.tooltip(Component.translatable("screen.arenas_ld.setup.option." + option.id() + ".hint"));
                panel.item(toggle);
            }
            if (plan.room() && !plan.sameLayout()) {
                panel.item(TextNode.of(Component.translatable("screen.arenas_ld.setup.positions_off"))
                    .color(ArenasUi.INK_DIM).shadow(false).maxWidth(W - 20));
            }

            panel.item(ArenasUi.sectionHeader(Component.translatable("screen.arenas_ld.setup.changes", plan.changes())));
            Flex lines = Flex.column().gap(2).padding(Insets.of(2));
            lines.sizing(Sizing.fill(), Sizing.content());
            for (Component line : plan.lines()) {
                lines.item(TextNode.of(line).color(ArenasUi.INK_MID).shadow(false).maxWidth(W - 34));
            }
            ScrollPanel scroll = new ScrollPanel(100, 100, lines);
            scroll.sizing(Sizing.fill(), Sizing.fixed(Math.min(130, 8 + 12 * Math.max(1, estimatedRows(plan.lines())))));
            scroll.barWidth(4);
            scroll.wheelStep(12);
            panel.item(scroll);

            panel.item(TextNode.of(Component.translatable("screen.arenas_ld.setup.memory_only"))
                .color(ArenasUi.INK_DIM).shadow(false).maxWidth(W - 20));

            Flex footer = Flex.row().gap(6).alignItems(Align.CENTER);
            footer.sizing(Sizing.fill(), Sizing.content());
            footer.spacer();
            Button paste = ArenasUi.button(Component.translatable("screen.arenas_ld.setup.apply"), 90, 18, () -> {
                if (waiting()) {
                    return;
                }
                writeSent();
                ArenasNetwork.sendToServer(new SetupPayloads.Apply(plan.token()));
                modal.close();
            });
            paste.enabled(plan.changes() > 0);
            footer.item(paste);
            footer.item(ArenasUi.button(Component.translatable("screen.arenas_ld.setup.cancel"), 90, 18, () -> modal.close()));
            panel.item(footer);
        }

        private static int estimatedRows(List<Component> lines) {
            int rows = 0;
            for (Component line : lines) {
                rows += 1 + line.getString().length() / 60;
            }
            return rows;
        }
    }

    /** For tests and the screens: the last clipboard summary. */
    public static SetupPayloads.State state() {
        return state;
    }
}
