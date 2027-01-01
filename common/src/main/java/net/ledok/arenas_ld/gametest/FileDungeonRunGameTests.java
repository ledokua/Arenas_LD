package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceCheck;
import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFiles;
import net.ledok.arenas_ld.dungeon.file.FileDungeon;
import net.ledok.arenas_ld.dungeon.file.FileRoom;
import net.ledok.arenas_ld.dungeon.run.DungeonOutcome;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.RoomSource;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 4.53.0 file dungeons run: a boss spawner linked to a two-room file (hall → throne, the throne with auto start) runs
 * like a block dungeon. The start room's way in opens armed, crossing it locks the party in and teleports it to the
 * hall's respawn point, the hall's spawn spawns after the countdown, its clear opens the doorway fully and starts the
 * throne at once, and the throne's boss dying wins the run. Room states are saved by the boss spawner. A linked file
 * that isn't loaded refuses to run.
 */
public final class FileDungeonRunGameTests {
    private static final BlockPos ANCHOR = new BlockPos(1, 1, 1);
    private static final BlockPos CONTROLLER = new BlockPos(8, 1, 8);
    /** The hall's way in and the doorway between the rooms (relative to the test, = anchor + file offset). */
    private static final BlockPos ENTRANCE_DOOR = ANCHOR.offset(2, 0, 0);
    private static final BlockPos MIDDLE_DOOR = ANCHOR.offset(2, 0, 4);
    private static final BlockPos HOME = new BlockPos(6, 1, 3);

    private static final String FILE = """
        {
          "startRoom": "hall", "finalRoom": "throne",
          "rooms": {
            "hall": { "name": "Hall", "doors": [[2, 0, 0], [2, 0, 4]], "respawns": [[1, 0, 2]],
                      "spawns": [{ "at": [0, -1, 4], "mobId": "minecraft:zombie" }] },
            "throne": { "doors": [[2, 0, 4]], "respawns": [[4, 0, 4]],
                        "objective": { "type": "kill_boss", "autoStart": true },
                        "spawns": [{ "at": [5, -1, 6], "mobId": "minecraft:zombie", "boss": true }] }
          }
        }
        """;

    private FileDungeonRunGameTests() {
    }

