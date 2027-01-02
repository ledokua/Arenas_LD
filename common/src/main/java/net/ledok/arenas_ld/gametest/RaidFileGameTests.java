package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.block.entity.PhaseBlockEntity;
import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.file.RaidFile;
import net.ledok.arenas_ld.raid.file.RaidFileCheck;
import net.ledok.arenas_ld.raid.file.RaidFiles;
import net.ledok.arenas_ld.raid.file.RaidLegacyDoors;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.run.RaidSource;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 4.56.0 raid files: a raid spawner linked to a file runs the file's boss, entrance and respawns, not its own setup.
 * A linked file that isn't loaded refuses the start; a /reload during a run doesn't move its entrance; the arena box
 * drives the chunk preload; the instance's own setup is listed as different from the file; a legacy raid door watching
 * the spawner is found.
 */
public final class RaidFileGameTests {
    private static final BlockPos CONTROLLER = new BlockPos(1, 1, 1);
    private static final BlockPos SPAWNER = new BlockPos(6, 1, 6);
    private static final BlockPos DOOR = new BlockPos(1, 1, 8);

    private RaidFileGameTests() {
    }

    public static void fileRaid(GameTestHelper helper) {
        helper.setBlock(CONTROLLER, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.setBlock(DOOR, BlockRegistry.PHASE_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation activity = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidfile_" + suffix);
            ResourceLocation fileId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidfile_" + suffix);
            ResourceLocation missing = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidfile_missing_" + suffix);
            helper.assertTrue(ActivityRegistry.changeId(controller, activity.toString()) == null, "test id set");
            BlockPos anchor = helper.absolutePos(SPAWNER);
            spawner.setMobId("minecraft:zombie");
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(6, 1, 2)), level.dimension());
            helper.assertTrue(controller.addInstance(anchor, level.dimension()), "instance linked");

            // The legacy door: an old Linker main block that watches this spawner.
            PhaseBlockEntity door = helper.getBlockEntity(DOOR);
            door.setIsMain(true);
            door.addWatchedSpawnerOffset(anchor.subtract(helper.absolutePos(DOOR)));
            List<RaidLegacyDoors.Door> doors = RaidLegacyDoors.find(level, anchor, 1);
            helper.assertTrue(doors.equals(List.of(new RaidLegacyDoors.Door(helper.absolutePos(DOOR), 1))),
                "the legacy door is found: " + doors);
            door.setIsMain(false);

            RaidFile file = new RaidFile(Optional.of(activity),
                Optional.of(new DungeonFile.Box(new BlockPos(-5, -1, -5), new BlockPos(5, 4, 5))),
                new BlockPos(0, 0, -3), List.of(new BlockPos(3, 0, 0)),
                new DungeonFile.Spawn(BlockPos.ZERO, "minecraft:snow_golem", 0, List.of(new BlockPos(0, 0, 3)), 1,
                    List.of(), new EquipmentData(), "{NoAI:1b}", 100, "", true, false));
            List<String> differs = RaidFileCheck.differences(file, spawner);
            helper.assertTrue(differs.containsAll(List.of("mob", "boss_position", "entrance", "respawns")),
                "the spawner's own setup differs from the file: " + differs);

            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> before = RaidFiles.FILES.all();
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> with = new HashMap<>(before);
            with.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test", file, null));
            RaidFiles.FILES.setForTest(with);

            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            InstanceKey key = new InstanceKey(level.dimension(), anchor);
            try {
                // A linked file that isn't loaded: no run.
                spawner.setRaidFileId(missing);
                helper.assertTrue(RaidSource.of(level, anchor) instanceof RaidSource.MissingFile m && m.unavailable() != null,
                    "a missing file is reported");
                helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player), "lobby ready");
                controller.startRaid(player);
                helper.assertTrue(controller.getActiveRuns().isEmpty(), "no run starts on a missing file");

                // The real file.
                spawner.setRaidFileId(fileId);
                RaidSource source = RaidSource.of(level, anchor);
                helper.assertTrue(source instanceof RaidSource.File, "the file is the source: " + source);
                helper.assertTrue(source.entrance().equals(anchor.offset(0, 0, -3)), "the file's entrance");
                var preload = RaidRunLifecycle.preloadChunks(level, anchor, 0);
                helper.assertTrue(preload.contains(new net.ledok.arenas_ld.util.RunPreparation.HeldChunk(level.dimension(),
                        new ChunkPos(anchor.offset(-5, 0, -5))))
                    && preload.contains(new net.ledok.arenas_ld.util.RunPreparation.HeldChunk(level.dimension(),
                        new ChunkPos(anchor.offset(5, 0, 5)))), "the arena box's chunks are preloaded: " + preload);

