package net.ledok.arenas_ld.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.ledok.arenas_ld.block.entity.PhaseBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.util.BrokenSave;
import net.ledok.arenas_ld.util.SafeSpot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class DungeonBlueprintPlan {
    private static final int MAX_BLOCKS = 512;
    private static final int MAX_OFFSET = 512;
    private static final int MAX_LINKS = 4096;
    private static final int MAX_SNBT_CHARS = 1_000_000;
    private static final Set<String> CONTROLLER_FIELDS = Set.of(
        "tierConfigs", "cooldownTicks", "closeTimerSeconds", "maxPartySize", "inviteExpiryTicks", "lifecycle");
    private static final Set<String> ROOM_FIELDS = Set.of(
        "spawnerOffsets", "doorOffsets", "respawnOffset", "respawnOffsets", "roomName", "waveNumbers",
        "roomReward", "entranceOffsets", "objective");
    private static final Set<String> ROOM_RUNTIME_FIELDS = Set.of(
        "aliveMobs", "bossMobs", "activated", "cleared", "currentWaveIndex", "nextWaveDelayTicks",
        "bossInCurrentWave", "objectiveRuntime");

    record Change(ResourceKey<Level> dimension, BlockPos pos, String kind, ResourceLocation blockId,
                  CompoundTag before, CompoundTag desired) {
    }

    record Placement(List<Change> changes, Map<BlockPos, String> safeSpots, Map<BlockPos, Set<BlockPos>> doorGroups) {
        void verifyGeometry(ServerLevel level) {
            safeSpots.forEach((pos, label) -> requireFree(level, pos, label));
            doorGroups.forEach((door, expected) -> {
                if (!readDoorGroup(level, door).equals(expected)) {
                    throw new IllegalStateException("Target doorway changed since preview: " + door.toShortString());
                }
            });
        }
    }

    private record Planned(Kind kind, BlockEntity detached, Change change) {
    }

    private enum Kind {
        DUNGEON_BOSS_SPAWNER("dungeon_boss_spawner", "dungeon_boss_spawner", DungeonBossSpawnerBlockEntity.class,
            Set.of("State", "ScaleMinions")),
        ROOM_CONTROLLER("room_controller", "room_controller", RoomControllerBlockEntity.class, Set.of("State")),
        MOB_SPAWNER("mob_spawner", "mob_spawner", MobSpawnerBlockEntity.class, Set.of("State", "ScaleMinions")),
        ROOM_BOSS_SPAWNER("room_boss_spawner", "dungeon_boss_spawner", DungeonBossSpawnerBlockEntity.class,
            Set.of("State", "ScaleMinions")),
        PHASE_DOOR("phase_door", "phase_block", PhaseBlockEntity.class, Set.of("IsMain", "WatchedSpawnerOffsets"));

        private final String label;
        private final ResourceLocation blockId;
        private final Class<? extends BlockEntity> type;
        private final Set<String> setupKeys;

        Kind(String label, String block, Class<? extends BlockEntity> type, Set<String> setupKeys) {
            this.label = label;
            this.blockId = ResourceLocation.fromNamespaceAndPath("arenas_ld", block);
            this.type = type;
            this.setupKeys = setupKeys;
        }

        static Kind byLabel(String name) {
            for (Kind kind : values()) {
                if (kind.label.equals(name)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("Unknown dungeon blueprint block kind " + name);
        }
    }

    private final ServerLevel level;
    private final BlockPos anchor;
    private final Map<BlockPos, Planned> planned = new LinkedHashMap<>();
    private final Map<BlockPos, String> safeSpots = new LinkedHashMap<>();
    private final Map<BlockPos, BlockPos> doorKeys = new HashMap<>();
    private final Map<BlockPos, Set<BlockPos>> doorGroups = new LinkedHashMap<>();
    private int snbtChars;
    private int links;

    private DungeonBlueprintPlan(ServerLevel level, BlockPos anchor) {
        this.level = level;
        this.anchor = anchor;
    }

    static Placement build(ServerLevel level, BlockPos anchor, DungeonControllerBlockEntity controller,
                              JsonObject blueprint) {
        if (integer(blueprint.get("schemaVersion")) != 1) {
            throw new IllegalArgumentException("Unsupported dungeon blueprint schema version");
        }
        DungeonBlueprintPlan plan = new DungeonBlueprintPlan(level, anchor);
        JsonArray blocks = requiredArray(blueprint.get("blocks"), "blocks");
        if (blocks.isEmpty() || blocks.size() > MAX_BLOCKS) {
            throw new IllegalArgumentException("Dungeon blueprint block count must be between 1 and " + MAX_BLOCKS);
        }
        for (JsonElement value : blocks) {
            plan.addBlock(requiredObject(value, "block"));
        }
        plan.validateGeometry(blueprint);
        List<Change> changes = new ArrayList<>();
        plan.planned.values().forEach(block -> changes.add(block.change()));
        changes.add(plan.controllerChange(controller, requiredString(blueprint, "controllerSettingsSnbt")));
        return new Placement(List.copyOf(changes), Map.copyOf(plan.safeSpots), Map.copyOf(plan.doorGroups));
    }

    private void addBlock(JsonObject value) {
        Kind kind = Kind.byLabel(requiredString(value, "kind"));
        BlockPos pos = absolute(value.get("offset"));
        if (!kind.blockId.toString().equals(requiredString(value, "blockId")) || planned.containsKey(pos)) {
            throw new IllegalArgumentException("Mismatched or duplicate blueprint block at " + pos.toShortString());
        }
        BlockEntity target = block(level, pos, kind.blockId);
        if (!kind.type.isInstance(target)) {
            throw new IllegalStateException("Target block entity type is wrong at " + pos.toShortString());
        }
        CompoundTag before = snapshot(target);
        CompoundTag setup = parse(requiredString(value, "setupSnbt"));
        requireKeys(setup, kind.setupKeys);
        CompoundTag desired = before.copy();
        for (String key : kind.setupKeys) {
            desired.remove(key);
        }
        desired.merge(setup);
        if (kind != Kind.PHASE_DOOR) {
            CompoundTag state = requiredState(desired);
            switch (kind) {
                case DUNGEON_BOSS_SPAWNER, ROOM_BOSS_SPAWNER ->
                    state.putString("entranceDim", level.dimension().location().toString());
                case ROOM_CONTROLLER -> {
                    requireKeys(state, ROOM_FIELDS);
                    if (target instanceof RoomControllerBlockEntity room && room.isActivated()) {
                        throw new IllegalStateException("Target room is active at " + pos.toShortString());
                    }
                    if (!state.getCompound("roomReward").getList("commands", Tag.TAG_STRING).isEmpty()) {
                        throw new IllegalArgumentException("Blueprint import does not accept room reward commands");
                    }
                    ROOM_RUNTIME_FIELDS.forEach(state::remove);
                    state.put("aliveMobs", new ListTag());
                    state.putBoolean("activated", false);
                    state.putBoolean("cleared", false);
                    desired.putLong("SavedPos", pos.asLong());
                }
                default -> {
                }
            }
        }
        BlockEntity detached = detachedCopy(target, desired);
        planned.put(pos, new Planned(kind, detached,
            new Change(level.dimension(), pos, kind.label, kind.blockId, before, desired)));
    }

    private Change controllerChange(DungeonControllerBlockEntity controller, String input) {
        CompoundTag setup = parse(input);
        requireKeys(setup, Set.of("State", "RunSettings", "BreakableBlocks"));
        CompoundTag settings = requiredState(setup);
        requireKeys(settings, CONTROLLER_FIELDS);
        CompoundTag tiers = settings.getCompound("tierConfigs");
        for (String id : tiers.getAllKeys()) {
            if (!tiers.getCompound(id).getList("rewardCommands", Tag.TAG_STRING).isEmpty()) {
                throw new IllegalArgumentException("Blueprint import does not accept completion reward commands");
            }
        }
        CompoundTag before = snapshot(controller);
        CompoundTag desired = before.copy();
        CompoundTag state = requiredState(desired);
        CONTROLLER_FIELDS.forEach(state::remove);
        state.merge(settings);
        CompoundTag instance = new CompoundTag();
        instance.put("pos", new IntArrayTag(new int[] {anchor.getX(), anchor.getY(), anchor.getZ()}));
        instance.putString("dimension", level.dimension().location().toString());
        ListTag instances = new ListTag();
        instances.add(instance);
        state.put("instances", instances);
        for (String key : List.of("RunSettings", "BreakableBlocks")) {
            desired.remove(key);
            Tag value = setup.get(key);
            if (value != null) {
                desired.put(key, value);
            }
        }
        var copy = (DungeonControllerBlockEntity) detachedCopy(controller, desired);
        if (!copy.getInstances().equals(List.of(anchor)) || !copy.getInstanceDimension(anchor).equals(level.dimension())) {
            throw new IllegalArgumentException("Controller cannot load the proposed settings and instance link");
        }
        validateLoot(copy);
        var controllerLevel = (ServerLevel) controller.getLevel();
        return new Change(controllerLevel.dimension(), controller.getBlockPos().immutable(), "dungeon_controller",
            idOf(controller), before, desired);
    }

    private void validateGeometry(JsonObject blueprint) {
        var boss = (DungeonBossSpawnerBlockEntity) planned(anchor, Kind.DUNGEON_BOSS_SPAWNER).detached();
        var source = requiredObject(blueprint.get("source"), "source");
        var entry = requiredObject(blueprint.get("entrance"), "entrance");
        if (!requiredString(source, "dimension").equals(requiredString(entry, "dimension"))) {
            throw new IllegalArgumentException("Cross-dimension dungeon entrances need manual placement");
        }
        if (!boss.getAbsoluteEntrancePos().equals(absolute(entry.get("offset"))) || anchor.equals(boss.getAbsoluteEntrancePos())) {
            throw new IllegalArgumentException("Blueprint entrance is unset or does not match the boss setup");
        }
        requireFree(boss.getAbsoluteEntrancePos(), "Entrance");
        if (!Objects.equals(boss.getAbsoluteStartRoomPos(), optionalPosition(blueprint, "startRoom"))
            || !Objects.equals(boss.getAbsoluteFinalRoomPos(), optionalPosition(blueprint, "finalRoom"))) {
            throw new IllegalArgumentException("Blueprint Start or Final marker does not match the boss setup");
        }

        Set<BlockPos> seen = new HashSet<>();
        seen.add(anchor);
        validateSpawns(boss.getEntityDefinition().mobId(), anchor, boss.getEntityDefinition().spawnOffsets());
        List<BlockPos> rooms = new ArrayList<>();
        Map<BlockPos, List<BlockPos>> roomsByDoor = new HashMap<>();
        Map<BlockPos, List<BlockPos>> doorsByRoom = new HashMap<>();
        JsonArray descriptions = requiredArray(blueprint.get("rooms"), "rooms");
        countLinks(descriptions.size());
        for (JsonElement value : descriptions) {
            JsonObject description = requiredObject(value, "room");
            BlockPos pos = absolute(description.get("offset"));
            if (!seen.add(pos)) {
                throw new IllegalArgumentException("Duplicate blueprint room at " + pos.toShortString());
            }
            rooms.add(pos);
            var room = (RoomControllerBlockEntity) planned(pos, Kind.ROOM_CONTROLLER).detached();
            doorsByRoom.put(pos, validateRoom(room, description, seen, roomsByDoor));
        }
        if (rooms.isEmpty() || !rooms.equals(boss.getRooms()) || !seen.equals(planned.keySet())) {
            throw new IllegalArgumentException("Blueprint room list and block links must exactly match the exported boss setup");
        }
        validateRoomGraph(roomsByDoor, doorsByRoom, boss.getAbsoluteStartRoomPos(), boss.getAbsoluteFinalRoomPos());
    }

    private List<BlockPos> validateRoom(RoomControllerBlockEntity room, JsonObject description, Set<BlockPos> seen,
                                        Map<BlockPos, List<BlockPos>> roomsByDoor) {
        BlockPos pos = room.getBlockPos();
        List<BlockPos> spawners = positions(description, "spawners");
        List<BlockPos> doors = positions(description, "doors");
        List<BlockPos> respawns = positions(description, "respawns");
        if (!spawners.equals(room.getSpawnerPositions()) || !doors.equals(room.getDoorPositions())
            || !respawns.equals(room.getRespawnPositions()) || respawns.isEmpty()) {
            throw new IllegalArgumentException("Room links or respawns are incomplete at " + pos.toShortString());
        }
        if (!room.getRoomReward().lootTableId().isEmpty()) {
            requireLoot(room.getRoomReward().lootTableId());
        }
        for (BlockPos spawner : spawners) {
            Planned block = planned.get(spawner);
            if (block == null || (block.kind() != Kind.MOB_SPAWNER && block.kind() != Kind.ROOM_BOSS_SPAWNER
                && block.kind() != Kind.DUNGEON_BOSS_SPAWNER)) {
                throw new IllegalArgumentException("Room links a missing spawner at " + spawner.toShortString());
            }
            if (seen.add(spawner)) {
                var definition = block.detached() instanceof MobSpawnerBlockEntity mob ? mob.getEntityDefinition()
                    : ((DungeonBossSpawnerBlockEntity) block.detached()).getEntityDefinition();
                validateSpawns(definition.mobId(), spawner, definition.spawnOffsets());
            }
        }
        Set<BlockPos> linkedDoors = new LinkedHashSet<>();
        for (BlockPos door : doors) {
            var phase = (PhaseBlockEntity) planned(door, Kind.PHASE_DOOR).detached();
            if (seen.add(door)) {
                countLinks(phase.getWatchedSpawnerOffsets().size());
                for (BlockPos offset : phase.getWatchedSpawnerOffsets()) {
                    requireBounded(door.offset(offset));
                }
            }
            BlockPos group = doorKey(door);
            if (linkedDoors.add(group)) {
                roomsByDoor.computeIfAbsent(group, key -> new ArrayList<>()).add(pos);
            }
        }
        for (BlockPos respawn : respawns) {
            requireFree(respawn, "Room respawn");
        }
        var objective = room.getObjective();
        objective.protectOffset().ifPresent(offset -> requireLoaded(level, checkedOffset(pos, offset)));
        objective.zoneCornerA().ifPresent(offset -> requireLoaded(level, checkedOffset(pos, offset)));
        objective.zoneCornerB().ifPresent(offset -> requireLoaded(level, checkedOffset(pos, offset)));
        return List.copyOf(linkedDoors);
    }

    private BlockPos doorKey(BlockPos door) {
        BlockPos existing = doorKeys.get(door);
        if (existing != null) {
            return existing;
        }
        // Legacy rooms can point at opposite blocks of one physical doorway.
        Set<BlockPos> group = readDoorGroup(level, door);
        countLinks(group.size());
        group.forEach(this::requireBounded);
        BlockPos key = RoomGraph.canonicalAnchor(group);
        doorGroups.put(key, Set.copyOf(group));
        group.forEach(pos -> doorKeys.put(pos, key));
        return key;
    }

    private static Set<BlockPos> readDoorGroup(ServerLevel level, BlockPos door) {
        requireLoaded(level, door);
        Set<BlockPos> group = PhaseBlockEntity.connectedGroup(level, door, false);
        if (group.isEmpty() || group.size() >= PhaseBlockEntity.MAX_DOOR_BLOCKS) {
            throw new IllegalArgumentException("Missing or oversized phase doorway at " + door.toShortString());
        }
        // The loaded-only flood fill must not mistake an unloaded continuation for the end of the door.
        for (BlockPos part : group) {
            requireLoaded(level, part);
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos neighbor = part.relative(side);
                if ((neighbor.getX() >> 4) != (part.getX() >> 4) || (neighbor.getZ() >> 4) != (part.getZ() >> 4)) {
                    requireLoaded(level, neighbor);
                }
            }
        }
        return group;
    }

    private static void validateRoomGraph(Map<BlockPos, List<BlockPos>> roomsByDoor, Map<BlockPos, List<BlockPos>> doorsByRoom,
                                          BlockPos start, BlockPos finish) {
        for (List<BlockPos> owners : roomsByDoor.values()) {
            if (owners.size() > 2 || new HashSet<>(owners).size() != owners.size()) {
                throw new IllegalArgumentException("A door must link one or two different rooms");
            }
        }
        if (start == null && finish == null) {
            return;
        }
        if (!doorsByRoom.containsKey(start) || !doorsByRoom.containsKey(finish)
            || doorsByRoom.get(start).stream().noneMatch(door -> roomsByDoor.get(door).size() == 1)) {
            throw new IllegalArgumentException("Start and Final must be rooms and Start must have an exterior door");
        }
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            BlockPos room = queue.removeFirst();
            if (room.equals(finish)) {
                return;
            }
            for (BlockPos door : doorsByRoom.get(room)) {
                for (BlockPos neighbor : roomsByDoor.get(door)) {
                    if (visited.add(neighbor)) {
                        queue.addLast(neighbor);
                    }
                }
            }
        }
        throw new IllegalArgumentException("No door path connects the Start room to the Final room");
    }

    private void validateSpawns(String mobId, BlockPos pos, List<BlockPos> offsets) {
        ResourceLocation id = ResourceLocation.tryParse(mobId);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
            throw new IllegalArgumentException("Unknown entity in blueprint: " + mobId);
        }
        countLinks(offsets.size());
        for (BlockPos offset : offsets) {
            requireLoaded(level, checkedOffset(pos, offset));
        }
    }

    private void validateLoot(DungeonControllerBlockEntity controller) {
        for (var settings : controller.getTierConfigs().values()) {
            if (!settings.perPlayerLootTable().isEmpty()) {
                requireLoot(settings.perPlayerLootTable());
            }
        }
    }

    private void requireLoot(String table) {
        ResourceLocation id = ResourceLocation.tryParse(table);
        if (id == null || !level.getServer().reloadableRegistries().getKeys(net.minecraft.core.registries.Registries.LOOT_TABLE)
            .contains(id)) {
            throw new IllegalArgumentException("Unknown loot table in blueprint: " + table);
        }
    }

    private Planned planned(BlockPos pos, Kind kind) {
        Planned block = planned.get(pos);
        if (block == null || block.kind() != kind) {
            throw new IllegalArgumentException("Expected blueprint " + kind.label + " at " + pos.toShortString());
        }
        return block;
    }

    private static BlockEntity detachedCopy(BlockEntity original, CompoundTag desired) {
        BlockEntity copy = original.getType().create(original.getBlockPos(), original.getBlockState());
        if (copy == null) {
            throw new IllegalStateException("Cannot validate setup at " + original.getBlockPos().toShortString());
        }
        copy.loadWithComponents(desired.copy(), original.getLevel().registryAccess());
        if (copy instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            throw new IllegalArgumentException("Invalid block setup at " + original.getBlockPos().toShortString() + ": "
                + holder.brokenSave().error());
        }
        return copy;
    }

    static CompoundTag snapshot(BlockEntity block) {
        return block.saveWithoutMetadata(block.getLevel().registryAccess());
    }

    static BlockEntity block(ServerLevel level, BlockPos pos, ResourceLocation expected) {
        requireLoaded(level, pos);
        BlockEntity block = level.getBlockEntity(pos);
        if (block == null || block.isRemoved() || (expected != null && !idOf(block).equals(expected))) {
            throw new IllegalStateException("Expected " + (expected == null ? "a block entity" : expected) + " at "
                + pos.toShortString() + " in " + level.dimension().location());
        }
        if (block instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            throw new IllegalStateException("Unrecovered block data at " + pos.toShortString());
        }
        return block;
    }

    private static ResourceLocation idOf(BlockEntity entity) {
        return BuiltInRegistries.BLOCK.getKey(entity.getBlockState().getBlock());
    }

    private static void requireLoaded(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !BuilderAccess.ready(level, pos)) {
            throw new IllegalStateException("Target position is outside the world or its chunk is unloaded: "
                + pos.toShortString() + " in " + level.dimension().location());
        }
    }

    private void requireFree(BlockPos pos, String label) {
        requireFree(level, pos, label);
        safeSpots.put(pos, label);
    }

    private static void requireFree(ServerLevel level, BlockPos pos, String label) {
        requireLoaded(level, pos);
        requireLoaded(level, pos.above());
        if (!SafeSpot.fits(level, pos)) {
            throw new IllegalArgumentException(label + " is obstructed at " + pos.toShortString());
        }
    }

    private BlockPos checkedOffset(BlockPos origin, BlockPos offset) {
        if (Math.abs((long) offset.getX()) > 2L * MAX_OFFSET || Math.abs((long) offset.getY()) > 2L * MAX_OFFSET
            || Math.abs((long) offset.getZ()) > 2L * MAX_OFFSET) {
            throw new IllegalArgumentException("Block-local link exceeds blueprint bounds");
        }
        BlockPos pos = origin.offset(offset);
        requireBounded(pos);
        return pos;
    }

    private void requireBounded(BlockPos pos) {
        if (Math.abs((long) pos.getX() - anchor.getX()) > MAX_OFFSET
            || Math.abs((long) pos.getY() - anchor.getY()) > MAX_OFFSET
            || Math.abs((long) pos.getZ() - anchor.getZ()) > MAX_OFFSET) {
            throw new IllegalArgumentException("Blueprint link must be within " + MAX_OFFSET + " blocks of its anchor");
        }
    }

    private BlockPos absolute(JsonElement value) {
        JsonArray xyz = requiredArray(value, "offset");
        if (xyz.size() != 3) {
            throw new IllegalArgumentException("Expected a three-coordinate blueprint offset");
        }
        return checkedOffset(anchor, new BlockPos(integer(xyz.get(0)), integer(xyz.get(1)), integer(xyz.get(2))));
    }

    private BlockPos optionalPosition(JsonObject data, String field) {
        return data.has(field) ? absolute(data.get(field)) : null;
    }

    private List<BlockPos> positions(JsonObject data, String key) {
        JsonArray list = requiredArray(data.get(key), key);
        countLinks(list.size());
        List<BlockPos> positions = new ArrayList<>();
        list.forEach(element -> positions.add(absolute(element)));
        return positions;
    }

    private void countLinks(int total) {
        if (total > MAX_LINKS - links) {
            throw new IllegalArgumentException("Dungeon blueprint exceeds the link limit (" + MAX_LINKS + ")");
        }
        links += total;
    }

    private CompoundTag parse(String input) {
        if (input.length() > MAX_SNBT_CHARS - snbtChars) {
            throw new IllegalArgumentException("Dungeon blueprint exceeds the SNBT size limit");
        }
        snbtChars += input.length();
        int depth = 0;
        char quote = 0;
        boolean escape = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (quote != 0) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[') {
                if (++depth > 64) {
                    throw new IllegalArgumentException("Dungeon blueprint exceeds the SNBT nesting limit");
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        try {
            return TagParser.parseTag(input);
        } catch (CommandSyntaxException e) {
            throw new IllegalArgumentException("Invalid SNBT in dungeon blueprint", e);
        }
    }

    private static void requireKeys(CompoundTag tag, Set<String> fields) {
        for (String key : tag.getAllKeys()) {
            if (!fields.contains(key)) {
                throw new IllegalArgumentException("Unsupported setup field: " + key);
            }
        }
    }

    private static CompoundTag requiredState(CompoundTag entity) {
        if (!entity.contains("State", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Missing State compound in blueprint block");
        }
        return entity.getCompound("State");
    }

    private static JsonObject requiredObject(JsonElement value, String label) {
        if (value == null || !value.isJsonObject()) {
            throw new IllegalArgumentException("Expected blueprint object: " + label);
        }
        return value.getAsJsonObject();
    }

    private static JsonArray requiredArray(JsonElement value, String label) {
        if (value == null || !value.isJsonArray()) {
            throw new IllegalArgumentException("Expected blueprint array: " + label);
        }
        return value.getAsJsonArray();
    }

    private static String requiredString(JsonObject value, String key) {
        JsonElement element = value.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Expected blueprint string: " + key);
        }
        return element.getAsString();
    }

    private static int integer(JsonElement element) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Expected an integer in the dungeon blueprint");
        }
        try {
            return element.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Expected an integer in the dungeon blueprint", e);
        }
    }

    static JsonArray xyz(BlockPos pos) {
        JsonArray array = new JsonArray(3);
        array.add(pos.getX());
        array.add(pos.getY());
        array.add(pos.getZ());
        return array;
    }
}
