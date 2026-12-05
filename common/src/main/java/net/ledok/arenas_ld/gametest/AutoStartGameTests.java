package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;

/**
 * 4.50.0 room auto start: when a room clears and its one uncleared neighbor has auto start, the door between opens fully
 * (not armed) and that room becomes the run's current room with the 3 s countdown; off, or at a branch, nothing starts.
 */
public final class AutoStartGameTests {
    private static final BlockPos BOSS = new BlockPos(8, 1, 8);
    private static final BlockPos A = new BlockPos(1, 1, 1);
    private static final BlockPos B = new BlockPos(1, 1, 7);
    private static final BlockPos D = new BlockPos(7, 1, 1);
    private static final BlockPos DOOR_AB = new BlockPos(1, 1, 4);
    private static final BlockPos DOOR_AD = new BlockPos(4, 1, 1);

    private AutoStartGameTests() {
    }

    public static void autoStart(GameTestHelper helper) {
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        for (BlockPos pos : new BlockPos[]{A, B, D}) {
            helper.setBlock(pos, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        }
        helper.setBlock(DOOR_AB, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(DOOR_AD, BlockRegistry.PHASE_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
            RoomControllerBlockEntity a = helper.getBlockEntity(A);
            RoomControllerBlockEntity b = helper.getBlockEntity(B);
            RoomControllerBlockEntity d = helper.getBlockEntity(D);
            dbs.addRoom(a.getBlockPos());
            dbs.addRoom(b.getBlockPos());
            a.toggleDoor(helper.absolutePos(DOOR_AB));
            b.toggleDoor(helper.absolutePos(DOOR_AB));

            // Off: nothing starts.
            DungeonRun off = run(helper, level);
            helper.assertFalse(DungeonRunLifecycle.autoStartNext(level, off, dbs, a.getBlockPos(), a), "auto start off");
            helper.assertTrue(off.currentRoomPos() == null, "no room started while off");

            // On, linear: B starts, the door opens fully.
            b.setObjective(b.getObjective().withAutoStart(true));
            DungeonRun on = run(helper, level);
            helper.assertTrue(DungeonRunLifecycle.autoStartNext(level, on, dbs, a.getBlockPos(), a), "auto start on");
            helper.assertTrue(b.getBlockPos().equals(on.currentRoomPos()), "B is the current room: " + on.currentRoomPos());
            helper.assertTrue(on.pendingGraceTicks() > 0, "the countdown runs: " + on.pendingGraceTicks());
            var door = level.getBlockState(helper.absolutePos(DOOR_AB));
            helper.assertTrue(!door.getValue(PhaseBlock.SOLID) && !door.getValue(PhaseBlock.ARMED),
                "the door between is fully open: " + door);

            // A branch: A also opens to D (auto start on too): nothing starts.
            dbs.addRoom(d.getBlockPos());
            a.toggleDoor(helper.absolutePos(DOOR_AD));
            d.toggleDoor(helper.absolutePos(DOOR_AD));
            d.setObjective(d.getObjective().withAutoStart(true));
            DungeonRun branch = run(helper, level);
            helper.assertFalse(DungeonRunLifecycle.autoStartNext(level, branch, dbs, a.getBlockPos(), a), "a branch");
            helper.assertTrue(branch.currentRoomPos() == null, "no room started at a branch");

            // The flag survives a save round trip.
            var saved = net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig.CODEC.encodeStart(
                net.minecraft.nbt.NbtOps.INSTANCE, b.getObjective()).getOrThrow();
            helper.assertTrue(net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig.CODEC.parse(
                net.minecraft.nbt.NbtOps.INSTANCE, saved).getOrThrow().autoStart(), "autoStart is saved");
            helper.succeed();
        });
    }

    private static DungeonRun run(GameTestHelper helper, ServerLevel level) {
        return new DungeonRun(DifficultyTier.NORMAL, TierConfig.NORMAL_DEFAULT, false, helper.absolutePos(BOSS),
            level.dimension(), level.getGameTime(), "tester");
    }
}