    public static void fileDungeonRun(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(CONTROLLER, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(ENTRANCE_DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(MIDDLE_DOOR, BlockRegistry.PHASE_BLOCK);
        // The two spawns' blocks (mobs appear on top of them).
        helper.setBlock(ANCHOR.offset(0, -1, 4), net.minecraft.world.level.block.Blocks.STONE);
        helper.setBlock(ANCHOR.offset(5, -1, 6), net.minecraft.world.level.block.Blocks.STONE);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            DungeonControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation fileId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_file_" + suffix);

            // Linked to a file that isn't loaded: no rooms, and the reason is given.
            dbs.setDungeonFileId(ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_missing_" + suffix));
            helper.assertTrue(RoomSource.of(level, dbs).unavailable() != null, "a missing file is reported");
            InstanceCheck.Report missing = InstanceCheck.check(level, dbs.getBlockPos());
            helper.assertTrue(missing != null && missing.errors() > 0, "the instance check flags it");

            DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(FILE)).getOrThrow();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> before = DungeonFiles.all();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> with = new HashMap<>(before);
            with.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test", file, null));
            DungeonFiles.setForTest(with);
            dbs.setDungeonFileId(fileId);
            dbs.setEntrancePosition(helper.absolutePos(ENTRANCE_DOOR), level.dimension());
            FileDungeon dungeon = dbs.fileDungeon();
            helper.assertTrue(dungeon != null && dungeon.roomPositions().size() == 2, "the file is placed");
            FileRoom hall = dungeon.room("hall");
            FileRoom throne = dungeon.room("throne");
            helper.assertTrue(hall.getBlockPos().equals(helper.absolutePos(ANCHOR.offset(1, 0, 2))),
                "a room without a box stands at its first respawn: " + hall.getBlockPos());

            helper.assertTrue(ActivityRegistry.changeId(controller, "arenas_ld:gt_file_run_" + suffix) == null, "test id");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(HOME));
            // Relic charges (Prisms_LD): counted for this player only, other tests' runs may go on meanwhile.
            int[] refills = new int[1];
            var refillBefore = net.ledok.arenas_ld.util.RescueCompat.replaceRefillForTest(p -> {
                if (p == player) refills[0]++;
            });
            java.util.List<String> told = new java.util.ArrayList<>(); // and what its effects hear
            var effectsBefore = net.ledok.arenas_ld.util.RescueCompat.replaceEffectsForTest(RescueHookGameTests.listener(player, told));
            Runnable cleanup = () -> {
                net.ledok.arenas_ld.util.RescueCompat.replaceRefillForTest(refillBefore);
                net.ledok.arenas_ld.util.RescueCompat.replaceEffectsForTest(effectsBefore);
                DungeonRunLifecycle.exitEarly(level.getServer(), player);
                level.getServer().getPlayerList().remove(player);
                DungeonFiles.setForTest(before);
            };
            try {
                helper.assertTrue(controller.createLobby(player).isPresent(), "lobby created");
                controller.toggleReady(player);
                net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(player, controller);
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            DungeonRun run = controller.getActiveRuns().get(dbs.getBlockPos());
            check(helper, cleanup, run != null, "the file dungeon run starts");
            // 4.63.0: a doors file runs as before (no proximity progress, pays as usual).
            check(helper, cleanup, run.proximity() == null && !run.testNoPayout(), "a doors run");
            BlockState way = level.getBlockState(helper.absolutePos(ENTRANCE_DOOR));
            check(helper, cleanup, !way.getValue(PhaseBlock.SOLID) && way.getValue(PhaseBlock.ARMED),
                "the hall's way in opens armed: " + way);
            check(helper, cleanup, level.getBlockState(helper.absolutePos(MIDDLE_DOOR)).getValue(PhaseBlock.SOLID),
                "the doorway to the throne stays shut");

            // The entrance is on the way in, so the party stands in the door at once (a test player has no client
            // to walk with): that locks it into the hall and teleports it to the hall's respawn point.
            whenTrue(helper, cleanup, 40, () -> hall.getBlockPos().equals(run.currentRoomPos()), () -> "hall entered: "
                + run.currentRoomPos() + " phase " + run.phase() + " outcome " + run.outcome() + " player at "
                + player.blockPosition() + " detection " + run.entranceDetectionCache()
                + " rooms " + RoomSource.of(level, dbs).rooms(), () -> {
                check(helper, cleanup, player.blockPosition().equals(hall.getBlockPos()),
                    "at the hall's respawn point: " + player.blockPosition());
                whenTrue(helper, cleanup, 120, () -> hall.isActivated() && hall.getAliveMobs().size() == 1,
                    () -> "the hall's zombie spawns: " + hall.getAliveMobs(), () -> {
                    check(helper, cleanup, refills[0] == 0, "no relic charges back in the hall: " + refills[0]);
                    Entity zombie = level.getEntity(hall.getAliveMobs().iterator().next());
                    check(helper, cleanup, zombie != null && zombie.blockPosition().closerThan(helper.absolutePos(ANCHOR.offset(0, 0, 4)), 1.5),
                        "one block above its spawn: " + (zombie == null ? null : zombie.blockPosition()));
                    CompoundTag saved = dbs.saveWithoutMetadata(level.registryAccess());
                    check(helper, cleanup, saved.getCompound("FileRooms").getCompound("hall").getBoolean("activated")
                        && saved.getString("DungeonFile").equals(fileId.toString()), "the boss spawner saves the room: " + saved);
                    zombie.kill();

                    // Cleared: the doorway opens fully and the throne (auto start) starts at once.
                    whenTrue(helper, cleanup, 60, () -> throne.getBlockPos().equals(run.currentRoomPos()),
                        () -> "the throne starts: " + run.currentRoomPos() + " cleared " + run.clearedRooms(), () -> {
                        BlockState middle = level.getBlockState(helper.absolutePos(MIDDLE_DOOR));
                        check(helper, cleanup, !middle.getValue(PhaseBlock.SOLID) && !middle.getValue(PhaseBlock.ARMED),
                            "the doorway is fully open: " + middle);
                        check(helper, cleanup, run.isRoomCleared(hall.getBlockPos()), "the hall is cleared");
                        check(helper, cleanup, refills[0] == 1, "relic charges back at the boss room: " + refills[0]);
                        whenTrue(helper, cleanup, 120, () -> throne.getBossMobs().size() == 1,
                            () -> "the throne's boss spawns: " + throne.getAliveMobs(), () -> {
                            level.getEntity(throne.getBossMobs().iterator().next()).kill();
                            whenTrue(helper, cleanup, 60, () -> run.outcome() == DungeonOutcome.WIN,
                                () -> "the run is won: " + run.outcome(), () -> {
                                check(helper, cleanup, refills[0] == 1, "only once: " + refills[0]);
                                check(helper, cleanup, told.equals(java.util.List.of("run_over")), "the effects hear of the win: " + told);
                                cleanup.run();
                                helper.succeed();
                            });
                        });
                    });
                });
            });
        });
    }

