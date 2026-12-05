package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * Edits of a {@link DungeonFile} (4.55.0), shared by the Dungeon Tool's file mode and {@code /arenasld dungeon edit}.
 * Every edit returns a new file; positions are relative to the dungeon's anchor. An edit that can't apply throws
 * {@link EditException} with a stable code and English text, so callers report it.
 */
public final class DungeonFileEdit {
    private DungeonFileEdit() {
    }

    /** An edit that doesn't apply: {@code code} is a lang key suffix ({@code message.arenas_ld.dungeon_file.edit.<code>}). */
    public static final class EditException extends RuntimeException {
        private final String code;
        private final Object[] args;

        EditException(String code, String english, Object... args) {
            super(String.format(java.util.Locale.ROOT, english, args));
            this.code = code;
            this.args = args;
        }

        public String code() {
            return code;
        }

        public Object[] args() {
            return args;
        }
    }

    /** What a toggle did. */
    public enum Toggle { ADDED, REMOVED }

    /** A new empty room. {@code key} null = the next free {@code room<n>}. Returns the file and the key used. */
    public static Map.Entry<DungeonFile, String> addRoom(DungeonFile file, @Nullable String key, String name) {
        String used = key;
        if (used == null || used.isBlank()) {
            int n = file.rooms().size() + 1;
            while (file.rooms().containsKey("room" + n)) {
                n++;
            }
            used = "room" + n;
        }
        if (!used.matches("[a-z0-9_]+")) {
            throw new EditException("bad_key", "A room key is lowercase letters, digits and _: %s", used);
        }
        if (file.rooms().containsKey(used)) {
            throw new EditException("room_exists", "Room %s already exists", used);
        }
        Map<String, DungeonFile.Room> rooms = new LinkedHashMap<>(file.rooms());
        rooms.put(used, new DungeonFile.Room(name == null ? "" : name, Optional.empty(), false, List.of(), List.of(),
            RoomObjectiveConfig.DEFAULT, RoomRewardConfig.EMPTY, List.of()));
        // The first room of a new file is its start and final room until others say otherwise.
        String start = file.startRoom().isEmpty() || !file.rooms().containsKey(file.startRoom()) ? used : file.startRoom();
        String fin = file.finalRoom().isEmpty() || !file.rooms().containsKey(file.finalRoom()) ? used : file.finalRoom();
        return Map.entry(new DungeonFile(file.activity(), start, fin, rooms, file.startButton()), used);
    }

    public static DungeonFile removeRoom(DungeonFile file, String key) {
        room(file, key);
        Map<String, DungeonFile.Room> rooms = new LinkedHashMap<>(file.rooms());
        rooms.remove(key);
        return new DungeonFile(file.activity(), key.equals(file.startRoom()) ? "" : file.startRoom(),
            key.equals(file.finalRoom()) ? "" : file.finalRoom(), rooms, file.startButton());
    }

    public static DungeonFile setStart(DungeonFile file, String key) {
        room(file, key);
        return new DungeonFile(file.activity(), key, file.finalRoom(), file.rooms(), file.startButton());
    }

    public static DungeonFile setFinal(DungeonFile file, String key) {
        room(file, key);
        return new DungeonFile(file.activity(), file.startRoom(), key, file.rooms(), file.startButton());
    }

    public static DungeonFile rename(DungeonFile file, String key, String name) {
        return withRoom(file, key, r -> new DungeonFile.Room(name, r.box(), r.boxGuessed(), r.doors(), r.respawns(),
            r.objective(), r.reward(), r.spawns()));
    }

    /** Sets one corner of the room's box (the other stays; a room without a box gets a one-block box). */
    public static DungeonFile setBoxCorner(DungeonFile file, String key, boolean cornerB, BlockPos pos) {
        return withRoom(file, key, r -> {
            DungeonFile.Box old = r.box().orElse(new DungeonFile.Box(pos, pos));
            DungeonFile.Box box = cornerB ? new DungeonFile.Box(old.a(), pos) : new DungeonFile.Box(pos, old.b());
            return new DungeonFile.Room(r.name(), Optional.of(box), false, r.doors(), r.respawns(), r.objective(),
                r.reward(), r.spawns());
        });
    }

    /** Adds the doorway (by its canonical block) to the room, or removes it when it's there. */
    public static Map.Entry<DungeonFile, Toggle> toggleDoor(DungeonFile file, String key, BlockPos doorway) {
        Toggle[] did = new Toggle[1];
        DungeonFile out = withRoom(file, key, r -> {
            List<BlockPos> doors = new ArrayList<>(r.doors());
            did[0] = doors.remove(doorway) ? Toggle.REMOVED : Toggle.ADDED;
            if (did[0] == Toggle.ADDED) {
                doors.add(doorway);
            }
            return new DungeonFile.Room(r.name(), r.box(), r.boxGuessed(), List.copyOf(doors), r.respawns(),
                r.objective(), r.reward(), r.spawns());
        });
        return Map.entry(out, did[0]);
    }

    public static Map.Entry<DungeonFile, Toggle> toggleRespawn(DungeonFile file, String key, BlockPos pos) {
        Toggle[] did = new Toggle[1];
        DungeonFile out = withRoom(file, key, r -> {
            List<BlockPos> respawns = new ArrayList<>(r.respawns());
            did[0] = respawns.remove(pos) ? Toggle.REMOVED : Toggle.ADDED;
            if (did[0] == Toggle.ADDED) {
                respawns.add(pos);
            }
            return new DungeonFile.Room(r.name(), r.box(), r.boxGuessed(), r.doors(), List.copyOf(respawns),
                r.objective(), r.reward(), r.spawns());
        });
        return Map.entry(out, did[0]);
    }

