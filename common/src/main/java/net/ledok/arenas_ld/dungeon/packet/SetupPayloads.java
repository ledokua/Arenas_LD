package net.ledok.arenas_ld.dungeon.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

/**
 * Room and spawner copy/paste with undo (4.48.0). The clipboard, the previewed plans and the undo stack live on the
 * server; every C2S packet is checked there for permission level 2.
 *
 * <ul>
 *   <li>{@link Copy} (C2S): copy the room or spawner at a position (loaded chunks only) to the sender's clipboard.</li>
 *   <li>{@link Preview} (C2S): plan pasting the clipboard onto a target with an option mask (-1 = defaults).</li>
 *   <li>{@link Plan} (S2C): the preview: what would change, the options, and the token Apply must carry.</li>
 *   <li>{@link Apply} (C2S): write the previewed plan (by token only).</li>
 *   <li>{@link Undo} (C2S): put back what the sender's last paste replaced.</li>
 *   <li>{@link State} (S2C): the clipboard summary and undo depth, for the screens' buttons and tooltips, plus the
 *       result notice of the action that sent it.</li>
 *   <li>{@link BulkPreview} (C2S): plan one {@code BulkOp} across rooms ticked in the Instance Overview.</li>
 *   <li>{@link BulkPlan} (S2C): the bulk preview: a before → after table with absolute values, and its token.</li>
 *   <li>{@link BulkApply} (C2S): write the previewed bulk edit (by token only); it goes on the same undo stack.</li>
 * </ul>
 */
public final class SetupPayloads {
    private SetupPayloads() {
    }

    /** Most preview lines decoded (the server sends at most about 40). */
    private static final int MAX_LINES = 64;

