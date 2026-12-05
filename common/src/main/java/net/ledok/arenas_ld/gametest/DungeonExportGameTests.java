package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import com.google.gson.JsonParser;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileCheck;
import net.ledok.arenas_ld.dungeon.file.DungeonFileExport;
import net.ledok.arenas_ld.dungeon.file.DungeonFiles;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.dungeon.run.RoomSource;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 4.54.0 {@code dungeon export}: a block dungeon (two rooms, a two-block doorway, a mob spawner, the boss spawner as the
 * throne's boss, a PROTECT position) becomes a file with every position relative to the boss spawner; the file reads
 * back the same, checks clean, and once linked gives the same door graph as the blocks.
 */
public final class DungeonExportGameTests {
    private static final BlockPos ANCHOR = new BlockPos(1, 1, 1);
    private static final BlockPos HALL = new BlockPos(3, 1, 1);
    private static final BlockPos THRONE = new BlockPos(3, 1, 7);
    private static final BlockPos SPAWNER = new BlockPos(2, 0, 3);
    private static final BlockPos ENTRANCE = new BlockPos(5, 1, 1);
    private static final BlockPos MIDDLE_LOW = new BlockPos(5, 1, 5);
    private static final BlockPos MIDDLE_HIGH = new BlockPos(5, 2, 5);

    private DungeonExportGameTests() {
    }

    public static void export(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(HALL, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(THRONE, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(ENTRANCE, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(MIDDLE_LOW, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(MIDDLE_HIGH, BlockRegistry.PHASE_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            RoomControllerBlockEntity hall = helper.getBlockEntity(HALL);
            RoomControllerBlockEntity throne = helper.getBlockEntity(THRONE);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            dbs.setEntityDefinition(dbs.getEntityDefinition().withSpawnOffsets(List.of(new BlockPos(0, 1, 2))));
            spawner.setEntityDefinition(spawner.getEntityDefinition().withSpawnCount(2).withWave(2));
            dbs.addRoom(hall.getBlockPos());
            dbs.addRoom(throne.getBlockPos());
            dbs.setRoomMarker(hall.getBlockPos(), false);
            dbs.setRoomMarker(throne.getBlockPos(), true);
            hall.setRoomName("Entrance Hall");
            hall.toggleDoor(helper.absolutePos(ENTRANCE));
            hall.toggleDoor(helper.absolutePos(MIDDLE_LOW));
            throne.toggleDoor(helper.absolutePos(MIDDLE_HIGH));
            hall.addRespawnPointOffset(new BlockPos(0, 0, 2));
            throne.addRespawnPointOffset(new BlockPos(0, 0, -1));
            hall.toggleSpawner(helper.absolutePos(SPAWNER));
            throne.toggleSpawner(dbs.getBlockPos());
            RoomObjectiveConfig d = RoomObjectiveConfig.DEFAULT;
            hall.setObjective(new RoomObjectiveConfig(RoomObjectiveConfig.Type.PROTECT, d.surviveSeconds(),
                d.surviveWaveIntervalSeconds(), d.protectMobId(), d.protectStationary(), Optional.of(new BlockPos(1, 0, 0)),
                d.protectAttributes(), d.entryPercent(), d.zoneCornerA(), d.zoneCornerB(), d.maxAliveMobs(), d.autoStart()));

            ResourceLocation activity = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_export");
            DungeonFile file = DungeonFileExport.export(level, dbs, activity).file();
            helper.assertTrue(file.startRoom().equals("entrance_hall") && file.finalRoom().equals("room2"),
                "keys from the name, else room<n>: " + file.startRoom() + " / " + file.finalRoom());
            DungeonFile.Room h = file.rooms().get("entrance_hall");
            DungeonFile.Room t = file.rooms().get("room2");
            DungeonFile.Spawn mob = h.spawns().getFirst();
            helper.assertTrue(mob.at().equals(new BlockPos(1, -1, 2)) && mob.spawnCount() == 2 && mob.wave() == 2
                && !mob.boss(), "the mob spawner, relative to the anchor: " + mob);
            DungeonFile.Spawn boss = t.spawns().getFirst();
            helper.assertTrue(boss.boss() && boss.at().equals(BlockPos.ZERO)
                && boss.spawnOffsets().equals(List.of(new BlockPos(0, 1, 2))), "the boss spawner as a boss spawn: " + boss);
            helper.assertTrue(h.respawns().equals(List.of(new BlockPos(2, 0, 2))), "respawns: " + h.respawns());
            // The throne linked the doorway's upper block: exported as the doorway's lowest block, as the hall has it.
            BlockPos doorway = helper.absolutePos(MIDDLE_LOW).subtract(dbs.getBlockPos());
            helper.assertTrue(t.doors().equals(List.of(doorway)) && h.doors().contains(doorway),
                "one position per doorway: hall " + h.doors() + ", throne " + t.doors());
            helper.assertTrue(h.objective().protectOffset().equals(Optional.of(new BlockPos(3, 0, 0))),
                "the protect position is moved to the anchor: " + h.objective().protectOffset());
            helper.assertTrue(h.box().isPresent() && h.boxGuessed(), "a guessed box");
            helper.assertTrue(h.box().get().contains(new BlockPos(1, 0, 2)), "the box holds the mob: " + h.box());

            // Written and read back: the same file.
            String json = DungeonFileExport.toJson(file, level.registryAccess());
            DungeonFile back = DungeonFiles.parse(level.registryAccess(), JsonParser.parseString(json)).getOrThrow();
            helper.assertTrue(DungeonFileExport.toJson(back, level.registryAccess()).equals(json), "round trip:\n" + json);
            helper.assertTrue(json.contains("[1, -1, 2]"), "positions on one line:\n" + json);

            // It checks clean in the world (the box is only a guess: no errors).
            DungeonFileCheck.Report report = new DungeonFileCheck.Report();
            DungeonFileCheck.checkInstance(back, level, dbs.getBlockPos(), 1, report);
            helper.assertTrue(report.count(DungeonFileCheck.Severity.ERROR) == 0, "no errors: " + report.issues());

            // Linked, the file gives the block dungeon's door graph.
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_export_" + UUID.randomUUID()
                .toString().substring(0, 8));
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> before = DungeonFiles.all();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> with = new HashMap<>(before);
            with.put(id, new ActivityFiles.Entry<>(id, ActivityFiles.Source.CONFIG, "test", back, null));
            try {
                RoomSource blocks = new RoomSource.Blocks(level, dbs);
                String blockShape = shape(level, blocks);
                DungeonFiles.setForTest(with);
                dbs.setDungeonFileId(id);
                RoomSource fileSource = RoomSource.of(level, dbs);
                helper.assertTrue(fileSource instanceof RoomSource.File, "linked: " + fileSource);
                String fileShape = shape(level, fileSource);
                helper.assertTrue(fileShape.equals(blockShape), "the same doors: blocks " + blockShape + ", file " + fileShape);
            } finally {
                dbs.setDungeonFileId(null);
                DungeonFiles.setForTest(before);
            }
            helper.succeed();
        });
    }

    /** The door graph by room order: "start-room door anchors with their partner's index", sorted. */
    private static String shape(ServerLevel level, RoomSource source) {
        List<BlockPos> rooms = source.rooms();
        StringBuilder out = new StringBuilder("start=" + rooms.indexOf(source.startRoom()) + " final="
            + rooms.indexOf(source.finalRoom()));
        RoomGraph graph = RoomGraph.build(level, source);
        graph.doors().stream().map(door -> door.anchor().toShortString() + ":" + door.rooms().stream()
            .map(rooms::indexOf).sorted().toList()).sorted().forEach(line -> out.append(' ').append(line));
        return out.toString();
    }
}
