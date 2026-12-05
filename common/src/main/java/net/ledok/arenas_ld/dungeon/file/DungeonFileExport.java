package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RunMobSpawning;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Converts a block-built dungeon into a {@link DungeonFile} (4.54.0, {@code /arenasld dungeon export}): every Room
 * Controller linked to the boss spawner becomes a room, its linked Mob Spawners its spawns (the boss spawner, when a
 * room links it, a {@code boss} spawn), with every position made relative to the boss spawner. Room controllers have
 * no box, so each room gets a guessed one around its respawns, mobs, protect target and zone, marked
 * {@code boxGuessed}. Loads the chunks it reads (an admin command).
 */
public final class DungeonFileExport {
    /** Around a guessed box: one block to the sides and below, three above (head room). */
    private static final int MARGIN_SIDE = 1;
    private static final int MARGIN_UP = 3;
    private static final Pattern NUMBER_ARRAY = Pattern.compile("\\[\\s*(-?\\d+),\\s*(-?\\d+),\\s*(-?\\d+)\\s*]");

    private DungeonFileExport() {
    }

    /** The exported file and what the builder should know (skipped links, guesses). */
    public record Result(DungeonFile file, List<String> notes) {
    }

    public static Result export(ServerLevel level, DungeonBossSpawnerBlockEntity dbs, @Nullable ResourceLocation activity) {
        BlockPos anchor = dbs.getBlockPos();
        List<String> notes = new ArrayList<>();
        Map<String, DungeonFile.Room> rooms = new LinkedHashMap<>();
        Map<BlockPos, String> keyOf = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        List<BlockPos> roomPositions = dbs.getRooms();
        for (int index = 0; index < roomPositions.size(); index++) {
            BlockPos roomPos = roomPositions.get(index);
            if (!(level.getBlockEntity(roomPos) instanceof RoomControllerBlockEntity room)) {
                notes.add("Room #" + (index + 1) + " at " + roomPos.toShortString() + " has no Room Controller; skipped");
                continue;
            }
            String key = key(room.getRoomName(), index, used);
            keyOf.put(roomPos.immutable(), key);
            rooms.put(key, room(level, room, anchor, key, notes));
        }

        BlockPos start = dbs.getAbsoluteStartRoomPos();
        BlockPos fin = dbs.getAbsoluteFinalRoomPos();
        String startKey = start == null ? null : keyOf.get(start);
        String finalKey = fin == null ? null : keyOf.get(fin);
        if (start == null && fin == null && !keyOf.isEmpty()) {
            // A linear block dungeon walks its rooms in link order; a file dungeon walks its doorways.
            List<String> keys = new ArrayList<>(keyOf.values());
            startKey = keys.getFirst();
            finalKey = keys.getLast();
            notes.add("A linear dungeon (no Start/Final room): the first room starts and the last one wins. File dungeons "
                + "follow doorways, so each room needs a doorway shared with the next (the check says if one is missing)");
        }
        if (startKey == null) {
            startKey = "";
            notes.add("No Start room: set \"startRoom\"");
        }
        if (finalKey == null) {
            finalKey = "";
            notes.add("No Final room: set \"finalRoom\"");
        }
        notes.add("Room boxes are guesses (\"boxGuessed\": true): check them in the world, fix, then remove the flag");
        return new Result(new DungeonFile(Optional.ofNullable(activity), startKey, finalKey, rooms), notes);
    }

