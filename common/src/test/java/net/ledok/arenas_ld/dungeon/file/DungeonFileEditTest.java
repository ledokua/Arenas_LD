package net.ledok.arenas_ld.dungeon.file;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.55.0 file edits (Dungeon Tool file mode, {@code /arenasld dungeon edit}). */
class DungeonFileEditTest {
    static {
        // DungeonFile's codecs reach ItemStack: the registries must be loaded first, whichever test class runs first.
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    private static final DungeonFile EMPTY = new DungeonFile(Optional.empty(), "", "", Map.of());

    @Test
    void firstRoomIsStartAndFinalThenKeysCount() {
        var one = DungeonFileEdit.addRoom(EMPTY, null, "Hall");
        assertEquals("room1", one.getValue());
        assertEquals("room1", one.getKey().startRoom());
        assertEquals("room1", one.getKey().finalRoom());
        var two = DungeonFileEdit.addRoom(one.getKey(), null, "");
        assertEquals("room2", two.getValue());
        assertEquals("room1", two.getKey().startRoom(), "a second room doesn't take the start");
        assertThrows(DungeonFileEdit.EditException.class, () -> DungeonFileEdit.addRoom(two.getKey(), "room1", ""));
        assertThrows(DungeonFileEdit.EditException.class, () -> DungeonFileEdit.addRoom(two.getKey(), "Bad Key", ""));
        DungeonFile removed = DungeonFileEdit.removeRoom(two.getKey(), "room1");
        assertEquals("", removed.startRoom(), "removing the start room clears it");
    }

    @Test
    void togglesAndBox() {
        DungeonFile file = DungeonFileEdit.addRoom(EMPTY, "hall", "").getKey();
        BlockPos door = new BlockPos(3, 0, 0);
        file = DungeonFileEdit.toggleDoor(file, "hall", door).getKey();
        assertEquals(List.of(door), file.rooms().get("hall").doors());
        var again = DungeonFileEdit.toggleDoor(file, "hall", door);
        assertEquals(DungeonFileEdit.Toggle.REMOVED, again.getValue());
        assertTrue(again.getKey().rooms().get("hall").doors().isEmpty());

        file = DungeonFileEdit.setBoxCorner(file, "hall", false, new BlockPos(-2, 0, -2));
        file = DungeonFileEdit.setBoxCorner(file, "hall", true, new BlockPos(4, 5, 6));
        DungeonFile.Box box = file.rooms().get("hall").box().orElseThrow();
        assertEquals(new BlockPos(-2, 0, -2), box.min());
        assertEquals(new BlockPos(4, 5, 6), box.max());
        assertFalse(file.rooms().get("hall").boxGuessed(), "a box set by hand is no guess");
    }

    @Test
    void newSpawnCopiesTheLastOne() {
        DungeonFile file = DungeonFileEdit.addRoom(EMPTY, "hall", "").getKey();
        var first = DungeonFileEdit.toggleSpawn(file, "hall", new BlockPos(1, -1, 1));
        assertEquals("minecraft:zombie", first.file().rooms().get("hall").spawns().getFirst().mobId());
        file = DungeonFileEdit.editSpawn(first.file(), "hall", 1,
            s -> DungeonFileEdit.withWave(DungeonFileEdit.withCount(DungeonFileEdit.withMob(s, "minecraft:husk"), 3), 2));
        var second = DungeonFileEdit.toggleSpawn(file, "hall", new BlockPos(2, -1, 1));
        DungeonFile.Spawn copy = second.file().rooms().get("hall").spawns().get(1);
        assertEquals(2, second.number());
        assertEquals("minecraft:husk", copy.mobId());
        assertEquals(3, copy.spawnCount());
        assertEquals(2, copy.wave());
        var removed = DungeonFileEdit.toggleSpawn(second.file(), "hall", new BlockPos(1, -1, 1));
        assertEquals(DungeonFileEdit.Toggle.REMOVED, removed.toggle());
        assertEquals(1, removed.file().rooms().get("hall").spawns().size());
        assertThrows(DungeonFileEdit.EditException.class, () -> DungeonFileEdit.removeSpawn(removed.file(), "hall", 5));
    }
}
