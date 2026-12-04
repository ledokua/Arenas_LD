package net.ledok.arenas_ld.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.util.AttributeData;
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
import java.util.Optional;

/**
 * The Instance Overview's packets (4.48.0): one screen that lists a dungeon instance's rooms with their setup and
 * problems and edits them from anywhere. Every C2S packet is checked on the server for permission level 2.
 *
 * <ul>
 *   <li>{@link Request} (C2S): open or refresh the overview of a Dungeon Boss Spawner; {@code check} also runs the
 *       instance-wide checks (markers, path from Start to Final, entrance), like {@code /arenasld instance check}.</li>
 *   <li>{@link Close} (C2S): the screen closed; the server stops pushing and lets the chunks go after a grace.</li>
 *   <li>{@link Action} (C2S): Select with the Dungeon Tool, Go (teleport), Back, Test this room.</li>
 *   <li>{@link CycleToolSpawner} (C2S): Alt+scroll with the Dungeon Tool picks the selected room's next spawner.</li>
 *   <li>{@link Data} (S2C): the whole overview, sent when it is ready and again (at most a few times a second)
 *       after a change to one of its blocks.</li>
 * </ul>
 */
public final class InstanceOverviewPayloads {
    private InstanceOverviewPayloads() {
    }

    /** Lists are capped on decode so a forged packet can't make the other side allocate without bound. */
    private static final int MAX_ROOMS = 512;
    private static final int MAX_SPAWNERS = 256;
    private static final int MAX_PROBLEMS = 256;
    private static final int MAX_SIBLINGS = 1024;

    private static final StreamCodec<RegistryFriendlyByteBuf, Optional<ResourceKey<Level>>> OPT_DIM =
        ByteBufCodecs.optional(ResourceKey.streamCodec(Registries.DIMENSION)).cast();
    private static final StreamCodec<RegistryFriendlyByteBuf, Optional<BlockPos>> OPT_POS =
        ByteBufCodecs.optional(BlockPos.STREAM_CODEC).cast();

    // ---- C2S ----