    /**
     * Removes the spawn standing at {@code at}, or adds one there: a copy of the room's last spawn (its mob, count,
     * wave and the rest, but no offsets and not a boss), or a zombie in a room without spawns. Returns the file, what
     * happened, and the spawn's 1-based number.
     */
    public static ToggleSpawn toggleSpawn(DungeonFile file, String key, BlockPos at) {
        DungeonFile.Room r = room(file, key);
        List<DungeonFile.Spawn> spawns = new ArrayList<>(r.spawns());
        for (int i = 0; i < spawns.size(); i++) {
            if (spawns.get(i).at().equals(at)) {
                spawns.remove(i);
                return new ToggleSpawn(put(file, key, withSpawns(r, spawns)), Toggle.REMOVED, i + 1);
            }
        }
        DungeonFile.Spawn template = spawns.isEmpty() ? null : spawns.getLast();
        DungeonFile.Spawn spawn = template == null
            ? new DungeonFile.Spawn(at, "minecraft:zombie", 0, List.of(), 1, List.of(), new EquipmentData(), "", 100, "",
                true, false)
            : new DungeonFile.Spawn(at, template.mobId(), template.spawnCount(), List.of(), template.wave(),
                template.attributes(), template.equipment(), template.nbt(), template.splitStrength(), "",
                template.scaleMinions(), false);
        spawns.add(spawn);
        return new ToggleSpawn(put(file, key, withSpawns(r, spawns)), Toggle.ADDED, spawns.size());
    }

    public record ToggleSpawn(DungeonFile file, Toggle toggle, int number) {
    }

    /** Changes spawn {@code number} (1-based) of the room. */
    public static DungeonFile editSpawn(DungeonFile file, String key, int number, UnaryOperator<DungeonFile.Spawn> edit) {
        DungeonFile.Room r = room(file, key);
        if (number < 1 || number > r.spawns().size()) {
            throw new EditException("no_spawn", "Room %s has no spawn #%s (it has %s)", key, number, r.spawns().size());
        }
        List<DungeonFile.Spawn> spawns = new ArrayList<>(r.spawns());
        spawns.set(number - 1, edit.apply(spawns.get(number - 1)));
        return put(file, key, withSpawns(r, spawns));
    }

    public static DungeonFile removeSpawn(DungeonFile file, String key, int number) {
        DungeonFile.Room r = room(file, key);
        if (number < 1 || number > r.spawns().size()) {
            throw new EditException("no_spawn", "Room %s has no spawn #%s (it has %s)", key, number, r.spawns().size());
        }
        List<DungeonFile.Spawn> spawns = new ArrayList<>(r.spawns());
        spawns.remove(number - 1);
        return put(file, key, withSpawns(r, spawns));
    }

    public static DungeonFile.Spawn withMob(DungeonFile.Spawn s, String mobId) {
        return new DungeonFile.Spawn(s.at(), mobId, s.spawnCount(), s.spawnOffsets(), s.wave(), s.attributes(),
            s.equipment(), s.nbt(), s.splitStrength(), s.name(), s.scaleMinions(), s.boss());
    }

    public static DungeonFile.Spawn withCount(DungeonFile.Spawn s, int count) {
        return new DungeonFile.Spawn(s.at(), s.mobId(), count, s.spawnOffsets(), s.wave(), s.attributes(),
            s.equipment(), s.nbt(), s.splitStrength(), s.name(), s.scaleMinions(), s.boss());
    }

    public static DungeonFile.Spawn withWave(DungeonFile.Spawn s, int wave) {
        return new DungeonFile.Spawn(s.at(), s.mobId(), s.spawnCount(), s.spawnOffsets(), wave, s.attributes(),
            s.equipment(), s.nbt(), s.splitStrength(), s.name(), s.scaleMinions(), s.boss());
    }

    public static DungeonFile.Spawn withBoss(DungeonFile.Spawn s, boolean boss) {
        return new DungeonFile.Spawn(s.at(), s.mobId(), s.spawnCount(), s.spawnOffsets(), s.wave(), s.attributes(),
            s.equipment(), s.nbt(), s.splitStrength(), s.name(), s.scaleMinions(), boss);
    }

    /** 4.59.0: whether the run starts with the START button. */
    public static DungeonFile setStartButton(DungeonFile file, boolean on) {
        return file.withStartButton(on);
    }

    public static DungeonFile setAutoStart(DungeonFile file, String key, boolean on) {
        return withRoom(file, key, r -> new DungeonFile.Room(r.name(), r.box(), r.boxGuessed(), r.doors(), r.respawns(),
            r.objective().withAutoStart(on), r.reward(), r.spawns()));
    }

    // ---- helpers ----

    static DungeonFile.Room room(DungeonFile file, String key) {
        DungeonFile.Room room = file.rooms().get(key);
        if (room == null) {
            throw new EditException("no_room", "The file has no room %s", key);
        }
        return room;
    }

    private static DungeonFile withRoom(DungeonFile file, String key, UnaryOperator<DungeonFile.Room> edit) {
        return put(file, key, edit.apply(room(file, key)));
    }

    private static DungeonFile put(DungeonFile file, String key, DungeonFile.Room room) {
        Map<String, DungeonFile.Room> rooms = new LinkedHashMap<>(file.rooms());
        rooms.put(key, room);
        return new DungeonFile(file.activity(), file.startRoom(), file.finalRoom(), rooms, file.startButton());
    }

    private static DungeonFile.Room withSpawns(DungeonFile.Room r, List<DungeonFile.Spawn> spawns) {
        return new DungeonFile.Room(r.name(), r.box(), r.boxGuessed(), r.doors(), r.respawns(), r.objective(),
            r.reward(), List.copyOf(spawns));
    }
}