                controller.startRaid(player);
                RaidRun run = controller.getActiveRuns().get(key);
                helper.assertTrue(run != null && run.bossUuid() != null, "the raid starts with the file");
                Entity boss = level.getEntity(run.bossUuid());
                helper.assertTrue(boss != null && boss.getType() == EntityType.SNOW_GOLEM, "the file's boss: " + boss);
                helper.assertTrue(boss.blockPosition().equals(anchor.offset(0, 0, 3)),
                    "the boss at the file's spot: " + boss.blockPosition());
                helper.assertTrue(player.blockPosition().equals(anchor.offset(0, 0, -3)),
                    "the party lands at the file's entrance: " + player.blockPosition());

                // A /reload during the run: the run keeps the file it started with.
                Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> moved = new HashMap<>(with);
                moved.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test",
                    file.withEntrance(new BlockPos(0, 0, -4)), null));
                RaidFiles.FILES.setForTest(moved);
                helper.assertTrue(RaidSource.of(level, anchor).entrance().equals(anchor.offset(0, 0, -3)),
                    "the running raid keeps its entrance");

                helper.assertTrue(ArenasApi.forceEnd(server, activity, new ArenasApi.InstanceRef(level.dimension(), anchor)) == null,
                    "staff end the raid");
                ArenasApi.forceEnd(server, activity, null);
                helper.assertTrue(controller.getActiveRuns().isEmpty(), "no raid left");
                helper.assertTrue(RaidSource.of(level, anchor).entrance().equals(anchor.offset(0, 0, -4)),
                    "after the run, the reloaded file is used");
            } finally {
                spawner.setRaidFileId(null);
                RaidFiles.FILES.setForTest(before);
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /**
     * 4.60.0 raid START button: a raid file with startButton brings the party in without the boss and shows START; a
     * press (any member) counts down 3 s, then the boss spawns at the file's spot.
     */
    public static void startButtonRaid(GameTestHelper helper) {
        helper.setBlock(CONTROLLER, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation activity = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidstart_" + suffix);
            helper.assertTrue(ActivityRegistry.changeId(controller, activity.toString()) == null, "test id set");
            BlockPos anchor = helper.absolutePos(SPAWNER);
            helper.assertTrue(controller.addInstance(anchor, level.dimension()), "instance linked");
            RaidFile file = new RaidFile(Optional.of(activity), Optional.empty(), new BlockPos(0, 0, -3), List.of(),
                new DungeonFile.Spawn(BlockPos.ZERO, "minecraft:snow_golem", 0, List.of(new BlockPos(0, 0, 3)), 1,
                    List.of(), new EquipmentData(), "{NoAI:1b}", 100, "", true, false), true);
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> before = RaidFiles.FILES.all();
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> with = new HashMap<>(before);
            with.put(activity, new ActivityFiles.Entry<>(activity, ActivityFiles.Source.CONFIG, "test", file, null));
            RaidFiles.FILES.setForTest(with);
            spawner.setRaidFileId(activity);

            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            List<net.ledok.arenas_ld.api.ArenasApi.Prompt> shown = new java.util.concurrent.CopyOnWriteArrayList<>();
            var oldProvider = net.ledok.arenas_ld.api.ArenasApi.promptProvider();
            net.ledok.arenas_ld.api.ArenasApi.setPromptProvider(new net.ledok.arenas_ld.api.ArenasApi.PromptProvider() {
                public boolean isSupported(ServerPlayer p) { return true; }
                public boolean show(ServerPlayer p, net.ledok.arenas_ld.api.ArenasApi.Prompt prompt) {
                    if (p == player) shown.add(prompt);
                    return true;
                }
                public void hide(ServerPlayer p, ResourceLocation id) { }
            });
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            InstanceKey key = new InstanceKey(level.dimension(), anchor);
            Runnable cleanup = () -> {
                ArenasApi.forceEnd(server, activity, new ArenasApi.InstanceRef(level.dimension(), anchor));
                ArenasApi.forceEnd(server, activity, null);
                net.ledok.arenas_ld.api.ArenasApi.setPromptProvider(oldProvider);
                spawner.setRaidFileId(null);
                RaidFiles.FILES.setForTest(before);
                server.getPlayerList().remove(player);
            };
            try {
                helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player)
                    && controller.startRaid(player), "the raid starts");
                RaidRun run = controller.getActiveRuns().get(key);
                helper.assertTrue(run != null && run.bossUuid() == null && run.startButton() == RaidRun.START_WAITING,
                    "the party is in and the boss waits for START: " + (run == null ? null : run.bossUuid()));
                helper.assertTrue(player.blockPosition().equals(anchor.offset(0, 0, -3)), "at the file's entrance");
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            RaidRun run = controller.getActiveRuns().get(key);
            helper.runAfterDelay(25, () -> {
                try {
                    helper.assertTrue(!shown.isEmpty() && shown.getFirst().id().getPath().startsWith("raid_start/"),
                        "START is shown: " + shown);
                    helper.assertTrue(controller.getActiveRuns().get(key) == run && run.bossUuid() == null,
                        "no boss and no loss while waiting");
                    ArenasApi.promptPressed(player, shown.getFirst().id());
                    helper.assertTrue(run.startButton() == RaidRun.START_COUNTDOWN, "the press starts the countdown");
                    helper.assertTrue(!RaidRunLifecycle.pressStart(player), "a second press does nothing");
                    // Audit 2027-01-02, L14: deaths before the press took time off, and one member has left.
                    set(run, "setTimerTicks", int.class, 100);
                    set(run, "addParticipant", RunParticipant.class, new RunParticipant(UUID.randomUUID(), "left",
                        RunParticipant.ParticipantStatus.REMOVED, 0L, 0));
                } catch (RuntimeException e) {
                    cleanup.run();
                    throw e;
                }
                helper.runAfterDelay(80, () -> {
                    try {
                        helper.assertTrue(run.startButton() == RaidRun.START_NONE && run.bossUuid() != null,
                            "the boss spawned after the countdown");
                        Entity boss = level.getEntity(run.bossUuid());
                        helper.assertTrue(boss != null && boss.getType() == EntityType.SNOW_GOLEM
                            && boss.blockPosition().equals(anchor.offset(0, 0, 3)), "the file's boss at its spot: " + boss);
                        helper.assertTrue(controller.getActiveRuns().get(key) == run, "the raid goes on");
                        helper.assertTrue(run.timerTicks() > run.resolvedTierConfig().raidTimeSeconds() * 20 - 100,
                            "the full time from the press on: " + run.timerTicks());
                        double alone = 4.0 * run.resolvedTierConfig().healthMultiplier();
                        helper.assertTrue(Math.abs(((net.minecraft.world.entity.LivingEntity) boss).getMaxHealth() - alone) < 0.01,
                            "the boss is made for one player: " + ((net.minecraft.world.entity.LivingEntity) boss).getMaxHealth());
                    } finally {
                        cleanup.run();
                    }
                    helper.succeed();
                });
            });
        });
    }

    /** Audit M11: nobody presses START in time: the raid is lost without a boss, and the time waited is saved. */
    public static void startWaitRunsOut(GameTestHelper helper) {
        helper.setBlock(CONTROLLER, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            ResourceLocation activity = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidwait_"
                + UUID.randomUUID().toString().substring(0, 8));
            helper.assertTrue(ActivityRegistry.changeId(controller, activity.toString()) == null, "test id set");
            BlockPos anchor = helper.absolutePos(SPAWNER);
            helper.assertTrue(controller.addInstance(anchor, level.dimension()), "instance linked");
            RaidFile file = new RaidFile(Optional.of(activity), Optional.empty(), new BlockPos(0, 0, -3), List.of(),
                new DungeonFile.Spawn(BlockPos.ZERO, "minecraft:snow_golem", 0, List.of(new BlockPos(0, 0, 3)), 1,
                    List.of(), new EquipmentData(), "{NoAI:1b}", 100, "", true, false), true);
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> before = RaidFiles.FILES.all();
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> with = new HashMap<>(before);
            with.put(activity, new ActivityFiles.Entry<>(activity, ActivityFiles.Source.CONFIG, "test", file, null));
            RaidFiles.FILES.setForTest(with);
            spawner.setRaidFileId(activity);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            Runnable cleanup = () -> {
                ArenasApi.forceEnd(server, activity, null);
                ArenasApi.forceEnd(server, activity, null);
                spawner.setRaidFileId(null);
                RaidFiles.FILES.setForTest(before);
                server.getPlayerList().remove(player);
            };
            RaidRun run;
            int limit = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().raid_start_wait_seconds * 20;
            try {
                helper.assertTrue(limit == 6000, "5 minutes by default: " + limit);
                helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player)
                    && controller.startRaid(player), "the raid starts");
                run = controller.getActiveRuns().get(new InstanceKey(level.dimension(), anchor));
                helper.assertTrue(run != null && run.startButton() == RaidRun.START_WAITING, "it waits for START");
                run.setStartWaitTicks(limit - 15);
                var ops = level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
                RaidRun loaded = RaidRun.CODEC.parse(ops, RaidRun.CODEC.encodeStart(ops, run).getOrThrow()).getOrThrow();
                helper.assertTrue(loaded.startWaitTicks() == limit - 15, "the time waited is saved: " + loaded.startWaitTicks());
                helper.assertTrue(loaded.ownerName().equals(player.getScoreboardName()), "and who started it: " + loaded.ownerName());
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            RaidRun started = run;
            helper.runAfterDelay(8, () -> {
                if (started.outcome() != net.ledok.arenas_ld.raid.run.RaidOutcome.IN_PROGRESS) {
                    cleanup.run();
                    helper.fail("still waiting before the time is over: " + started.outcome());
                }
            });
            helper.runAfterDelay(30, () -> {
                try {
                    helper.assertTrue(started.outcome() == net.ledok.arenas_ld.raid.run.RaidOutcome.LOSS_FORCED
                        && started.phase() == net.ledok.arenas_ld.raid.run.RaidPhase.CLOSING, "lost, on the close timer: "
                        + started.outcome() + ", " + started.phase());
                    helper.assertTrue(started.bossUuid() == null, "no boss came");
                    helper.assertTrue(!RaidRunLifecycle.pressStart(player), "START does nothing any more");
                } finally {
                    cleanup.run();
                }
                helper.succeed();
            });
        });
    }

    /** The command's legacy door search, spread over ticks (4.56.1): it finds the door and reports when it's done. */
    public static void legacyDoorScan(GameTestHelper helper) {
        helper.setBlock(SPAWNER, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.setBlock(DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(DOOR.above(), BlockRegistry.PHASE_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            BlockPos anchor = helper.absolutePos(SPAWNER);
            PhaseBlockEntity door = helper.getBlockEntity(DOOR);
            door.setIsMain(true);
            door.addWatchedSpawnerOffset(anchor.subtract(helper.absolutePos(DOOR)));
            ResourceLocation raid = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_doorscan");
            List<RaidLegacyDoors.Found>[] result = new List[1];
            int[] searched = new int[1];
            helper.assertTrue(RaidLegacyDoors.startScan(List.of(new RaidLegacyDoors.Target(raid, 1, level.dimension(), anchor)),
                1, (found, count) -> {
                    result[0] = found;
                    searched[0] = count;
                }), "the scan starts");
            helper.assertTrue(result[0] == null, "nothing is searched before the next tick");
            // 9 chunks at CHUNKS_PER_TICK a tick.
            helper.succeedWhen(() -> {
                helper.assertTrue(result[0] != null, "the scan is done");
                door.setIsMain(false);
                helper.assertTrue(searched[0] == 1 && result[0].size() == 1
                    && result[0].getFirst().doors().equals(List.of(new RaidLegacyDoors.Door(helper.absolutePos(DOOR), 2))),
                    "the door (2 blocks) is found: " + result[0]);
            });
        });
    }

    /**
     * 4.57.0 Dungeon Tool file mode on a raid spawner: a click selects it, then the raid actions set the arena box,
     * the entrance and the boss spot on top of the clicked block, and toggle respawn points; a dungeon-only action
     * isn't taken. Every edit lands in the working copy.
     */
    public static void raidFileTool(GameTestHelper helper) {
        BlockPos floorA = new BlockPos(3, 0, 3);
        BlockPos floorB = new BlockPos(4, 0, 4);
        helper.setBlock(SPAWNER, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            BlockPos anchor = helper.absolutePos(SPAWNER);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_raidtool_"
                + UUID.randomUUID().toString().substring(0, 8));
            Map<ResourceLocation, ActivityFiles.Entry<RaidFile>> before = RaidFiles.FILES.all();
            ServerPlayer player = DungeonFileToolGameTests.builder(helper);
            try {
                net.ledok.arenas_ld.raid.file.RaidFileCommands.save(level.getServer(), id, new RaidFile(Optional.empty(),
                    Optional.empty(), new BlockPos(0, 1, 2), List.of(), new DungeonFile.Spawn(BlockPos.ZERO,
                    "minecraft:zombie", 0, List.of(), 1, List.of(), new EquipmentData(), "", 100, "", true, false)));
                spawner.setRaidFileId(id);
                var stack = new net.minecraft.world.item.ItemStack(net.ledok.arenas_ld.registry.ItemRegistry.DUNGEON_TOOL);
                stack.set(net.ledok.arenas_ld.registry.DataComponentRegistry.DUNGEON_TOOL_DATA,
                    net.ledok.arenas_ld.util.DungeonToolDataComponent.DEFAULT
                        .withMode(net.ledok.arenas_ld.item.DungeonToolItem.Mode.DUNGEON_FILE.ordinal()));

                click(player, level, stack, anchor);
                helper.assertTrue(data(stack).sourcePos().equals(Optional.of(anchor)), "the raid spawner is selected");
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.BOX_A);
                click(player, level, stack, helper.absolutePos(new BlockPos(0, 0, 0)));
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.BOX_B);
                click(player, level, stack, helper.absolutePos(new BlockPos(9, 5, 9)));
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.ENTRANCE);
                click(player, level, stack, helper.absolutePos(floorA));
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.RESPAWN);
                click(player, level, stack, helper.absolutePos(floorA));
                click(player, level, stack, helper.absolutePos(floorB));
                click(player, level, stack, helper.absolutePos(floorA)); // again: removed
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.BOSS);
                act(player, stack, net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.DOOR); // dungeon only: ignored
                helper.assertTrue(net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.of(data(stack).fileAction())
                    == net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action.BOSS, "a dungeon-only action isn't taken");
                click(player, level, stack, helper.absolutePos(floorB));

                RaidFile file = RaidFiles.FILES.get(id).file();
                helper.assertTrue(file.box().isPresent()
                    && file.box().get().a().equals(helper.absolutePos(BlockPos.ZERO).subtract(anchor))
                    && file.box().get().b().equals(helper.absolutePos(new BlockPos(9, 5, 9)).subtract(anchor)),
                    "the arena box: " + file.box());
                helper.assertTrue(file.entrance().equals(helper.absolutePos(floorA.above()).subtract(anchor)),
                    "the entrance on top of the clicked block: " + file.entrance());
                helper.assertTrue(file.respawns().equals(List.of(helper.absolutePos(floorB.above()).subtract(anchor))),
                    "one respawn point left: " + file.respawns());
                helper.assertTrue(file.bossPos().equals(helper.absolutePos(floorB.above()).subtract(anchor)),
                    "the boss spot: " + file.bossPos());
                helper.assertTrue(RaidFiles.FILES.get(id).source() == ActivityFiles.Source.CONFIG, "a working copy");
            } catch (java.io.IOException e) {
                throw new RuntimeException(e);
            } finally {
                spawner.setRaidFileId(null);
                RaidFiles.FILES.setForTest(before);
                level.getServer().getPlayerList().remove(player);
                try {
                    java.nio.file.Files.deleteIfExists(RaidFiles.FILES.configDir().resolve(id.getNamespace())
                        .resolve(id.getPath() + ".json"));
                } catch (java.io.IOException ignored) {
                    // the test's own file in the test server's config
                }
            }
            helper.succeed();
        });
    }

    private static net.ledok.arenas_ld.util.DungeonToolDataComponent data(net.minecraft.world.item.ItemStack stack) {
        return stack.getOrDefault(net.ledok.arenas_ld.registry.DataComponentRegistry.DUNGEON_TOOL_DATA,
            net.ledok.arenas_ld.util.DungeonToolDataComponent.DEFAULT);
    }

    private static void act(ServerPlayer player, net.minecraft.world.item.ItemStack stack,
                            net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action action) {
        net.ledok.arenas_ld.dungeon.file.DungeonFileTool.setTarget(player, stack, "", action.ordinal());
    }

    private static void click(ServerPlayer player, ServerLevel level, net.minecraft.world.item.ItemStack stack, BlockPos pos) {
        net.ledok.arenas_ld.dungeon.file.DungeonFileTool.click(player, level, pos, stack, data(stack));
    }

    private static void set(RaidRun run, String name, Class<?> type, Object value) {
        try {
            var method = RaidRun.class.getDeclaredMethod(name, type);
            method.setAccessible(true); // package-private: the run lifecycle calls these itself
            method.invoke(run, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }
}
