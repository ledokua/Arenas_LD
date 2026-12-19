package net.ledok.arenas_ld.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Server → a builder holding the Dungeon Tool in file mode (4.55.0): the dungeon file of the selected boss spawner,
 * reduced to what the overlay draws and the tool screen lists. Every position is relative to {@code anchor}. Sent when
 * the tool selects the spawner, switches to file mode, and after every edit. An empty {@code fileId} clears the view.
 */
public record DungeonFileViewPayload(ResourceKey<Level> dimension, BlockPos anchor, String fileId, String startRoom,
                                     String finalRoom, List<Room> rooms) implements CustomPacketPayload {
    public static final Type<DungeonFileViewPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "dungeon_file_view"));

    /** One room: its box corners (both or neither), doorways, respawns, spawn blocks and where their mobs stand. */
    public record Room(String key, String name, Optional<BlockPos> boxA, Optional<BlockPos> boxB, boolean autoStart,
                       List<BlockPos> doors, List<BlockPos> respawns, List<BlockPos> spawns, List<BlockPos> mobs,
                       List<BlockPos> bosses) {
        public String label() {
            return name.isBlank() ? key : name + " (" + key + ")";
        }
    }

    /** The most rooms the view carries; a reader stops here. */
    public static final int MAX_ROOMS = 512;

    public static final StreamCodec<FriendlyByteBuf, DungeonFileViewPayload> STREAM_CODEC = StreamCodec.of(
        DungeonFileViewPayload::write, DungeonFileViewPayload::read);

    private static void write(FriendlyByteBuf buf, DungeonFileViewPayload p) {
        buf.writeResourceKey(p.dimension());
        buf.writeBlockPos(p.anchor());
        buf.writeUtf(p.fileId());
        buf.writeUtf(p.startRoom());
        buf.writeUtf(p.finalRoom());
        // Audit L21: at most MAX_ROOMS, as the reader reads; more desynced the packet (the client was disconnected).
        List<Room> rooms = p.rooms().size() > MAX_ROOMS ? p.rooms().subList(0, MAX_ROOMS) : p.rooms();
        buf.writeVarInt(rooms.size());
        for (Room r : rooms) {
            buf.writeUtf(r.key());
            buf.writeUtf(r.name());
            buf.writeOptional(r.boxA(), BlockPos.STREAM_CODEC);
            buf.writeOptional(r.boxB(), BlockPos.STREAM_CODEC);
            buf.writeBoolean(r.autoStart());
            for (List<BlockPos> list : List.of(r.doors(), r.respawns(), r.spawns(), r.mobs(), r.bosses())) {
                buf.writeCollection(list, BlockPos.STREAM_CODEC);
            }
        }
    }

    private static DungeonFileViewPayload read(FriendlyByteBuf buf) {
        ResourceKey<Level> dimension = buf.readResourceKey(Registries.DIMENSION);
        BlockPos anchor = buf.readBlockPos();
        String id = buf.readUtf();
        String start = buf.readUtf();
        String fin = buf.readUtf();
        int count = Math.min(buf.readVarInt(), MAX_ROOMS);
        List<Room> rooms = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rooms.add(new Room(buf.readUtf(), buf.readUtf(), buf.readOptional(BlockPos.STREAM_CODEC),
                buf.readOptional(BlockPos.STREAM_CODEC), buf.readBoolean(),
                buf.readList(BlockPos.STREAM_CODEC), buf.readList(BlockPos.STREAM_CODEC),
                buf.readList(BlockPos.STREAM_CODEC), buf.readList(BlockPos.STREAM_CODEC),
                buf.readList(BlockPos.STREAM_CODEC)));
        }
        return new DungeonFileViewPayload(dimension, anchor, id, start, fin, rooms);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Clears the view (no file selected). */
    public static DungeonFileViewPayload none(ResourceKey<Level> dimension) {
        return new DungeonFileViewPayload(dimension, BlockPos.ZERO, "", "", "", List.of());
    }
}
