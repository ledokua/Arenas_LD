package net.ledok.arenas_ld.gametest;

import com.google.gson.JsonParser;
import net.ledok.arenas_ld.activity.ActivityAdmin;
import net.ledok.arenas_ld.activity.ActivityCheck;
import net.ledok.arenas_ld.activity.ActivityIndex;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.activity.InstanceCheck.Problem;
import net.ledok.arenas_ld.activity.InstanceCheck.Severity;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.activity.SettingsSnapshots;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.util.MobArenaMobData;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.config.ArenasLdConfig;
import net.ledok.arenas_ld.config.ConfigCheck;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidDifficulty;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.ConfigCopy;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.StreamSupport;

/**
 * The admin-ops commands of 4.47.0: season reset, instance list/remove/keep, the content check, the
 * config check, the admin change log, settings snapshots and restore, the reward dry run and the
 * Dungeon Tool's copy-settings paste. Commands run through the real dispatcher with a source that
 * keeps what it was told. Shared by the Fabric and NeoForge holders.
 */
public final class AdminOpsGameTests {
    private AdminOpsGameTests() {
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static ResourceLocation testId(String prefix) {
        return ResourceLocation.fromNamespaceAndPath("arenas_ld", prefix + suffix());
    }

    /** Whether {@code component} is, or holds anywhere in its arguments and siblings, the translation {@code key}. */
    private static boolean hasKey(Component component, String key) {
        if (component == null) {
            return false;
        }
        if (component.getContents() instanceof TranslatableContents t) {
            if (t.getKey().equals(key)) {
                return true;
            }
            for (Object arg : t.getArgs()) {
                if (arg instanceof Component c && hasKey(c, key)) {
                    return true;
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            if (hasKey(sibling, key)) {
                return true;
            }
        }
        return false;
    }

    /** What a command said, success and failure lines alike (the server has no translations: keys are compared). */
    private static final class Output implements CommandSource {
        final List<Component> lines = new ArrayList<>();

        @Override
        public void sendSystemMessage(Component component) {
            lines.add(component);
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        boolean has(String key) {
            return lines.stream().anyMatch(line -> hasKey(line, key));
        }

        @Override
        public String toString() {
            return lines.stream().map(line -> line.getContents() instanceof TranslatableContents t ? t.getKey()
                : line.getString()).toList().toString();
        }
    }

    /** Runs {@code command} (no slash) as an op standing at the test's origin. */
    private static Output run(GameTestHelper helper, String command) {
        return run(helper, "ald_gt_admin", command);
    }

    /** As {@link #run(GameTestHelper, String)}, as {@code actor} (per-actor state such as an armed sync preview). */
    private static Output run(GameTestHelper helper, String actor, String command) {
        Output out = new Output();
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CommandSourceStack source = new CommandSourceStack(out, Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)),
            Vec2.ZERO, level, 4, actor, Component.literal(actor), server, null);
        server.getCommands().performPrefixedCommand(source, command);
        return out;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    /** Runs {@code then} once {@code condition} holds, checking every tick; fails after {@code ticks}. */
    private static void waitFor(GameTestHelper helper, int ticks, BooleanSupplier condition, String what, Runnable then) {
        if (condition.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            helper.fail("timed out waiting: " + what);
        } else {
            helper.runAfterDelay(1, () -> waitFor(helper, ticks - 1, condition, what, then));
        }
    }

    private static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos at) {
        var level = helper.getLevel();
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(
            new com.mojang.authlib.GameProfile(UUID.randomUUID(), "ald_gt_" + suffix()), false);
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

    private static long entityCount(ServerLevel level) {
        return StreamSupport.stream(level.getAllEntities().spliterator(), false).count();
    }

    // ── season reset ─────────────────────────────────────────────────────────

    /**
     * A preview counts and clears nothing, and never drops an index entry whose controller is gone (listed as not
     * reached). Clearing empties the boards; a raid still records the next win on the emptied board. The confirm
     * itself is global (every controller on the server), so it is tested only where it must refuse
     * ({@link #instanceCommandsDuringRun}).
     */
    public static void seasonResetPreview(GameTestHelper helper) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos raidRel = new BlockPos(3, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            long now = System.currentTimeMillis();
            dungeon.addLeaderboardEntry(DifficultyTier.NORMAL, new LeaderboardEntry("ald_gt_a", 100, now));
            dungeon.addLeaderboardEntry(DifficultyTier.HARD, new LeaderboardEntry("ald_gt_b", 200, now));
            InstanceKey nowhere = new InstanceKey(level.dimension(), helper.absolutePos(new BlockPos(7, 1, 7)));
            raid.onRaidEnded(nowhere, true, RaidDifficulty.NORMAL, List.of("ald_gt_r"), 300);
            helper.assertTrue(dungeon.leaderboardEntryCount() == 2 && raid.leaderboardEntryCount() == 1, "boards filled");

            // An index entry whose block is gone (air at its position).
            ResourceLocation ghostId = testId("gt_season_ghost_");
            DungeonControllerBlockEntity ghost = new DungeonControllerBlockEntity(helper.absolutePos(new BlockPos(5, 2, 5)),
                BlockRegistry.DUNGEON_CONTROLLER_BLOCK.defaultBlockState());
            ghost.storeActivityId(ghostId);
            ghost.setLevel(level);
            ActivityRegistry.attach(ghost);
            helper.assertTrue(ActivityIndex.get(server).get(ghostId) != null, "ghost indexed");
            try {
                ActivityAdmin.SeasonReset preview = ActivityAdmin.seasonReset(server, false, false, "ald_gt_admin");
                helper.assertTrue(!preview.done() && preview.entries() >= 3 && preview.controllers() >= 2,
                    "preview counts: " + preview);
                helper.assertTrue(preview.missing().contains(ghostId), "the gone controller is not reached: " + preview);
                helper.assertTrue(ActivityIndex.get(server).get(ghostId) != null, "a preview keeps the index entry");
                helper.assertTrue(dungeon.leaderboardEntryCount() == 2 && raid.leaderboardEntryCount() == 1,
                    "a preview clears nothing");
                ActivityAdmin.SeasonReset stats = ActivityAdmin.seasonReset(server, true, false, "ald_gt_admin");
                helper.assertTrue(!stats.done() && stats.entries() == 0, "stats preview: " + stats);

                Output command = run(helper, "arenasld activity season reset leaderboards");
                helper.assertTrue(command.has("message.arenas_ld.admin.season.leaderboards_preview"),
                    "no argument is a preview: " + command);
                command = run(helper, "arenasld activity season reset stats preview");
                helper.assertTrue(command.has("message.arenas_ld.admin.season.stats_preview"), "stats preview: " + command);
                helper.assertTrue(dungeon.leaderboardEntryCount() == 2 && raid.leaderboardEntryCount() == 1,
                    "the preview commands clear nothing");

                helper.assertTrue(dungeon.clearLeaderboards() == 2 && dungeon.leaderboardEntryCount() == 0, "dungeon cleared");
                helper.assertTrue(raid.clearLeaderboards() == 1 && raid.leaderboardEntryCount() == 0, "raid cleared");
                raid.onRaidEnded(nowhere, true, RaidDifficulty.NORMAL, List.of("ald_gt_r2"), 250);
                helper.assertTrue(raid.getLeaderboardForDifficulty(RaidDifficulty.NORMAL).size() == 1,
                    "the next win lands on the emptied board");
            } finally {
                ActivityRegistry.resolve(server, ghostId); // drops the stale entry
            }
            helper.succeed();
        });
    }

    // ── instance commands while a run goes ───────────────────────────────────

    /**
     * {@code instance remove} on a running arena instance marks it, a second remove keeps the mark (the
     * controller's own removeInstance toggles), {@code keep} clears it, and a marked instance leaves when its run
     * ends. A season reset confirm is refused while the run goes and names the activity.
     */
    public static void instanceCommandsDuringRun(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            ResourceLocation id = testId("gt_inst_");
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 3)), level.dimension());
            helper.assertTrue(controller.addInstance(spawnerPos, level.dimension()), "instance linked");

            Output list = run(helper, "arenasld instance list " + id);
            helper.assertTrue(list.has("message.arenas_ld.instance.state_free"), "free before the run: " + list);

            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(new BlockPos(3, 1, 6)));
            moddedClient.accept(player);
            try {
                helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");
                list = run(helper, "arenasld instance list " + id);
                helper.assertTrue(list.has("message.arenas_ld.instance.state_running")
                    && !list.has("message.arenas_ld.instance.state_pending"), "running: " + list);

                // Season reset confirm: refused while any run goes, nothing cleared.
                ActivityAdmin.SeasonReset refused = ActivityAdmin.seasonReset(server, false, true, "ald_gt_admin");
                helper.assertTrue(!refused.done() && refused.busy().contains(id), "refused, names the activity: " + refused);
                ActivityAdmin.SeasonReset statsRefused = ActivityAdmin.seasonReset(server, true, true, "ald_gt_admin");
                helper.assertTrue(!statsRefused.done() && statsRefused.busy().contains(id), "stats refused too");
                Output season = run(helper, "arenasld activity season reset leaderboards confirm");
                helper.assertTrue(season.has("message.arenas_ld.admin.season.busy"), "the command says why: " + season);

                String where = id + " " + coords(spawnerPos);
                Output remove = run(helper, "arenasld instance remove " + where);
                helper.assertTrue(remove.has("message.arenas_ld.instance.removal_pending"), "marked: " + remove);
                Output again = run(helper, "arenasld instance remove " + where);
                helper.assertTrue(again.has("message.arenas_ld.instance.already_pending"), "already marked: " + again);
                list = run(helper, "arenasld instance list " + id);
                helper.assertTrue(list.has("message.arenas_ld.instance.state_pending"), "a second remove keeps the mark: " + list);

                Output keep = run(helper, "arenasld instance keep " + where);
                helper.assertTrue(keep.has("message.arenas_ld.instance.kept"), "kept: " + keep);
                list = run(helper, "arenasld instance list " + id);
                helper.assertTrue(!list.has("message.arenas_ld.instance.state_pending"), "the mark is gone: " + list);
                Output keepAgain = run(helper, "arenasld instance keep " + where);
                helper.assertTrue(keepAgain.has("message.arenas_ld.instance.not_pending"), "nothing to keep: " + keepAgain);
                helper.assertTrue(controller.getInstances().size() == 1, "keep never removes");

                helper.assertTrue(run(helper, "arenasld instance remove " + where)
                    .has("message.arenas_ld.instance.removal_pending"), "marked again");
                helper.assertTrue(ArenasApi.forceEnd(server, id, null) == null, "staff end the run");
                ArenasApi.forceEnd(server, id, null); // a closing run is closed at once
                helper.assertTrue(controller.getInstances().isEmpty(), "the marked instance left with its run: "
                    + controller.getInstances());
            } finally {
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    // ── instance sync ────────────────────────────────────────────────────────

    /**
     * {@code instance diff} / {@code sync} / {@code sync undo} on an arena with three instances: diff is read-only,
     * a confirm needs a fresh preview and re-plans, the sync deep-copies the mob list, the undo restores config but
     * keeps positions edited since, and a copy with a run on it (or marked for removal) is skipped untouched.
     */
    public static void instanceSync(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        List<BlockPos> spawnerRels = List.of(new BlockPos(5, 1, 3), new BlockPos(5, 1, 5), new BlockPos(5, 1, 7));
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        spawnerRels.forEach(rel -> helper.setBlock(rel, BlockRegistry.ARENA_SPAWNER_BLOCK));
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ResourceLocation id = testId("gt_sync_");
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            List<ArenaSpawnerBlockEntity> spawners = new ArrayList<>();
            for (BlockPos rel : spawnerRels) {
                ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(rel);
                spawner.setEntrancePosition(helper.absolutePos(rel.west()), level.dimension());
                helper.assertTrue(controller.addInstance(helper.absolutePos(rel), level.dimension()), "instance linked");
                spawners.add(spawner);
            }
            // Instance numbers follow the controller's list, as in /arenasld instance list.
            List<BlockPos> order = controller.getInstances().stream().map(ArenaControllerBlockEntity.ArenaInstanceState::spawnerPos).toList();
            List<ArenaSpawnerBlockEntity> byNumber = order.stream()
                .map(pos -> (ArenaSpawnerBlockEntity) level.getBlockEntity(pos)).toList();
            ArenaSpawnerBlockEntity first = byNumber.get(0);
            ArenaSpawnerBlockEntity second = byNumber.get(1);
            ArenaSpawnerBlockEntity third = byNumber.get(2);
            String actor = "ald_gt_sync_" + suffix();

            Output inSync = run(helper, actor, "arenasld instance diff " + id);
            helper.assertTrue(inSync.has("message.arenas_ld.instance.sync.nothing"), "fresh copies are in sync: " + inSync);

            int oldRadius = second.getBattleRadius();
            int newRadius = oldRadius == 40 ? 41 : 40;
            first.setBattleRadius(newRadius);
            MobArenaMobData mob = new MobArenaMobData();
            mob.mobId = "minecraft:husk";
            mob.weight = 7;
            first.setMobs(List.of(mob));

            Output diff = run(helper, actor, "arenasld instance diff " + id);
            helper.assertTrue(diff.has("message.arenas_ld.instance.sync.block")
                && diff.has("message.arenas_ld.dungeon_tool.copy.part.battle_area")
                && diff.has("message.arenas_ld.dungeon_tool.copy.part.mobs")
                && diff.has("message.arenas_ld.instance.sync.footer_diff"), "diff names the parts: " + diff);
            helper.assertTrue(second.getBattleRadius() == oldRadius && second.getMobs().isEmpty(), "diff writes nothing");

            Output unarmed = run(helper, actor, "arenasld instance sync " + id + " 1 confirm");
            helper.assertTrue(unarmed.has("message.arenas_ld.instance.sync.not_previewed"), "confirm needs a preview: " + unarmed);
            Output undoNone = run(helper, actor, "arenasld instance sync undo");
            helper.assertTrue(undoNone.has("message.arenas_ld.instance.sync.undo.none"), "nothing to undo yet: " + undoNone);

            // A preview, then a change to another part before the confirm: nothing is written, the new plan is armed.
            Output preview = run(helper, actor, "arenasld instance sync " + id + " 1");
            helper.assertTrue(preview.has("message.arenas_ld.instance.sync.footer_preview"), "preview armed: " + preview);
            first.setWaveTimer(first.getWaveTimer() + 7);
            Output stale = run(helper, actor, "arenasld instance sync " + id + " 1 confirm");
            helper.assertTrue(stale.has("message.arenas_ld.instance.sync.changed_since")
                && stale.has("message.arenas_ld.instance.sync.footer_preview"), "changed since the preview: " + stale);
            helper.assertTrue(second.getBattleRadius() == oldRadius, "a stale confirm writes nothing");

            Output done = run(helper, actor, "arenasld instance sync " + id + " 1 confirm");
            helper.assertTrue(done.has("message.arenas_ld.instance.sync.done"), "synced: " + done);
            // End the sync's edit bursts now: the undo below by the same actor would otherwise merge into them and
            // leave only the net change in the log.
            AdminLog.flushAll();
            for (ArenaSpawnerBlockEntity copy : List.of(second, third)) {
                helper.assertTrue(copy.getBattleRadius() == newRadius && copy.getWaveTimer() == first.getWaveTimer(),
                    "the copy took the setup");
                helper.assertTrue(copy.getMobs().size() == 1 && "minecraft:husk".equals(copy.getMobs().get(0).mobId)
                    && copy.getMobs().get(0) != first.getMobs().get(0), "the mob list is a deep copy");
                helper.assertTrue(copy.getAbsoluteEntrancePos().equals(copy.getBlockPos().west()), "positions stay the copy's own");
            }
            second.getMobs().get(0).weight = 3;
            helper.assertTrue(first.getMobs().get(0).weight == 7, "editing the copy leaves the source alone");
            Output after = run(helper, actor, "arenasld instance diff " + id);
            helper.assertTrue(after.has("message.arenas_ld.instance.sync.block")
                && after.has("message.arenas_ld.dungeon_tool.copy.part.mobs")
                && !after.has("message.arenas_ld.dungeon_tool.copy.part.battle_area"), "only the edited mob differs: " + after);

            // Undo: config back, a position edited since the sync kept.
            BlockPos respawn = new BlockPos(0, 0, 2);
            second.addRespawnPointOffset(respawn);
            Output undo = run(helper, actor, "arenasld instance sync undo");
            helper.assertTrue(undo.has("message.arenas_ld.instance.sync.undo.done"), "undone: " + undo);
            helper.assertTrue(second.getBattleRadius() == oldRadius && second.getMobs().isEmpty()
                && third.getBattleRadius() == oldRadius, "the config is restored");
            helper.assertTrue(second.getRespawnPointOffsets().contains(respawn), "the respawn point added since stays");

            AdminLog.flushAll();
            AtomicReference<List<AdminLog.Entry>> read = new AtomicReference<>();
            AdminLog.read(server, entry -> actor.equals(entry.actor), 20, read::set);
            waitFor(helper, 60, () -> read.get() != null, "the log read", () -> {
                List<AdminLog.Entry> entries = read.get();
                helper.assertTrue(entries.stream().anyMatch(e -> "action".equals(e.kind) && "instance_sync".equals(e.key)),
                    "one action line: " + describe(entries));
                helper.assertTrue(entries.stream().anyMatch(e -> "edit".equals(e.kind) && e.via != null
                    && e.via.contains("instance_sync") && changed(e, "battleRadius", null, // a default value isn't saved, so "old" may be absent
                    String.valueOf(newRadius))), "per-block old → new values: " + describe(entries));
                syncWithRun(helper, moddedClient, controller, id, actor, byNumber, oldRadius);
            });
        });
    }

    /** The second half of {@link #instanceSync}: a copy with a run on it, then marked for removal, is skipped. */
    private static void syncWithRun(GameTestHelper helper, Consumer<ServerPlayer> moddedClient,
                                    ArenaControllerBlockEntity controller, ResourceLocation id, String actor,
                                    List<ArenaSpawnerBlockEntity> byNumber, int oldRadius) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = survivalPlayer(helper, helper.absolutePos(new BlockPos(3, 1, 6)));
        moddedClient.accept(player);
        try {
            helper.assertTrue(controller.createLobby(player) && controller.startRun(player), "the run starts");
            int running = -1;
            for (int i = 0; i < byNumber.size(); i++) {
                InstanceKey key = new InstanceKey(helper.getLevel().dimension(), byNumber.get(i).getBlockPos());
                if (controller.getActiveRuns().containsKey(key)) {
                    running = i;
                }
            }
            helper.assertTrue(running >= 0, "a run holds one instance");
            int from = running == 0 ? 2 : 1; // any other instance
            ArenaSpawnerBlockEntity source = byNumber.get(from - 1);
            ArenaSpawnerBlockEntity busy = byNumber.get(running);
            ArenaSpawnerBlockEntity free = byNumber.get(3 - running - (from - 1));
            int radius = oldRadius == 50 ? 51 : 50;
            source.setBattleRadius(radius);
            int busyRadius = busy.getBattleRadius(); // instance 1 still has the first sync's value

            Output preview = run(helper, actor, "arenasld instance sync " + id + " " + from);
            helper.assertTrue(preview.has("message.arenas_ld.instance.sync.skip.running"), "the running copy is skipped: " + preview);
            String where = id + " " + coords(busy.getBlockPos());
            helper.assertTrue(run(helper, "arenasld instance remove " + where)
                .has("message.arenas_ld.instance.removal_pending"), "the running copy is marked");
            Output marked = run(helper, actor, "arenasld instance diff " + id + " " + from);
            helper.assertTrue(marked.has("message.arenas_ld.instance.sync.skip.pending"), "a marked copy is skipped: " + marked);
            // The armed preview's plan is the same (only the free copy changes), so the confirm writes it.
            Output done = run(helper, actor, "arenasld instance sync " + id + " " + from + " confirm");
            helper.assertTrue(done.has("message.arenas_ld.instance.sync.done"), "synced the free copy: " + done);
            helper.assertTrue(free.getBattleRadius() == radius, "the free copy took the setup");
            helper.assertTrue(busy.getBattleRadius() == busyRadius, "the running copy is untouched");
            helper.assertTrue(run(helper, "arenasld instance keep " + where).has("message.arenas_ld.instance.kept"), "kept");
            ArenasApi.forceEnd(server, id, null);
            ArenasApi.forceEnd(server, id, null); // a closing run is closed at once
        } finally {
            server.getPlayerList().remove(player);
        }
        helper.succeed();
    }

    // ── content check ────────────────────────────────────────────────────────

    /** {@code activity check}: loot tables, reward commands, mobs and SNBT are judged, and nothing is spawned. */
    public static void activityContentCheck(GameTestHelper helper) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos raidRel = new BlockPos(3, 1, 1);
        BlockPos arenaRel = new BlockPos(5, 1, 1);
        BlockPos arenaSpawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(arenaSpawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            ArenaSpawnerBlockEntity arenaSpawner = helper.getBlockEntity(arenaSpawnerRel);

            dungeon.setTierConfig(DifficultyTier.EASY, new TierConfig(1, 1, "", 600, true, 0L, 100));
            dungeon.setTierConfig(DifficultyTier.NORMAL, new TierConfig(1, 1, "arenas_ld:gt/no_such_table", 600, true, 0L, 100));
            dungeon.setTierConfig(DifficultyTier.HARD, new TierConfig(1, 1, "minecraft:chests/simple_dungeon", 600, true, 0L, 100));
            dungeon.setTierConfig(DifficultyTier.NIGHTMARE, new TierConfig(1, 1, "", 600, true, 0L, 100,
                List.of("give @dungeonplayer minecraft:diamond 1", "give @dungeonplayer notanitem", "notacommand foo", "give")));

            MobArenaMobData arrow = new MobArenaMobData("minecraft:arrow", List.of(), new EquipmentData(), 10, 1, 5, false);
            MobArenaMobData unknown = new MobArenaMobData("foo:bar", List.of(), new EquipmentData(), 10, 1, 5, false);
            MobArenaMobData badNbt = new MobArenaMobData("minecraft:husk", List.of(), new EquipmentData(), 10, 1, 5, false);
            badNbt.nbt = "{Size:";
            arenaSpawner.setMobs(List.of(arrow, unknown, badNbt));
            helper.assertTrue(arena.addInstance(helper.absolutePos(arenaSpawnerRel), level.dimension()), "arena instance");

            long entitiesBefore = entityCount(level);
            ActivityCheck.Report report = ActivityCheck.check(server, dungeon.activityId(), false);
            helper.assertTrue(report != null, "dungeon report");
            List<Problem> problems = report.problems();
            helper.assertTrue(has(problems, Severity.ERROR, "message.arenas_ld.check.loot_missing"), "missing table: " + keys(problems));
            helper.assertTrue(has(problems, Severity.WARNING, "message.arenas_ld.check.no_run_level"), "no level_N: " + keys(problems));
            helper.assertTrue(has(problems, Severity.WARNING, "message.arenas_ld.check.tier_no_loot"), "no loot: " + keys(problems));
            helper.assertTrue(has(problems, Severity.WARNING, "message.arenas_ld.check.no_instances"), "no instances: " + keys(problems));
            helper.assertTrue(has(problems, Severity.WARNING, "message.arenas_ld.check.command_bad_player"),
                "a per-player command that fails is a warning: " + keys(problems));
            helper.assertTrue(commandsFlagged(problems).containsAll(List.of("give @dungeonplayer notanitem", "notacommand foo", "give"))
                && !commandsFlagged(problems).contains("give @dungeonplayer minecraft:diamond 1"),
                "the right commands are flagged: " + commandsFlagged(problems));
            helper.assertTrue(problems.stream().filter(p -> hasKey(p.message(), "message.arenas_ld.check.command_bad"))
                .allMatch(p -> p.severity() == Severity.ERROR), "a bad server command is an error");
            helper.assertTrue(problems.get(0).severity() == Severity.ERROR, "errors first");

            ActivityCheck.Report arenaReport = ActivityCheck.check(server, arena.activityId(), true);
            helper.assertTrue(arenaReport != null && arenaReport.instances() == 1, "arena report");
            List<Problem> arenaProblems = arenaReport.problems();
            helper.assertTrue(has(arenaProblems, Severity.ERROR, "message.arenas_ld.check.mob_not_living"), "arrow: " + keys(arenaProblems));
            helper.assertTrue(has(arenaProblems, Severity.ERROR, "message.arenas_ld.check.mob_unknown"), "foo:bar: " + keys(arenaProblems));
            helper.assertTrue(has(arenaProblems, Severity.ERROR, "message.arenas_ld.check.nbt_bad"), "bad SNBT: " + keys(arenaProblems));
            helper.assertTrue(!arenaReport.outline().isEmpty(), "full adds an outline");
            helper.assertTrue(ActivityCheck.check(server, raid.activityId(), false) != null, "raid report");
            helper.assertTrue(entityCount(level) == entitiesBefore, "the check spawns nothing");
            helper.assertTrue(ActivityCheck.check(server, testId("gt_no_such_activity_"), false) == null, "unknown id");

            Output command = run(helper, "arenasld activity check " + dungeon.activityId() + " full");
            helper.assertTrue(command.has("message.arenas_ld.check.header"), "the command reports: " + command);
            Output unknownCommand = run(helper, "arenasld activity check arenas_ld:gt_no_such_activity");
            helper.assertTrue(unknownCommand.has("message.arenas_ld.activity.unknown"), "unknown activity: " + unknownCommand);
            helper.succeed();
        });
    }

    private static boolean has(List<Problem> problems, Severity severity, String key) {
        return problems.stream().anyMatch(p -> p.severity() == severity && hasKey(p.message(), key));
    }

    private static List<String> keys(List<Problem> problems) {
        List<String> out = new ArrayList<>();
        for (Problem p : problems) {
            out.add(p.severity() + ":" + (p.message().getContents() instanceof TranslatableContents t ? t.getKey() : "?"));
        }
        return out;
    }

    /** The command text of every command_bad / command_bad_player problem (their second argument). */
    private static List<String> commandsFlagged(List<Problem> problems) {
        List<String> out = new ArrayList<>();
        for (Problem p : problems) {
            if (p.message().getContents() instanceof TranslatableContents t
                && (t.getKey().equals("message.arenas_ld.check.command_bad")
                || t.getKey().equals("message.arenas_ld.check.command_bad_player"))) {
                out.add(String.valueOf(t.getArgs()[1]));
            }
        }
        return out;
    }

    // ── config check ─────────────────────────────────────────────────────────

    /**
     * Unknown keys are found with their path (map keys are free-form), and the id, activity and event checks report
     * what is wrong. The config is changed in memory only, and put back in the same tick.
     */
    public static void configCheck(GameTestHelper helper) {
        List<String> unknown = ConfigCheck.unknownKeys(JsonParser.parseString("{\"run_modifierz\": {},"
            + " \"run_modifiers\": {\"frozen_ground\": {\"efects\": {}, \"effects\": {}}},"
            + " \"run_item_blacklist\": [\"minecraft:ender_pearl\"], \"activity_modifiers\": {\"arenas_ld:any\": [\"x\"]}}"));
        helper.assertTrue(unknown.equals(List.of("run_modifierz", "run_modifiers.frozen_ground.efects")),
            "unknown keys with their paths: " + unknown);
        helper.assertTrue(ConfigCheck.unknownKeys(JsonParser.parseString("{}")).isEmpty(), "an empty file has none");

        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(new BlockPos(1, 1, 1));
            ArenasLdConfig config = ArenasLdConfig.getInstance();
            List<String> blacklist = config.run_item_blacklist;
            Map<String, List<String>> activityModifiers = config.activity_modifiers;
            List<ArenasLdConfig.RewardEvent> events = config.reward_events;
            try {
                config.run_item_blacklist = new ArrayList<>(blacklist);
                int first = config.run_item_blacklist.size();
                config.run_item_blacklist.add("minecraft:ender_perl");
                config.run_item_blacklist.add("#minecraft:not_a_tag");
                config.activity_modifiers = new LinkedHashMap<>(activityModifiers);
                config.activity_modifiers.put("arenas_ld:gt_missing_activity", List.of("nope"));
                config.activity_modifiers.put(dungeon.activityId() + "#impossible", List.of("hardcore_run"));
                config.reward_events = new ArrayList<>(events);
                int firstEvent = config.reward_events.size();
                ArenasLdConfig.RewardEvent badTime = new ArenasLdConfig.RewardEvent();
                badTime.modifier = "hardcore_run";
                badTime.start = "tomorrow";
                ArenasLdConfig.RewardEvent backwards = new ArenasLdConfig.RewardEvent();
                backwards.modifier = "hardcore_run";
                backwards.start = "2026-12-02T00:00:00Z";
                backwards.end = "2026-12-01T00:00:00Z";
                config.reward_events.add(badTime);
                config.reward_events.add(backwards);

                List<Problem> problems = ConfigCheck.check(server);
                helper.assertTrue(hasArg(problems, Severity.WARNING, "message.arenas_ld.config_check.unknown_id",
                    "run_item_blacklist[" + first + "]"), "misspelled item: " + keys(problems));
                helper.assertTrue(hasArg(problems, Severity.WARNING, "message.arenas_ld.config_check.unknown_id",
                    "run_item_blacklist[" + (first + 1) + "]"), "unknown tag: " + keys(problems));
                helper.assertTrue(has(problems, Severity.WARNING, "message.arenas_ld.config_check.unknown_activity"),
                    "unknown activity: " + keys(problems));
                helper.assertTrue(hasArg(problems, Severity.ERROR, "message.arenas_ld.config_check.unknown_modifier", "nope"),
                    "unknown modifier: " + keys(problems));
                helper.assertTrue(hasArg(problems, Severity.WARNING, "message.arenas_ld.config_check.unknown_difficulty",
                    "impossible"), "unknown difficulty: " + keys(problems));
                helper.assertTrue(hasArg(problems, Severity.ERROR, "message.arenas_ld.config_check.bad_time",
                    "reward_events[" + firstEvent + "].start"), "bad time: " + keys(problems));
                helper.assertTrue(hasArg(problems, Severity.ERROR, "message.arenas_ld.config_check.event_ends_first",
                    "reward_events[" + (firstEvent + 1) + "]"), "ends first: " + keys(problems));
                helper.assertTrue(!hasArg(problems, Severity.ERROR, "message.arenas_ld.config_check.unknown_modifier",
                    "hardcore_run"), "a real modifier is fine");
            } finally {
                config.run_item_blacklist = blacklist;
                config.activity_modifiers = activityModifiers;
                config.reward_events = events;
            }
            Output command = run(helper, "arenasld config check");
            helper.assertTrue(!command.lines.isEmpty(), "the command answers");
            helper.succeed();
        });
    }

    private static boolean hasArg(List<Problem> problems, Severity severity, String key, String firstArg) {
        return problems.stream().anyMatch(p -> p.severity() == severity
            && p.message().getContents() instanceof TranslatableContents t && t.getKey().equals(key)
            && java.util.Arrays.stream(t.getArgs()).anyMatch(a -> String.valueOf(a).equals(firstArg)));
    }

    // ── admin change log ─────────────────────────────────────────────────────

    /**
     * A burst is diffed into one line per editor (a second editor's touch ends the first's burst), an edit with no
     * change writes nothing, a block broken mid-burst is marked removed, and command changes and actions are kept.
     */
    public static void adminChangeLog(GameTestHelper helper) {
        BlockPos firstRel = new BlockPos(1, 1, 1);
        BlockPos secondRel = new BlockPos(3, 1, 1);
        helper.setBlock(firstRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(secondRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(firstRel);
            DungeonControllerBlockEntity doomed = helper.getBlockEntity(secondRel);
            ResourceLocation id = dungeon.activityId();
            String tag = "ald_gt_" + suffix();
            String alice = tag + "_alice";
            String bob = tag + "_bob";
            String idle = tag + "_idle";
            String breaker = tag + "_breaker";
            int before = dungeon.getCooldownTicks();

            AdminLog.touch(alice, null, dungeon, "gt_packet");
            dungeon.setCooldownTicks(before + 11);
            dungeon.setMaxPartySize(dungeon.getMaxPartySize() == 7 ? 6 : 7);
            String party = String.valueOf(dungeon.getMaxPartySize());
            AdminLog.touch(bob, null, dungeon, "gt_packet");
            dungeon.setCooldownTicks(before + 22);
            AdminLog.touch(idle, null, dungeon, "gt_packet"); // ends Bob's burst; changes nothing itself
            AdminLog.change(server, alice, id, dungeon, "cooldown_seconds", "1", "2");
            AdminLog.action(server, alice, id, "season_leaderboards", 3);
            AdminLog.touch(breaker, null, doomed, "gt_packet");
            helper.setBlock(secondRel, Blocks.AIR);

            AtomicReference<List<AdminLog.Entry>> read = new AtomicReference<>();
            AdminLog.read(server, entry -> entry.actor != null && entry.actor.startsWith(tag), 20, read::set);
            waitFor(helper, 60, () -> read.get() != null, "the log read", () -> {
                List<AdminLog.Entry> entries = read.get();
                List<AdminLog.Entry> aliceEdits = entries.stream()
                    .filter(e -> e.actor.equals(alice) && "edit".equals(e.kind) && e.via != null && e.via.contains("gt_packet")).toList();
                helper.assertTrue(aliceEdits.size() == 1, "one burst line for Alice: " + describe(entries));
                AdminLog.Entry a = aliceEdits.get(0);
                helper.assertTrue(id.toString().equals(a.activity), "the line names the activity");
                helper.assertTrue(changed(a, "cooldownTicks", String.valueOf(before), String.valueOf(before + 11))
                    && changed(a, "maxPartySize", null, party), "Alice's old → new values: " + describe(entries));

                List<AdminLog.Entry> bobEdits = entries.stream().filter(e -> e.actor.equals(bob)).toList();
                helper.assertTrue(bobEdits.size() == 1 && bobEdits.get(0).changes != null
                    && bobEdits.get(0).changes.size() == 1
                    && changed(bobEdits.get(0), "cooldownTicks", String.valueOf(before + 11), String.valueOf(before + 22)),
                    "Bob's line has only his change: " + describe(entries));
                helper.assertTrue(entries.stream().noneMatch(e -> e.actor.equals(idle)), "no change, no line");
                helper.assertTrue(entries.stream().anyMatch(e -> e.actor.equals(alice) && e.via != null
                    && e.via.equals(List.of("command")) && e.changes != null
                    && e.changes.get(0).path().equals("cooldown_seconds")), "command change kept");
                helper.assertTrue(entries.stream().anyMatch(e -> "action".equals(e.kind)
                    && "season_leaderboards".equals(e.key) && List.of("3").equals(e.args)), "action kept");
                helper.assertTrue(entries.stream().anyMatch(e -> e.actor.equals(breaker) && e.removed),
                    "a block broken mid-edit: " + describe(entries));
                helper.succeed();
            });
        });
    }

    /** Whether the line changed a path ending in {@code field} from {@code old} (null: any) to {@code now}. */
    private static boolean changed(AdminLog.Entry entry, String field, String old, String now) {
        return entry.changes != null && entry.changes.stream().anyMatch(c -> c.path().endsWith(field)
            && (old == null || old.equals(c.old())) && now.equals(c.now()));
    }

    private static String describe(List<AdminLog.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (AdminLog.Entry e : entries) {
            out.add(e.actor + "/" + e.kind + "/" + e.via + "/" + e.changes + "/removed=" + e.removed + "/" + e.key);
        }
        return out.toString();
    }

    // ── snapshots and restore ────────────────────────────────────────────────

    /**
     * A controller's settings and instance links are snapshotted; a fresh controller at the same spot gets them
     * back with {@code restore <id> confirm} (preview first, changing nothing), and an instance whose spawner is
     * gone is skipped while the rest apply.
     */
    public static void snapshotRestore(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos keptRel = new BlockPos(5, 1, 5);
        BlockPos goneRel = new BlockPos(7, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(keptRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(goneRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity original = helper.getBlockEntity(controllerRel);
            ResourceLocation id = testId("gt_snap_");
            helper.assertTrue(ActivityRegistry.changeId(original, id.toString()) == null, "test id set");
            original.setActivityName("GT Snapshot");
            BlockPos kept = helper.absolutePos(keptRel);
            BlockPos gone = helper.absolutePos(goneRel);
            helper.assertTrue(original.addInstance(kept, level.dimension()) && original.addInstance(gone, level.dimension()),
                "instances linked");
            helper.assertTrue(original.setCooldownTicks(800), "cooldown set");
            SettingsSnapshots.changed(original);
            SettingsSnapshots.flushAll();
            Path file = SettingsSnapshots.directory(server).resolve("arenas_ld~" + id.getPath() + ".json");
            waitFor(helper, 60, () -> readable(file) && content(file).contains("\"cooldown_seconds\": 40,") && content(file).contains("GT Snapshot"),
                "the snapshot file " + file, () -> {
                FileTime written = mtime(file);
                SettingsSnapshots.changed(original);
                SettingsSnapshots.flushAll(); // same content: the file is not rewritten
                helper.runAfterDelay(5, () -> {
                    helper.assertTrue(written.equals(mtime(file)), "an unchanged snapshot is not rewritten");

                    // The controller is lost; a fresh one goes in its place, and one spawner is gone too.
                    helper.setBlock(controllerRel, Blocks.AIR);
                    helper.setBlock(goneRel, Blocks.AIR);
                    helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
                    helper.runAfterDelay(3, () -> {
                        DungeonControllerBlockEntity fresh = helper.getBlockEntity(controllerRel);
                        helper.assertTrue(!id.equals(fresh.activityId()) && fresh.getInstances().isEmpty(),
                            "a fresh controller has its own id");
                        Output preview = run(helper, "arenasld activity restore " + id);
                        helper.assertTrue(preview.has("message.arenas_ld.admin.restore.header")
                            && preview.has("message.arenas_ld.admin.restore.instance_missing"), "preview: " + preview);
                        helper.assertTrue(!id.equals(fresh.activityId()) && fresh.getCooldownTicks() != 800,
                            "a preview changes nothing");

                        Output confirm = run(helper, "arenasld activity restore " + id + " confirm");
                        helper.assertTrue(confirm.has("message.arenas_ld.admin.restore.done"), "restored: " + confirm);
                        helper.assertTrue(id.equals(fresh.activityId()), "the old id is back");
                        helper.assertTrue(fresh.getCooldownTicks() == 800, "settings back: " + fresh.getCooldownTicks());
                        helper.assertTrue("GT Snapshot".equals(fresh.activityName()), "name back");
                        helper.assertTrue(fresh.getInstances().equals(List.of(kept)),
                            "only the instance whose spawner is there: " + fresh.getInstances());
                        helper.assertTrue(ActivityAdmin.status(server, id).isPresent(), "status works under the old id");
                        helper.succeed();
                    });
                });
            });
        });
    }

    private static boolean readable(Path file) {
        return Files.isRegularFile(file);
    }

    private static String content(Path file) {
        try {
            return Files.readString(file);
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private static FileTime mtime(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (java.io.IOException e) {
            return FileTime.fromMillis(0);
        }
    }

    // ── reward dry run ───────────────────────────────────────────────────────

    /** {@code activity rewards}: prints the breakdown and a simulation, delivers nothing, refuses what has no tiers. */
    public static void rewardDryRun(GameTestHelper helper) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos arenaRel = new BlockPos(3, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            ResourceLocation id = dungeon.activityId();
            dungeon.setTierConfig(DifficultyTier.NORMAL, new TierConfig(1, 1, "minecraft:chests/simple_dungeon", 600, true, 5L, 100));
            dungeon.setTierConfig(DifficultyTier.HARD, new TierConfig(1, 1, "arenas_ld:gt/no_such_table", 600, true, 0L, 100));

            long entitiesBefore = entityCount(level);
            Output normal = run(helper, "arenasld activity rewards " + id + " normal simulate 20");
            helper.assertTrue(normal.has("message.arenas_ld.admin.rewards.header")
                && normal.has("message.arenas_ld.admin.rewards.no_player")
                && normal.has("message.arenas_ld.admin.rewards.simulated"), "breakdown and simulation: " + normal);
            helper.assertTrue(entityCount(level) == entitiesBefore, "nothing dropped in the world");

            Output hardcore = run(helper, "arenasld activity rewards " + id + " normal hardcore");
            helper.assertTrue(hardcore.has("message.arenas_ld.admin.rewards.hardcore"), "hardcore shown: " + hardcore);
            Output missing = run(helper, "arenasld activity rewards " + id + " hard simulate 5");
            helper.assertTrue(missing.has("message.arenas_ld.admin.rewards.unknown_table")
                && !missing.has("message.arenas_ld.admin.rewards.simulated"), "a missing table, no simulation: " + missing);
            Output badTier = run(helper, "arenasld activity rewards " + id + " extreme");
            helper.assertTrue(badTier.has("message.arenas_ld.admin.settings.unknown_tier"), "unknown tier: " + badTier);
            Output noTiers = run(helper, "arenasld activity rewards " + arena.activityId() + " normal");
            helper.assertTrue(noTiers.has("message.arenas_ld.admin.settings.no_tiers"), "arenas have no tiers: " + noTiers);
            helper.succeed();
        });
    }

    // ── Dungeon Tool copy settings ───────────────────────────────────────────

    /**
     * The paste copies a spawner's mob setup but keeps the target's spawn positions (and name unless asked), names
     * what changed, reports nothing for a setup that already matches, and shares no mutable data.
     */
    public static void copySettings(GameTestHelper helper) {
        BlockPos sourceRel = new BlockPos(1, 1, 1);
        BlockPos targetRel = new BlockPos(3, 1, 1);
        BlockPos arenaSourceRel = new BlockPos(5, 1, 1);
        BlockPos arenaTargetRel = new BlockPos(7, 1, 1);
        helper.setBlock(sourceRel, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(targetRel, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(arenaSourceRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.setBlock(arenaTargetRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MobSpawnerBlockEntity source = helper.getBlockEntity(sourceRel);
            MobSpawnerBlockEntity target = helper.getBlockEntity(targetRel);
            List<BlockPos> sourceSpots = List.of(helper.absolutePos(new BlockPos(1, 1, 4)));
            List<BlockPos> targetSpots = List.of(helper.absolutePos(new BlockPos(3, 1, 4)), helper.absolutePos(new BlockPos(3, 1, 5)));
            source.setEntityDefinition(new EntityDefinition("minecraft:husk",
                new ArrayList<>(List.of(new AttributeData("minecraft:generic.max_health", 40, 40))), new EquipmentData(),
                3, sourceSpots, 2, "{CustomName:'\"x\"'}", 100));
            target.setEntityDefinition(new EntityDefinition("minecraft:zombie", new ArrayList<>(), new EquipmentData(),
                1, targetSpots, 1, "", 100));

            ConfigCopy copy = target.copyConfigFrom(source, false);
            EntityDefinition pasted = target.getEntityDefinition();
            helper.assertTrue(copy.any(), "something changed");
            helper.assertTrue(pasted.mobId().equals("minecraft:husk") && pasted.spawnCount() == 3 && pasted.wave() == 2
                && pasted.attributes().equals(source.getEntityDefinition().attributes())
                && pasted.nbt().equals("{CustomName:'\"x\"'}"), "the setup is copied: " + pasted);
            helper.assertTrue(pasted.spawnOffsets().equals(targetSpots), "the target keeps its spawn positions");
            helper.assertTrue(pasted.equipment() != source.getEntityDefinition().equipment(), "equipment is a copy");
            helper.assertTrue(!target.copyConfigFrom(source, false).any(), "a matching setup: nothing changed");

            ArenaSpawnerBlockEntity arenaSource = helper.getBlockEntity(arenaSourceRel);
            ArenaSpawnerBlockEntity arenaTarget = helper.getBlockEntity(arenaTargetRel);
            MobArenaMobData mob = new MobArenaMobData("minecraft:skeleton", List.of(), new EquipmentData(), 7, 1, 9, false);
            arenaSource.setMobs(List.of(mob));
            helper.assertTrue(arenaTarget.copyConfigFrom(arenaSource, level.registryAccess()).any(), "arena paste");
            helper.assertTrue(arenaTarget.getMobs().size() == 1 && arenaTarget.getMobs().get(0).mobId.equals("minecraft:skeleton"),
                "arena mobs copied");
            arenaSource.getMobs().get(0).mobId = "minecraft:stray";
            helper.assertTrue(arenaTarget.getMobs().get(0).mobId.equals("minecraft:skeleton"), "the mob lists share nothing");
            helper.assertTrue(arenaTarget.getMobs().get(0) != arenaSource.getMobs().get(0), "separate entries");
            helper.succeed();
        });
    }
}