    public record Copy(ResourceKey<Level> dimension, BlockPos pos) implements CustomPacketPayload {
        public static final Type<Copy> TYPE = typeOf("setup_copy");
        public static final StreamCodec<RegistryFriendlyByteBuf, Copy> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION), Copy::dimension,
            BlockPos.STREAM_CODEC, Copy::pos,
            Copy::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Preview(BlockPos target, int mask) implements CustomPacketPayload {
        public static final Type<Preview> TYPE = typeOf("setup_preview");
        public static final StreamCodec<RegistryFriendlyByteBuf, Preview> STREAM_CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, Preview::target,
            ByteBufCodecs.INT, Preview::mask,
            Preview::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Apply(long token) implements CustomPacketPayload {
        public static final Type<Apply> TYPE = typeOf("setup_apply");
        public static final StreamCodec<RegistryFriendlyByteBuf, Apply> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, Apply::token,
            Apply::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Undo() implements CustomPacketPayload {
        public static final Type<Undo> TYPE = typeOf("setup_undo");
        public static final StreamCodec<RegistryFriendlyByteBuf, Undo> STREAM_CODEC = StreamCodec.unit(new Undo());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * A paste preview. {@code room}: a room paste (else a spawner paste); {@code allowed}/{@code mask}: the
     * {@code PasteOption} bits the target allows and the ones chosen; {@code sameLayout}: the target room has the
     * copied room's layout (positions can be pasted); {@code changes}: blocks that would change; {@code note}: why a
     * fresh preview was sent instead of applying (empty when none).
     */
    public record Plan(long token, BlockPos target, boolean room, Component title, int allowed, int mask,
                       boolean sameLayout, List<Component> lines, int changes, Component note) implements CustomPacketPayload {
        public static final Type<Plan> TYPE = typeOf("setup_plan");
        public static final StreamCodec<RegistryFriendlyByteBuf, Plan> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarLong(p.token());
                buf.writeBlockPos(p.target());
                buf.writeBoolean(p.room());
                ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.title());
                buf.writeVarInt(p.allowed());
                buf.writeVarInt(p.mask());
                buf.writeBoolean(p.sameLayout());
                int count = Math.min(p.lines().size(), MAX_LINES);
                buf.writeVarInt(count);
                for (int i = 0; i < count; i++) {
                    ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.lines().get(i));
                }
                buf.writeVarInt(p.changes());
                ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.note());
            },
            buf -> {
                long token = buf.readVarLong();
                BlockPos target = buf.readBlockPos();
                boolean room = buf.readBoolean();
                Component title = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
                int allowed = buf.readVarInt();
                int mask = buf.readVarInt();
                boolean sameLayout = buf.readBoolean();
                int count = ByteBufCodecs.readCount(buf, MAX_LINES);
                List<Component> lines = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    lines.add(ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
                }
                return new Plan(token, target, room, title, allowed, mask, sameLayout, List.copyOf(lines),
                    buf.readVarInt(), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
            });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * {@code kind}: {@link #EMPTY}, {@link #ROOM} or {@link #SPAWNER}; {@code undoLabel}: what the next undo restores;
     * {@code notice}: the result of the action that sent this (copied, pasted, undone, or why it was refused), shown as
     * a toast on an open screen (the action bar and chat are drawn under it); empty when none. {@code warn}: the notice
     * is a refusal or warning.
     */
    public record State(int kind, Component clip, int undoDepth, Component undoLabel, Component notice, boolean warn)
            implements CustomPacketPayload {
        public static final int EMPTY = 0;
        public static final int ROOM = 1;
        public static final int SPAWNER = 2;
        public static final State NONE = new State(EMPTY, Component.empty(), 0, Component.empty(), Component.empty(), false);

        public static final Type<State> TYPE = typeOf("setup_state");
        public static final StreamCodec<RegistryFriendlyByteBuf, State> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, State::kind,
            ComponentSerialization.TRUSTED_STREAM_CODEC, State::clip,
            ByteBufCodecs.VAR_INT, State::undoDepth,
            ComponentSerialization.TRUSTED_STREAM_CODEC, State::undoLabel,
            ComponentSerialization.TRUSTED_STREAM_CODEC, State::notice,
            ByteBufCodecs.BOOL, State::warn,
            State::new);

        /** Whether this carries a notice to show. */
        public boolean hasNotice() {
            return !notice.getString().isEmpty();
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ---- bulk edits (4.48.0) ----

    /** Most rooms one bulk edit may name (the overview sends at most an instance's rooms). */
    public static final int MAX_BULK_ROOMS = 512;
    /** Most table rows a bulk preview carries (the rest are counted in {@link BulkPlan#totalRows}). */
    public static final int MAX_BULK_ROWS = 400;
    private static final int MAX_NOTES = 16;

    /** Plan {@code op} on {@code rooms} (positions of rooms of the boss spawner at {@code dbsPos}, sender's dimension). */
    public record BulkPreview(BlockPos dbsPos, List<BlockPos> rooms, net.ledok.arenas_ld.dungeon.setup.BulkOp op)
            implements CustomPacketPayload {
        public static final Type<BulkPreview> TYPE = typeOf("setup_bulk_preview");
        public static final StreamCodec<RegistryFriendlyByteBuf, BulkPreview> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.dbsPos());
                int count = Math.min(p.rooms().size(), MAX_BULK_ROOMS);
                buf.writeVarInt(count);
                for (int i = 0; i < count; i++) {
                    buf.writeBlockPos(p.rooms().get(i));
                }
                net.ledok.arenas_ld.dungeon.setup.BulkOp.STREAM_CODEC.encode(buf, p.op());
            },
            buf -> {
                BlockPos dbs = buf.readBlockPos();
                int count = ByteBufCodecs.readCount(buf, MAX_BULK_ROOMS);
                List<BlockPos> rooms = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    rooms.add(buf.readBlockPos());
                }
                return new BulkPreview(dbs, List.copyOf(rooms), net.ledok.arenas_ld.dungeon.setup.BulkOp.STREAM_CODEC.decode(buf));
            });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One line of the bulk preview table: which room and block, which value, before and after (absolute values). */
    public record BulkRow(Component room, Component block, Component field, Component before, Component after) {
        static void write(RegistryFriendlyByteBuf buf, BulkRow r) {
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, r.room());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, r.block());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, r.field());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, r.before());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, r.after());
        }

        static BulkRow read(RegistryFriendlyByteBuf buf) {
            return new BulkRow(ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf),
                ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf),
                ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
        }
    }

    /**
     * A bulk preview. {@code rows}: the first {@link #MAX_BULK_ROWS} changed values of {@code totalRows};
     * {@code rooms}/{@code spawners}: blocks that would change; {@code notes}: skipped rooms or spawners, live rooms,
     * or why a fresh preview was sent instead of applying.
     */
    public record BulkPlan(long token, Component title, List<BulkRow> rows, int totalRows, int rooms, int spawners,
                           List<Component> notes) implements CustomPacketPayload {
        public static final Type<BulkPlan> TYPE = typeOf("setup_bulk_plan");
        public static final StreamCodec<RegistryFriendlyByteBuf, BulkPlan> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarLong(p.token());
                ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.title());
                int count = Math.min(p.rows().size(), MAX_BULK_ROWS);
                buf.writeVarInt(count);
                for (int i = 0; i < count; i++) {
                    BulkRow.write(buf, p.rows().get(i));
                }
                buf.writeVarInt(p.totalRows());
                buf.writeVarInt(p.rooms());
                buf.writeVarInt(p.spawners());
                int notes = Math.min(p.notes().size(), MAX_NOTES);
                buf.writeVarInt(notes);
                for (int i = 0; i < notes; i++) {
                    ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.notes().get(i));
                }
            },
            buf -> {
                long token = buf.readVarLong();
                Component title = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
                int count = ByteBufCodecs.readCount(buf, MAX_BULK_ROWS);
                List<BulkRow> rows = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    rows.add(BulkRow.read(buf));
                }
                int total = buf.readVarInt();
                int rooms = buf.readVarInt();
                int spawners = buf.readVarInt();
                int noteCount = ByteBufCodecs.readCount(buf, MAX_NOTES);
                List<Component> notes = new ArrayList<>(noteCount);
                for (int i = 0; i < noteCount; i++) {
                    notes.add(ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
                }
                return new BulkPlan(token, title, List.copyOf(rows), total, rooms, spawners, List.copyOf(notes));
            });

        /** Blocks that would change. */
        public int changes() {
            return rooms + spawners;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record BulkApply(long token) implements CustomPacketPayload {
        public static final Type<BulkApply> TYPE = typeOf("setup_bulk_apply");
        public static final StreamCodec<RegistryFriendlyByteBuf, BulkApply> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, BulkApply::token,
            BulkApply::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, path));
    }
}
