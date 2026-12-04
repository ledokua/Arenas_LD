package net.ledok.arenas_ld.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.block.entity.PhaseBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.util.BrokenSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only export of a placed dungeon's Arenas_LD setup. This does not export building geometry.
 * The JSON coordinates are relative to the dungeon boss spawner unless they appear in `source`.
 * The embedded SNBT is native Arenas_LD data with each block's own relative offsets.
 */
public final class DungeonBlueprint {
    private static final int MAX_LINKS = 4096;
    private static final int MAX_BLOCKS = 512;
    private static final int MAX_SNBT_CHARS = 1_000_000;
    private static final List<String> CONTROLLER_FIELDS = List.of(
        "tierConfigs", "cooldownTicks", "closeTimerSeconds", "maxPartySize", "inviteExpiryTicks", "lifecycle");
    private static final List<String> ROOM_FIELDS = List.of(
        "spawnerOffsets", "doorOffsets", "respawnOffset", "respawnOffsets", "roomName", "waveNumbers",
        "roomReward", "entranceOffsets", "objective");

    private DungeonBlueprint() {
    }

    /**
     * Exports the indicated 1-based instance in controller order. Call on the Minecraft server thread.
     * An unloaded, missing, or invalid linked block is an error. This method never loads chunks or writes to disk.
     */
    public static JsonObject export(MinecraftServer server, String activityId, int instanceNumber) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Dungeon blueprint export requires the server thread");
        }
        ResourceLocation id = ResourceLocation.tryParse(activityId);
        if (id == null || instanceNumber < 1) {
            throw new IllegalArgumentException("Expected a valid activity id and a 1-based instance number");
        }
        // ActivityRegistry.resolve can load and force-load a chunk, or drop a stale entry. Read the index instead.
        var entry = ActivityRegistry.knownControllers(server).stream()
            .filter(candidate -> id.equals(candidate.id())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown activity " + id));
        if (entry.type() != ArenasApi.ActivityType.DUNGEON) {
            throw new IllegalArgumentException("Activity " + id + " is not a dungeon");
        }
        var controller = requireBlock(server.getLevel(entry.dimension()), entry.pos(), DungeonControllerBlockEntity.class);
        if (!id.equals(controller.activityId())) {
            throw new IllegalStateException("The saved activity id does not match the loaded controller at "
                + entry.pos().toShortString());
        }
        var instances = controller.getInstances();
        if (instanceNumber > instances.size()) {
            throw new IllegalArgumentException(id + " only has " + instances.size() + " instances");
        }

        BlockPos anchor = instances.get(instanceNumber - 1);
        var dimension = controller.getInstanceDimension(anchor);
        ServerLevel level = server.getLevel(dimension);
        var boss = requireBlock(level, anchor, DungeonBossSpawnerBlockEntity.class);
        if (boss.getRoomOffsets().size() > MAX_BLOCKS) {
            throw new IllegalStateException("Dungeon exceeds the blueprint room limit (" + MAX_BLOCKS + ")");
        }
        BlueprintBlocks blocks = new BlueprintBlocks(anchor);
        blocks.add("dungeon_boss_spawner", boss, setup(boss, "State", "ScaleMinions"));
        blocks.includeOffsets(anchor, boss.getEntityDefinition().spawnOffsets());

        JsonArray rooms = new JsonArray();
        for (BlockPos pos : boss.getRooms()) {
            var room = requireBlock(level, pos, RoomControllerBlockEntity.class);
            blocks.add("room_controller", room, roomSetup(room));

            JsonObject roomInfo = new JsonObject();
            roomInfo.add("offset", position(pos.subtract(anchor)));
            roomInfo.addProperty("name", room.getRoomName());
            blocks.checkLinks(room.getSpawnerOffsets().size() + room.getDoorOffsets().size()
                + room.getRespawnPointOffsets().size());
            JsonArray spawners = new JsonArray();
            for (BlockPos spawnerPos : room.getSpawnerPositions()) {
                BlockEntity spawner = requireBlock(level, spawnerPos, BlockEntity.class);
                if (spawner instanceof MobSpawnerBlockEntity mob) {
                    if (blocks.add("mob_spawner", mob, setup(mob, "State", "ScaleMinions"))) {
                        blocks.includeOffsets(spawnerPos, mob.getEntityDefinition().spawnOffsets());
                    }
                } else if (spawner instanceof DungeonBossSpawnerBlockEntity roomBoss) {
                    if (blocks.add("room_boss_spawner", roomBoss, setup(roomBoss, "State", "ScaleMinions"))) {
                        blocks.includeOffsets(spawnerPos, roomBoss.getEntityDefinition().spawnOffsets());
                    }
                } else {
                    throw new IllegalStateException("Room has an invalid spawner at " + spawnerPos.toShortString());
                }
                spawners.add(position(spawnerPos.subtract(anchor)));
            }

            JsonArray doors = new JsonArray();
            for (BlockPos doorPos : room.getDoorPositions()) {
                var door = requireBlock(level, doorPos, PhaseBlockEntity.class);
                blocks.add("phase_door", door, setup(door, "IsMain", "WatchedSpawnerOffsets"));
                doors.add(position(doorPos.subtract(anchor)));
            }

            JsonArray respawns = new JsonArray();
            for (BlockPos respawn : room.getRespawnPositions()) {
                blocks.include(respawn);
                respawns.add(position(respawn.subtract(anchor)));
            }
            roomInfo.add("spawners", spawners);
            roomInfo.add("doors", doors);
            roomInfo.add("respawns", respawns);
            rooms.add(roomInfo);
        }

        JsonObject source = new JsonObject();
        source.addProperty("dimension", dimension.location().toString());
        source.add("anchor", position(anchor));
        source.addProperty("controllerDimension", entry.dimension().location().toString());
        source.add("controllerPosition", position(entry.pos()));

        JsonObject entrance = new JsonObject();
        entrance.addProperty("dimension", boss.getEntranceDimension().location().toString());
        BlockPos entrancePos = boss.getAbsoluteEntrancePos();
        entrance.add("offset", position(entrancePos.subtract(anchor)));
        if (dimension.equals(boss.getEntranceDimension())) {
            blocks.include(entrancePos);
        }

        JsonObject out = new JsonObject();
        out.addProperty("schemaVersion", 1);
        out.addProperty("activityId", id.toString());
        out.addProperty("instanceNumber", instanceNumber);
        out.addProperty("name", controller.getDungeonName());
        out.add("source", source);
        out.addProperty("controllerSettingsSnbt", controllerSetup(controller).toString());
        out.add("entrance", entrance);
        if (boss.getAbsoluteStartRoomPos() != null) {
            out.add("startRoom", position(boss.getAbsoluteStartRoomPos().subtract(anchor)));
        }
        if (boss.getAbsoluteFinalRoomPos() != null) {
            out.add("finalRoom", position(boss.getAbsoluteFinalRoomPos().subtract(anchor)));
        }
        out.add("rooms", rooms);
        out.add("blocks", blocks.json());
        out.add("linkedBounds", blocks.bounds());
        return out;
    }

    private static <T extends BlockEntity> T requireBlock(ServerLevel level, BlockPos pos, Class<T> type) {
        if (level == null || !BuilderAccess.ready(level, pos)) {
            throw new IllegalStateException("Dungeon blueprint needs the loaded chunk at " + pos.toShortString()
                + (level == null ? " (dimension unavailable)" : " in " + level.dimension().location()));
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (!type.isInstance(be) || be.isRemoved()) {
            throw new IllegalStateException("Expected " + type.getSimpleName() + " at " + pos.toShortString());
        }
        if (be instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            throw new IllegalStateException("Unrecovered block data at " + pos.toShortString());
        }
        return type.cast(be);
    }

    private static CompoundTag setup(BlockEntity entity, String... keys) {
        CompoundTag stored = entity.saveWithoutMetadata(entity.getLevel().registryAccess());
        if (List.of(keys).contains("State") && !stored.contains("State", Tag.TAG_COMPOUND)) {
            throw new IllegalStateException("Cannot serialize dungeon setup at " + entity.getBlockPos().toShortString());
        }
        return select(stored, List.of(keys));
    }

    private static CompoundTag controllerSetup(DungeonControllerBlockEntity controller) {
        CompoundTag stored = setup(controller, "State", "RunSettings", "BreakableBlocks");
        stored.put("State", select(stored.getCompound("State"), CONTROLLER_FIELDS));
        return stored;
    }

    private static CompoundTag roomSetup(RoomControllerBlockEntity room) {
        CompoundTag stored = setup(room, "State");
        stored.put("State", select(stored.getCompound("State"), ROOM_FIELDS));
        return stored;
    }

    private static CompoundTag select(CompoundTag from, List<String> fields) {
        CompoundTag out = new CompoundTag();
        for (String field : fields) {
            Tag value = from.get(field);
            if (value != null) {
                out.put(field, value);
            }
        }
        return out;
    }

    private static JsonArray position(BlockPos pos) {
        JsonArray out = new JsonArray(3);
        out.add(pos.getX());
        out.add(pos.getY());
        out.add(pos.getZ());
        return out;
    }

    private static final class BlueprintBlocks {
        private final BlockPos anchor;
        private final Map<BlockPos, JsonObject> blocks = new LinkedHashMap<>();
        private BlockPos min;
        private BlockPos max;
        private int links;
        private int snbtChars;

        private BlueprintBlocks(BlockPos anchor) {
            this.anchor = anchor;
            min = anchor;
            max = anchor;
        }

        private boolean add(String kind, BlockEntity entity, CompoundTag setup) {
            BlockPos pos = entity.getBlockPos();
            if (blocks.containsKey(pos)) {
                return false;
            }
            if (blocks.size() >= MAX_BLOCKS) {
                throw new IllegalStateException("Dungeon exceeds the blueprint block limit (" + MAX_BLOCKS + ")");
            }
            String snbt = setup.toString();
            if (snbt.length() > MAX_SNBT_CHARS - snbtChars) {
                throw new IllegalStateException("Dungeon exceeds the blueprint SNBT size limit");
            }
            snbtChars += snbt.length();
            JsonObject block = new JsonObject();
            block.addProperty("kind", kind);
            block.add("offset", position(pos.subtract(anchor)));
            block.addProperty("blockId", BuiltInRegistries.BLOCK.getKey(entity.getBlockState().getBlock()).toString());
            block.addProperty("setupSnbt", snbt);
            blocks.put(pos.immutable(), block);
            include(pos);
            return true;
        }

        private void checkLinks(int count) {
            if (count > MAX_LINKS - links) {
                throw new IllegalStateException("Dungeon exceeds the blueprint link limit (" + MAX_LINKS + ")");
            }
            links += count;
        }

        private void includeOffsets(BlockPos origin, List<BlockPos> offsets) {
            checkLinks(offsets.size());
            for (BlockPos offset : offsets) {
                include(origin.offset(offset));
            }
        }

        private void include(BlockPos pos) {
            min = new BlockPos(Math.min(min.getX(), pos.getX()), Math.min(min.getY(), pos.getY()), Math.min(min.getZ(), pos.getZ()));
            max = new BlockPos(Math.max(max.getX(), pos.getX()), Math.max(max.getY(), pos.getY()), Math.max(max.getZ(), pos.getZ()));
        }

        private JsonObject bounds() {
            JsonObject bounds = new JsonObject();
            bounds.add("min", position(min.subtract(anchor)));
            bounds.add("max", position(max.subtract(anchor)));
            return bounds;
        }

        private JsonArray json() {
            JsonArray out = new JsonArray(blocks.size());
            blocks.values().forEach(out::add);
            return out;
        }
    }
}
