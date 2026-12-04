package net.ledok.arenas_ld.dungeon.setup;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pure half of room/spawner copy/paste (4.48.0): matching, layout, and what a paste writes. */
class SetupPasteTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SpawnerSnapshot spawner(BlockPos pos, String name, String mob, int count, int wave, List<BlockPos> offsets) {
        return new SpawnerSnapshot(pos, false, name, new EntityDefinition(mob,
            List.of(new AttributeData("minecraft:generic.max_health", 40)), new EquipmentData(), count, offsets, wave, "", 100),
            true);
    }

    private static RoomSnapshot room(BlockPos pos, List<SpawnerSnapshot> spawners) {
        return new RoomSnapshot(pos, "", RoomObjectiveConfig.DEFAULT, RoomRewardConfig.EMPTY, List.of(), spawners, List.of());
    }

    @Test
    void matchesByOffsetThenNameThenOrder() {
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(100, 64, 0);
        List<SpawnerSnapshot> src = List.of(
            spawner(a.offset(1, 0, 0), "", "minecraft:zombie", 1, 1, List.of()),
            spawner(a.offset(5, 0, 0), "Archers", "minecraft:skeleton", 1, 1, List.of()),
            spawner(a.offset(9, 0, 0), "", "minecraft:husk", 1, 2, List.of()));
        List<SpawnerSnapshot> dst = List.of(
            spawner(b.offset(7, 0, 7), "", "minecraft:pig", 0, 1, List.of()),
            spawner(b.offset(3, 0, 3), "archers", "minecraft:pig", 0, 1, List.of()),
            spawner(b.offset(1, 0, 0), "", "minecraft:pig", 0, 1, List.of()));
        List<SpawnerMatcher.Match> matches = SpawnerMatcher.match(a, src, b, dst);
        assertEquals(List.of(
            new SpawnerMatcher.Match(0, 2, SpawnerMatcher.How.OFFSET),
            new SpawnerMatcher.Match(1, 1, SpawnerMatcher.How.NAME),
            new SpawnerMatcher.Match(2, 0, SpawnerMatcher.How.ORDER)), matches);
    }

    @Test
    void layoutComparesOffsetsAndKinds() {
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(50, 70, 50);
        RoomSnapshot x = room(a, List.of(spawner(a.offset(2, 0, 0), "", "m", 1, 1, List.of())));
        RoomSnapshot y = room(b, List.of(spawner(b.offset(2, 0, 0), "", "n", 3, 2, List.of())));
        RoomSnapshot z = room(b, List.of(spawner(b.offset(3, 0, 0), "", "n", 3, 2, List.of())));
        assertTrue(x.sameLayout(y));
        assertFalse(x.sameLayout(z));
        RoomSnapshot unloaded = new RoomSnapshot(b, "", RoomObjectiveConfig.DEFAULT, RoomRewardConfig.EMPTY, List.of(),
            y.spawners(), List.of(b.offset(9, 0, 9)));
        assertFalse(x.sameLayout(unloaded));
    }

    @Test
    void spawnerPasteKeepsPositionsAndCountUnlessAsked() {
        List<BlockPos> targetOffsets = List.of(new BlockPos(0, 1, 0), new BlockPos(1, 1, 0));
        SpawnerSnapshot src = spawner(BlockPos.ZERO, "Elite", "minecraft:wither_skeleton", 4, 2, List.of(new BlockPos(5, 1, 5)));
        SpawnerSnapshot dst = spawner(new BlockPos(10, 0, 0), "Old", "minecraft:pig", 2, 1, targetOffsets);
        int mask = PasteOption.mask(PasteOption.MOBS, PasteOption.WAVES);
        SpawnerSnapshot out = SetupPaste.pasteSpawner(src, dst, mask, false);
        assertEquals("minecraft:wither_skeleton", out.def().mobId());
        assertEquals(2, out.def().wave());
        assertEquals(2, out.def().spawnCount());
        assertEquals(targetOffsets, out.def().spawnOffsets());
        assertEquals("Old", out.name());
        assertEquals(dst.pos(), out.pos());

        SpawnerSnapshot withCount = SetupPaste.pasteSpawner(src, dst, mask | PasteOption.COUNTS.bit() | PasteOption.NAME.bit(), false);
        assertEquals(4, withCount.def().spawnCount());
        assertEquals("Elite", withCount.name());
    }

    @Test
    void roomPasteKeepsTargetPositionsWithoutTheOption() {
        BlockPos a = new BlockPos(0, 64, 0);
        BlockPos b = new BlockPos(100, 64, 0);
        RoomObjectiveConfig survive = new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 90, 20, "", false,
            Optional.of(new BlockPos(1, 0, 1)), List.of(), 50, Optional.empty(), Optional.empty(), 30);
        RoomSnapshot src = new RoomSnapshot(a, "Hall", survive, RoomRewardConfig.EMPTY, List.of(new BlockPos(2, 1, 2)),
            List.of(spawner(a.offset(1, 0, 0), "", "minecraft:zombie", 3, 1, List.of())), List.of());
        RoomSnapshot dst = new RoomSnapshot(b, "Target", RoomObjectiveConfig.DEFAULT, RoomRewardConfig.EMPTY,
            List.of(new BlockPos(4, 1, 4)), List.of(spawner(b.offset(6, 0, 0), "", "minecraft:pig", 0, 1, List.of())), List.of());
        List<Component> lines = new ArrayList<>();
        int[] changed = {0};
        RoomSnapshot out = SetupPaste.pasteRoom(src, dst,
            PasteOption.mask(PasteOption.OBJECTIVE, PasteOption.MOBS, PasteOption.WAVES), lines, changed);
        assertEquals(RoomObjectiveConfig.Type.SURVIVE, out.objective().type());
        assertEquals(90, out.objective().surviveSeconds());
        assertEquals(Optional.empty(), out.objective().protectOffset());
        assertEquals(dst.respawnOffsets(), out.respawnOffsets());
        assertEquals("Target", out.name());
        assertEquals("minecraft:zombie", out.spawners().getFirst().def().mobId());
        assertEquals(0, out.spawners().getFirst().def().spawnCount());
        assertEquals(2, changed[0]);
        assertFalse(lines.isEmpty());
    }
}