    private static DungeonFile.Room room(ServerLevel level, RoomControllerBlockEntity room, BlockPos anchor, String key,
                                         List<String> notes) {
        BlockPos roomPos = room.getBlockPos();
        // Each doorway as its canonical block (the lowest one, as rooms link them today): older links may name any
        // block of it, and a doorway two rooms name differently wouldn't connect them in the file's own check.
        List<BlockPos> doors = room.getDoorPositions().stream()
            .map(pos -> net.ledok.arenas_ld.dungeon.run.RoomGraph.canonicalAnchor(
                net.ledok.arenas_ld.dungeon.run.RoomGraph.expandDoorGroup(level, pos)).subtract(anchor))
            .distinct().toList();
        List<BlockPos> respawns = room.getRespawnPositions().stream().map(pos -> pos.subtract(anchor)).toList();
        // The controller's own offsets (protect target, zone corners) become offsets from the anchor.
        RoomObjectiveConfig objective = room.getObjective();
        BlockPos delta = roomPos.subtract(anchor);
        objective = objective.withProtectOffset(objective.protectOffset().map(offset -> offset.offset(delta)))
            .withZone(objective.zoneCornerA().map(offset -> offset.offset(delta)),
                objective.zoneCornerB().map(offset -> offset.offset(delta)));

        List<DungeonFile.Spawn> spawns = new ArrayList<>();
        List<BlockPos> inside = new ArrayList<>(respawns);
        for (BlockPos spawnerPos : room.getSpawnerPositions()) {
            BlockEntity be = level.getBlockEntity(spawnerPos);
            BlockPos at = spawnerPos.subtract(anchor);
            DungeonFile.Spawn spawn;
            if (be instanceof MobSpawnerBlockEntity mob) {
                EntityDefinition d = mob.getEntityDefinition();
                spawn = new DungeonFile.Spawn(at, d.mobId(), d.spawnCount(), d.spawnOffsets(), d.wave(), d.attributes(),
                    d.equipment(), d.nbt(), d.splitStrength(), mob.getSpawnerName() == null ? "" : mob.getSpawnerName(),
                    mob.scalesMinions(), false);
            } else if (be instanceof DungeonBossSpawnerBlockEntity boss) {
                // The boss spawner spawns one mob, at its first offset (or on top of it).
                EntityDefinition d = boss.getEntityDefinition();
                List<BlockPos> offsets = d.spawnOffsets().isEmpty() ? List.of() : List.of(d.spawnOffsets().getFirst());
                spawn = new DungeonFile.Spawn(at, d.mobId(), 0, offsets, d.wave(), d.attributes(), d.equipment(),
                    d.nbt(), d.splitStrength(), "", boss.scalesMinions(), true);
            } else {
                notes.add("Room " + key + ": the spawner link at " + spawnerPos.toShortString()
                    + " has no spawner block; skipped");
                continue;
            }
            spawns.add(spawn);
            inside.addAll(RunMobSpawning.positions(spawn.definition(), at));
        }
        objective.protectOffset().ifPresent(inside::add);
        objective.zoneCornerA().ifPresent(inside::add);
        objective.zoneCornerB().ifPresent(inside::add);
        if (inside.isEmpty()) {
            inside.add(delta); // nothing to go by: around the controller
        }
        return new DungeonFile.Room(room.getRoomName(), Optional.of(guessBox(inside)), true, doors, respawns, objective,
            room.getRoomReward(), spawns);
    }

    /** Around every point a player or mob of the room stands on, plus a margin. */
    private static DungeonFile.Box guessBox(List<BlockPos> points) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos p : points) {
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
            maxX = Math.max(maxX, p.getX());
            maxY = Math.max(maxY, p.getY());
            maxZ = Math.max(maxZ, p.getZ());
        }
        return new DungeonFile.Box(new BlockPos(minX - MARGIN_SIDE, minY - MARGIN_SIDE, minZ - MARGIN_SIDE),
            new BlockPos(maxX + MARGIN_SIDE, maxY + MARGIN_UP, maxZ + MARGIN_SIDE));
    }

    /** A short id from the room's name ("Entrance hall" → "entrance_hall"), else "room1"; unique in the file. */
    static String key(String name, int index, Set<String> used) {
        String base = name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
        if (base.isEmpty()) {
            base = "room" + (index + 1);
        }
        String key = base;
        for (int n = 2; !used.add(key); n++) {
            key = base + "_" + n;
        }
        return key;
    }

    /** The file as JSON, pretty printed with positions on one line ({@code [x, y, z]}). */
    public static String toJson(DungeonFile file, HolderLookup.Provider registries) {
        return toJson(DungeonFile.CODEC, file, registries);
    }

    /** Any activity file as JSON, pretty printed with positions on one line ({@code [x, y, z]}). */
    public static <T> String toJson(com.mojang.serialization.Codec<T> codec, T file, HolderLookup.Provider registries) {
        JsonElement json = codec.encodeStart(RegistryOps.create(JsonOps.INSTANCE, registries), file)
            .getOrThrow(message -> new IllegalStateException("Could not write the file: " + message));
        String pretty = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json);
        return NUMBER_ARRAY.matcher(pretty).replaceAll("[$1, $2, $3]") + "\n";
    }
}