    /**
     * Open or refresh the overview of the instance at {@code dbsPos}. {@code dimension} empty = the dimension the
     * dungeon controller that lists this instance gives it (the admin screen's rows), else the sender's own.
     * {@code select} preselects a room.
     */
    public record Request(Optional<ResourceKey<Level>> dimension, BlockPos dbsPos, Optional<BlockPos> select,
                          boolean check) implements CustomPacketPayload {
        public static final Type<Request> TYPE = typeOf("instance_overview_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> STREAM_CODEC = StreamCodec.composite(
            OPT_DIM, Request::dimension,
            BlockPos.STREAM_CODEC, Request::dbsPos,
            OPT_POS, Request::select,
            ByteBufCodecs.BOOL, Request::check,
            Request::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The screen closed. {@code away}: it was replaced by an editor it opened (full room editor, spawner screen,
     * equipment, attributes), so the server keeps the chunks for {@code EditChunkTickets.MAX_IDLE_TICKS} instead of
     * the short close grace; the open editor's menu renews them while it stays open.
     */
    public record Close(boolean away) implements CustomPacketPayload {
        public static final Type<Close> TYPE = typeOf("instance_overview_close");
        public static final StreamCodec<RegistryFriendlyByteBuf, Close> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, Close::away,
            Close::new);

        public Close() {
            this(false);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** What an {@link Action} does. */
    public enum ActionKind {
        /** Make the room the held Dungeon Tool's source ({@code target}: a spawner of it; {@code mode}: a tool mode). */
        SELECT,
        /** Teleport to the room (to the respawn point nearest {@code target} when given), and select it. */
        GO,
        /** Teleport back to where the first Go started. */
        BACK,
        /** Start a solo test run of this room (as {@code /arenasld instance test room}). */
        TEST;

        static ActionKind of(int ordinal) {
            ActionKind[] all = values();
            return ordinal >= 0 && ordinal < all.length ? all[ordinal] : SELECT;
        }
    }

    /** {@code mode} is a Dungeon Tool mode index, or -1 to keep the tool's mode. */
    public record Action(ActionKind kind, ResourceKey<Level> dimension, BlockPos dbsPos, BlockPos room,
                         Optional<BlockPos> target, int mode) implements CustomPacketPayload {
        public static final Type<Action> TYPE = typeOf("instance_overview_action");
        public static final StreamCodec<RegistryFriendlyByteBuf, Action> STREAM_CODEC = StreamCodec.of(
            (buf, a) -> {
                buf.writeVarInt(a.kind().ordinal());
                buf.writeResourceKey(a.dimension());
                buf.writeBlockPos(a.dbsPos());
                buf.writeBlockPos(a.room());
                OPT_POS.encode(buf, a.target());
                buf.writeVarInt(a.mode() + 1);
            },
            buf -> new Action(ActionKind.of(buf.readVarInt()), buf.readResourceKey(Registries.DIMENSION),
                buf.readBlockPos(), buf.readBlockPos(), OPT_POS.decode(buf), buf.readVarInt() - 1));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CycleToolSpawner(boolean forward, boolean mainHand) implements CustomPacketPayload {
        public static final Type<CycleToolSpawner> TYPE = typeOf("cycle_tool_spawner");
        public static final StreamCodec<RegistryFriendlyByteBuf, CycleToolSpawner> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, CycleToolSpawner::forward,
            ByteBufCodecs.BOOL, CycleToolSpawner::mainHand,
            CycleToolSpawner::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ---- S2C ----

    /** One checker finding: {@code kind} is an {@code InstanceCheck.Kind} ordinal; {@code target} the block it names. */
    public record ProblemInfo(boolean error, Component message, int kind, Optional<BlockPos> target) {
        static void write(RegistryFriendlyByteBuf buf, ProblemInfo p) {
            buf.writeBoolean(p.error());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.message());
            buf.writeVarInt(p.kind());
            OPT_POS.encode(buf, p.target());
        }

        static ProblemInfo read(RegistryFriendlyByteBuf buf) {
            return new ProblemInfo(buf.readBoolean(), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf),
                buf.readVarInt(), OPT_POS.decode(buf));
        }
    }

    /**
     * One linked spawner of a room. {@code boss}: the instance's Dungeon Boss Spawner linked as a room spawner (it has
     * no count; its mob and wave save through the boss spawner's own packet). {@code loaded} false: its chunk could
     * not be loaded, the other fields are empty; {@code missing} true too: the chunk is loaded but the spawner block
     * is gone (unlink it). {@code nbtOmitted}: the summon data was too large to send with the overview (it is edited
     * in the spawner's own screen); {@code attributesOmitted}: the same for the attribute list, of which
     * {@code attributeCount} entries exist. Both keep the Data packet well under the custom-payload size limit.
     */
    public record SpawnerInfo(BlockPos pos, boolean loaded, boolean boss, String name, String mobId, int count, int wave,
                              int positions, List<AttributeData> attributes, boolean hasEquipment, String nbt,
                              int splitStrength, boolean missing, boolean nbtOmitted, boolean attributesOmitted,
                              int attributeCount) {
        /** Everything sent, nothing missing. */
        public SpawnerInfo(BlockPos pos, boolean loaded, boolean boss, String name, String mobId, int count, int wave,
                           int positions, List<AttributeData> attributes, boolean hasEquipment, String nbt,
                           int splitStrength) {
            this(pos, loaded, boss, name, mobId, count, wave, positions, attributes, hasEquipment, nbt, splitStrength,
                false, false, false, attributes.size());
        }

        static void write(RegistryFriendlyByteBuf buf, SpawnerInfo s) {
            buf.writeBlockPos(s.pos());
            buf.writeBoolean(s.loaded());
            buf.writeBoolean(s.boss());
            buf.writeUtf(s.name(), 256);
            buf.writeUtf(s.mobId(), 256);
            buf.writeVarInt(s.count());
            buf.writeVarInt(s.wave());
            buf.writeVarInt(s.positions());
            AttributeData.LIST_STREAM_CODEC.encode(buf, s.attributes().size() > 256 ? s.attributes().subList(0, 256) : s.attributes());
            buf.writeBoolean(s.hasEquipment());
            buf.writeUtf(s.nbt(), 32767);
            buf.writeVarInt(s.splitStrength());
            buf.writeBoolean(s.missing());
            buf.writeBoolean(s.nbtOmitted());
            buf.writeBoolean(s.attributesOmitted());
            buf.writeVarInt(s.attributeCount());
        }

        static SpawnerInfo read(RegistryFriendlyByteBuf buf) {
            return new SpawnerInfo(buf.readBlockPos(), buf.readBoolean(), buf.readBoolean(), buf.readUtf(256),
                buf.readUtf(256), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                AttributeData.LIST_STREAM_CODEC.decode(buf), buf.readBoolean(), buf.readUtf(32767), buf.readVarInt(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readVarInt());
        }
    }

    /** One room, in the boss spawner's order. {@code loaded} false: its chunk could not be loaded. */
    public record RoomInfo(BlockPos pos, boolean loaded, String name, RoomObjectiveConfig objective, int doors,
                           int respawns, boolean protectSet, boolean rewardSet, List<SpawnerInfo> spawners,
                           List<ProblemInfo> problems) {
        static void write(RegistryFriendlyByteBuf buf, RoomInfo r) {
            buf.writeBlockPos(r.pos());
            buf.writeBoolean(r.loaded());
            buf.writeUtf(r.name(), 256);
            RoomObjectiveConfig.STREAM_CODEC.encode(buf, r.objective());
            buf.writeVarInt(r.doors());
            buf.writeVarInt(r.respawns());
            buf.writeBoolean(r.protectSet());
            buf.writeBoolean(r.rewardSet());
            writeList(buf, r.spawners(), MAX_SPAWNERS, SpawnerInfo::write);
            writeList(buf, r.problems(), MAX_PROBLEMS, ProblemInfo::write);
        }

        static RoomInfo read(RegistryFriendlyByteBuf buf) {
            return new RoomInfo(buf.readBlockPos(), buf.readBoolean(), buf.readUtf(256),
                RoomObjectiveConfig.STREAM_CODEC.decode(buf), buf.readVarInt(), buf.readVarInt(), buf.readBoolean(),
                buf.readBoolean(), readList(buf, MAX_SPAWNERS, SpawnerInfo::read), readList(buf, MAX_PROBLEMS, ProblemInfo::read));
        }

        /** Total mobs of the room's spawners per wave cycle (a count of 0 spawns one, like the spawner does). */
        public int mobTotal() {
            int total = 0;
            for (SpawnerInfo s : spawners) {
                if (s.loaded()) {
                    total += s.boss() ? 1 : Math.max(1, s.count());
                }
            }
            return total;
        }

        /** Highest wave number among the room's spawners (0 without loaded spawners). */
        public int waves() {
            int waves = 0;
            for (SpawnerInfo s : spawners) {
                if (s.loaded()) {
                    waves = Math.max(waves, s.wave());
                }
            }
            return waves;
        }

        public long errors() {
            return problems.stream().filter(ProblemInfo::error).count();
        }
    }

    /**
     * The whole overview. {@code activity} is the controller listing the instance (empty when none or several);
     * {@code instanceNumber} is 1-based among that controller's instances (0 = unknown), {@code previous}/{@code next}
     * its neighbors there. {@code held}: a run or countdown uses the instance now (edits are still allowed, LeDok
     * 2026-11-28; Go and Test wait). {@code loading}: chunks are still loading, the rooms may be incomplete.
     * {@code checked}: {@code instanceProblems} come from a full check (on open and the Check button). {@code back}:
     * the viewer has a saved position to go back to. {@code select}: the room to show first.
     */
    public record Data(ResourceKey<Level> dimension, BlockPos dbsPos, Optional<ResourceLocation> activity,
                       int instanceNumber, int instanceCount, Optional<BlockPos> previous, Optional<BlockPos> next,
                       boolean held, boolean loading, boolean checked, boolean back, Optional<BlockPos> startRoom,
                       Optional<BlockPos> finalRoom, List<RoomInfo> rooms, List<ProblemInfo> instanceProblems,
                       Optional<BlockPos> select) implements CustomPacketPayload {
        public static final Type<Data> TYPE = typeOf("instance_overview");
        public static final StreamCodec<RegistryFriendlyByteBuf, Data> STREAM_CODEC = StreamCodec.of(
            (buf, d) -> {
                buf.writeResourceKey(d.dimension());
                buf.writeBlockPos(d.dbsPos());
                buf.writeOptional(d.activity(), (b, id) -> b.writeResourceLocation(id));
                buf.writeVarInt(d.instanceNumber());
                buf.writeVarInt(Math.min(d.instanceCount(), MAX_SIBLINGS));
                OPT_POS.encode(buf, d.previous());
                OPT_POS.encode(buf, d.next());
                buf.writeBoolean(d.held());
                buf.writeBoolean(d.loading());
                buf.writeBoolean(d.checked());
                buf.writeBoolean(d.back());
                OPT_POS.encode(buf, d.startRoom());
                OPT_POS.encode(buf, d.finalRoom());
                writeList(buf, d.rooms(), MAX_ROOMS, RoomInfo::write);
                writeList(buf, d.instanceProblems(), MAX_PROBLEMS, ProblemInfo::write);
                OPT_POS.encode(buf, d.select());
            },
            buf -> new Data(buf.readResourceKey(Registries.DIMENSION), buf.readBlockPos(),
                buf.readOptional(b -> b.readResourceLocation()), buf.readVarInt(), buf.readVarInt(),
                OPT_POS.decode(buf), OPT_POS.decode(buf), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), OPT_POS.decode(buf), OPT_POS.decode(buf), readList(buf, MAX_ROOMS, RoomInfo::read),
                readList(buf, MAX_PROBLEMS, ProblemInfo::read), OPT_POS.decode(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        /** The room at {@code pos}, or null. */
        public RoomInfo room(BlockPos pos) {
            for (RoomInfo room : rooms) {
                if (room.pos().equals(pos)) {
                    return room;
                }
            }
            return null;
        }
    }

    // ---- helpers ----

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, path));
    }

    private interface Writer<T> {
        void write(RegistryFriendlyByteBuf buf, T value);
    }

    private interface Reader<T> {
        T read(RegistryFriendlyByteBuf buf);
    }

    private static <T> void writeList(RegistryFriendlyByteBuf buf, List<T> list, int max, Writer<T> writer) {
        int count = Math.min(list.size(), max);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            writer.write(buf, list.get(i));
        }
    }

    private static <T> List<T> readList(RegistryFriendlyByteBuf buf, int max, Reader<T> reader) {
        int count = ByteBufCodecs.readCount(buf, max);
        List<T> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(reader.read(buf));
        }
        return List.copyOf(list);
    }
}
