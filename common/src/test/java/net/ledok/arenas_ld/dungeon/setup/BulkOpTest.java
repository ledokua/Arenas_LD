package net.ledok.arenas_ld.dungeon.setup;

import io.netty.buffer.Unpooled;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pure half of bulk edits (4.48.0): each op as snapshot → snapshot, the preview diff, and the wire codec. */
class BulkOpTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static SpawnerSnapshot spawner(BlockPos pos, String mob, int count, int wave, int positions) {
        List<BlockPos> offsets = new ArrayList<>();
        for (int i = 0; i < positions; i++) {
            offsets.add(new BlockPos(i, 1, 0));
        }
        return new SpawnerSnapshot(pos, false, "", new EntityDefinition(mob,
            List.of(new AttributeData("minecraft:generic.max_health", 40)), new EquipmentData(), count, offsets, wave, "", 100),
            true);
    }

    private static RoomSnapshot room(List<SpawnerSnapshot> spawners) {
        return new RoomSnapshot(BlockPos.ZERO, "Crypt", RoomObjectiveConfig.DEFAULT, RoomRewardConfig.EMPTY, List.of(),
            spawners, List.of());
    }

    @Test
    void objectiveSetsOnlyTickedFields() {
        RoomSnapshot room = room(List.of());
        RoomObjectiveConfig values = new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 90, 20, "minecraft:pig",
            true, Optional.empty(), List.of(), 80, Optional.empty(), Optional.empty(), 40);
        RoomSnapshot after = new BulkOp.SetObjective(BulkOp.F_MOB_CAP, values).sanitized().apply(room, BulkOp.Inputs.NONE);
        assertEquals(40, after.objective().maxAliveMobs());
        assertEquals(RoomObjectiveConfig.DEFAULT.type(), after.objective().type());
        assertEquals(RoomObjectiveConfig.DEFAULT.entryPercent(), after.objective().entryPercent());
        assertEquals(RoomObjectiveConfig.DEFAULT.surviveSeconds(), after.objective().surviveSeconds());
    }

    @Test
    void replaceMobMatchesIdsAndKeepsTheRest() {
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "zombie", 3, 1, 3),
            spawner(new BlockPos(2, 0, 0), "minecraft:skeleton", 2, 1, 2)));
        RoomSnapshot after = new BulkOp.ReplaceMob("minecraft:zombie", "minecraft:husk", 0).apply(room, BulkOp.Inputs.NONE);
        assertEquals("minecraft:husk", after.spawners().get(0).def().mobId());
        assertEquals(room.spawners().get(0).def().attributes(), after.spawners().get(0).def().attributes());
        assertEquals(3, after.spawners().get(0).def().spawnCount());
        assertSame(room.spawners().get(1), after.spawners().get(1));
    }

    @Test
    void scaleCountsKeepsZeroRoundsAndClamps() {
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "m", 0, 1, 0),
            spawner(new BlockPos(2, 0, 0), "m", 1, 1, 1),
            spawner(new BlockPos(3, 0, 0), "m", 4, 1, 4),
            spawner(new BlockPos(4, 0, 0), "m", 60, 1, 0)));
        RoomSnapshot after = new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, false).apply(room, BulkOp.Inputs.NONE);
        assertEquals(0, after.spawners().get(0).def().spawnCount());
        assertEquals(2, after.spawners().get(1).def().spawnCount());
        assertEquals(6, after.spawners().get(2).def().spawnCount());
        assertEquals(EntityDefinition.MAX_SPAWN_COUNT, after.spawners().get(3).def().spawnCount());
        RoomSnapshot capped = new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, true).apply(room, BulkOp.Inputs.NONE);
        assertEquals(4, capped.spawners().get(2).def().spawnCount());
        RoomSnapshot down = new BulkOp.ScaleCounts(10, BulkOp.SpawnerFilter.ANY, false).apply(room, BulkOp.Inputs.NONE);
        assertEquals(1, down.spawners().get(1).def().spawnCount());
    }

    @Test
    void wavesShiftAndSetWithFilter() {
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "minecraft:zombie", 1, 1, 0),
            spawner(new BlockPos(2, 0, 0), "minecraft:skeleton", 1, 2, 0)));
        RoomSnapshot shifted = new BulkOp.Waves(false, -5, BulkOp.SpawnerFilter.ANY).apply(room, BulkOp.Inputs.NONE);
        assertEquals(1, shifted.spawners().get(0).def().wave());
        assertEquals(1, shifted.spawners().get(1).def().wave());
        RoomSnapshot set = new BulkOp.Waves(true, 3, new BulkOp.SpawnerFilter("skeleton", 0)).apply(room, BulkOp.Inputs.NONE);
        assertEquals(1, set.spawners().get(0).def().wave());
        assertEquals(3, set.spawners().get(1).def().wave());
    }

    @Test
    void pasteMobKeepsCountsWavesAndPositions() {
        SpawnerSnapshot clip = new SpawnerSnapshot(new BlockPos(9, 9, 9), false, "Elite", new EntityDefinition(
            "minecraft:wither_skeleton", List.of(new AttributeData("minecraft:generic.max_health", 80),
            new AttributeData("minecraft:generic.attack_damage", 6)), new EquipmentData(), 7, List.of(), 5, "{}", 50), false);
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "minecraft:zombie", 3, 2, 3)));
        RoomSnapshot after = new BulkOp.PasteMob(BulkOp.SpawnerFilter.ANY).apply(room, new BulkOp.Inputs(clip, null));
        EntityDefinition def = after.spawners().getFirst().def();
        assertEquals("minecraft:wither_skeleton", def.mobId());
        assertEquals(2, def.attributes().size());
        assertEquals(3, def.spawnCount());
        assertEquals(2, def.wave());
        assertEquals(3, def.spawnOffsets().size());
        assertEquals("", after.spawners().getFirst().name());
    }

    @Test
    void pasteMobAndWavesSkipBossSpawnersUnlessNamed() {
        SpawnerSnapshot clip = spawner(new BlockPos(9, 9, 9), "minecraft:zombie", 1, 1, 0);
        SpawnerSnapshot boss = new SpawnerSnapshot(new BlockPos(2, 0, 0), true, "Lich", new EntityDefinition(
            "minecraft:evoker", List.of(), new EquipmentData(), 0, List.of(), 1, "", 100), false);
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "minecraft:skeleton", 2, 1, 0), boss));
        BulkOp.Inputs in = new BulkOp.Inputs(clip, null);
        RoomSnapshot pasted = new BulkOp.PasteMob(BulkOp.SpawnerFilter.ANY).apply(room, in);
        assertEquals("minecraft:zombie", pasted.spawners().get(0).def().mobId());
        assertSame(boss, pasted.spawners().get(1));
        RoomSnapshot waved = new BulkOp.Waves(true, 4, BulkOp.SpawnerFilter.ANY).apply(room, BulkOp.Inputs.NONE);
        assertSame(boss, waved.spawners().get(1));
        // Naming the boss's mob in "Only mob" opts it in.
        RoomSnapshot named = new BulkOp.PasteMob(new BulkOp.SpawnerFilter("evoker", 0)).apply(room, in);
        assertEquals("minecraft:zombie", named.spawners().get(1).def().mobId());
        assertSame(room.spawners().get(0), named.spawners().get(0));
    }

    @Test
    void diffShowsAbsoluteValues() {
        RoomSnapshot room = room(List.of(spawner(new BlockPos(1, 0, 0), "m", 4, 1, 4)));
        RoomSnapshot after = new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, false).apply(room, BulkOp.Inputs.NONE);
        List<SetupPayloads.BulkRow> rows = new ArrayList<>();
        int[] totals = new int[3];
        assertTrue(BulkEdit.diff(1, room, after, rows, totals));
        assertEquals(1, rows.size());
        assertEquals("4", rows.getFirst().before().getString());
        assertEquals("6", rows.getFirst().after().getString());
        assertEquals(0, totals[1]);
        assertEquals(1, totals[2]);
    }

    @Test
    void codecRoundTrips() {
        List<BulkOp> ops = List.of(
            new BulkOp.SetObjective(BulkOp.F_ENTRY | BulkOp.F_TYPE, RoomObjectiveConfig.DEFAULT),
            new BulkOp.ReplaceMob("minecraft:zombie", "minecraft:husk", 2),
            new BulkOp.ScaleCounts(150, new BulkOp.SpawnerFilter("minecraft:husk", 3), true),
            new BulkOp.Waves(false, -2, BulkOp.SpawnerFilter.ANY),
            new BulkOp.PasteMob(new BulkOp.SpawnerFilter("", 1)),
            new BulkOp.SetReward());
        for (BulkOp op : ops) {
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            BulkOp.STREAM_CODEC.encode(buf, op);
            assertEquals(op, BulkOp.STREAM_CODEC.decode(buf));
        }
    }
}