    /**
     * 4.59.0 START button: a file with {@code startButton} keeps the hall's way in closed at run start and shows every
     * party member the START prompt (through a registered provider); a press (any member) starts the hall's countdown,
     * the way in opens fully with its first wave, and nobody is teleported or locked in.
     */
    public static void startButtonRun(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(CONTROLLER, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(ENTRANCE_DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(MIDDLE_DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(ANCHOR.offset(0, -1, 4), net.minecraft.world.level.block.Blocks.STONE);
        helper.setBlock(ANCHOR.offset(5, -1, 6), net.minecraft.world.level.block.Blocks.STONE);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            DungeonControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation fileId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_start_" + suffix);
            DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
                FILE.replace("\"startRoom\"", "\"startButton\": true, \"startRoom\""))).getOrThrow();
            helper.assertTrue(file.startButton(), "the file asks for the START button");
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> before = DungeonFiles.all();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> with = new HashMap<>(before);
            with.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test", file, null));
            DungeonFiles.setForTest(with);
            dbs.setDungeonFileId(fileId);
            BlockPos entrance = helper.absolutePos(HOME);
            dbs.setEntrancePosition(entrance, level.dimension());
            FileRoom hall = dbs.fileDungeon().room("hall");

            java.util.List<net.ledok.arenas_ld.api.ArenasApi.Prompt> shown = new java.util.concurrent.CopyOnWriteArrayList<>();
            java.util.List<ResourceLocation> hidden = new java.util.concurrent.CopyOnWriteArrayList<>();
            var oldProvider = net.ledok.arenas_ld.api.ArenasApi.promptProvider();
            ServerPlayer[] self = new ServerPlayer[1];
            net.ledok.arenas_ld.api.ArenasApi.setPromptProvider(new net.ledok.arenas_ld.api.ArenasApi.PromptProvider() {
                public boolean isSupported(ServerPlayer p) { return true; }
                public boolean show(ServerPlayer p, net.ledok.arenas_ld.api.ArenasApi.Prompt prompt) {
                    if (p == self[0]) shown.add(prompt);
                    return true;
                }
                public void hide(ServerPlayer p, ResourceLocation id) { if (p == self[0]) hidden.add(id); }
            });
            helper.assertTrue(ActivityRegistry.changeId(controller, "arenas_ld:gt_start_run_" + suffix) == null, "test id");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(HOME.offset(0, 0, 1)));
            self[0] = player;
            Runnable cleanup = () -> {
                net.ledok.arenas_ld.api.ArenasApi.setPromptProvider(oldProvider);
                DungeonRunLifecycle.exitEarly(level.getServer(), player);
                level.getServer().getPlayerList().remove(player);
                DungeonFiles.setForTest(before);
            };
            try {
                helper.assertTrue(controller.createLobby(player).isPresent(), "lobby created");
                controller.toggleReady(player);
                net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(player, controller);
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            DungeonRun run = controller.getActiveRuns().get(dbs.getBlockPos());
            check(helper, cleanup, run != null && run.startButton() == DungeonRun.START_WAITING, "the run waits for START");
            check(helper, cleanup, level.getBlockState(helper.absolutePos(ENTRANCE_DOOR)).getValue(PhaseBlock.SOLID),
                "the hall's way in stays closed");
            whenTrue(helper, cleanup, 40, () -> !shown.isEmpty(), () -> "the START prompt is shown", () -> {
                var prompt = shown.getFirst();
                check(helper, cleanup, prompt.enabled() && prompt.id().getPath().startsWith("dungeon_start/"),
                    "an enabled START prompt: " + prompt);
                check(helper, cleanup, run.currentRoomPos() == null, "no room starts before the press");
                net.ledok.arenas_ld.api.ArenasApi.promptPressed(player, prompt.id());
                check(helper, cleanup, run.startButton() == DungeonRun.START_COUNTDOWN
                    && hall.getBlockPos().equals(run.currentRoomPos()), "the press starts the hall's countdown");
                check(helper, cleanup, hidden.contains(prompt.id()), "the prompt is hidden");
                check(helper, cleanup, !DungeonRunLifecycle.pressStart(player), "a second press does nothing");
                check(helper, cleanup, level.getBlockState(helper.absolutePos(ENTRANCE_DOOR)).getValue(PhaseBlock.SOLID),
                    "the way in stays closed during the countdown");
                whenTrue(helper, cleanup, 120, hall::isActivated, () -> "the hall starts after the countdown", () -> {
                    BlockState way = level.getBlockState(helper.absolutePos(ENTRANCE_DOOR));
                    check(helper, cleanup, !way.getValue(PhaseBlock.SOLID) && !way.getValue(PhaseBlock.ARMED),
                        "the way in is fully open: " + way);
                    check(helper, cleanup, run.startButton() == DungeonRun.START_NONE, "the START state is done");
                    check(helper, cleanup, player.blockPosition().equals(entrance),
                        "nobody is teleported: " + player.blockPosition() + " vs entrance " + entrance);
                    cleanup.run();
                    helper.succeed();
                });
            });
        });
    }

    private static void check(GameTestHelper helper, Runnable cleanup, boolean ok, String what) {
        if (!ok) {
            cleanup.run();
            helper.fail(what);
        }
    }

    /** Runs {@code then} on the first tick {@code ready} holds, failing (after cleanup) after {@code ticks} ticks. */
    private static void whenTrue(GameTestHelper helper, Runnable cleanup, int ticks, BooleanSupplier ready,
                                 Supplier<String> what, Runnable then) {
        if (ready.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            String state = what.get();
            cleanup.run();
            helper.fail("timed out waiting: " + state);
        } else {
            helper.runAfterDelay(1, () -> whenTrue(helper, cleanup, ticks - 1, ready, what, then));
        }
    }

    /** A survival test player (the mock player counts as creative). */
    private static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos at) {
        var level = helper.getLevel();
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(
            new com.mojang.authlib.GameProfile(UUID.randomUUID(), "ald_gt_" + UUID.randomUUID().toString().substring(0, 8)),
            false);
        ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
            net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE, 20 * 600, 4, false, false));
        return player;
    }
}
