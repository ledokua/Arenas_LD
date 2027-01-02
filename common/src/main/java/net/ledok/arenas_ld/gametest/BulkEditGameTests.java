package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.dungeon.setup.BulkOp;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.anyKey;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.describe;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.drain;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.hasKey;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.join;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.keys;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.messages;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.op;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.payloads;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.removeAll;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.waitFor;

/**
 * Faster room setup, phase 5 (4.48.0) regressions: bulk edits across the rooms ticked in the Instance Overview
 * ({@code BulkEdit}, {@link BulkOp}). Payloads go through the real server receivers
 * ({@link ArenasNetwork#dispatchServer}). Shared by the Fabric and NeoForge holders.
 */
public final class BulkEditGameTests {
    private static final String NO_PERMISSION = "message.arenas_ld.room_controller.no_permission";
    private static final BlockPos BOSS = new BlockPos(7, 1, 7);

    private BulkEditGameTests() {
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static EntityDefinition def(String mob, int count, List<BlockPos> offsets, int wave) {
        return new EntityDefinition(mob, List.of(), new EquipmentData(), count, offsets, wave, "", 100);
    }

    private static RoomObjectiveConfig objective(RoomObjectiveConfig.Type type, int survive, int entry, int cap) {
        return new RoomObjectiveConfig(type, survive, 15, "minecraft:villager", true, Optional.empty(), List.of(),
            entry, Optional.empty(), Optional.empty(), cap);
    }

    /** Previews {@code op} on {@code rooms}; returns the one plan sent (fails without exactly one). */
    private static SetupPayloads.BulkPlan preview(GameTestHelper helper, ServerPlayer player, BlockPos dbs,
                                                  List<BlockPos> rooms, BulkOp op) {
        List<Object> sent = previewSent(player, dbs, rooms, op);
        List<SetupPayloads.BulkPlan> plans = payloads(sent, SetupPayloads.BulkPlan.class);
        if (plans.size() != 1) {
            helper.fail("expected one bulk preview, got " + plans.size() + ": " + keys(allMessages(sent)));
        }
        return plans.getFirst();
    }

    private static List<Object> previewSent(ServerPlayer player, BlockPos dbs, List<BlockPos> rooms, BulkOp op) {
        drain(player);
        ArenasNetwork.dispatchServer(new SetupPayloads.BulkPreview(dbs, rooms, op), player);
        return drain(player);
    }

    private static List<Object> apply(ServerPlayer player, long token) {
        drain(player);
        ArenasNetwork.dispatchServer(new SetupPayloads.BulkApply(token), player);
        return drain(player);
    }

    private static List<Object> command(ServerPlayer player, String command) {
        drain(player);
        player.server.getCommands().performPrefixedCommand(player.createCommandSourceStack(), command);
        return drain(player);
    }

    private static List<Component> allMessages(List<Object> sent) {
        List<Component> out = new ArrayList<>(messages(sent, false));
        out.addAll(messages(sent, true));
        return out;
    }

    private static String rows(SetupPayloads.BulkPlan plan) {
        StringBuilder out = new StringBuilder();
        for (SetupPayloads.BulkRow row : plan.rows()) {
            out.append('[').append(row.room().getString()).append(" / ").append(row.block().getString()).append(" / ")
                .append(keys(List.of(row.field()))).append(": ").append(row.before().getString()).append(" -> ")
                .append(row.after().getString()).append(']');
        }
        return out + " notes " + keys(plan.notes());
    }

    private static List<String> changes(SetupPayloads.BulkPlan plan, String field) {
        List<String> out = new ArrayList<>();
        for (SetupPayloads.BulkRow row : plan.rows()) {
            if (hasKey(row.field(), "screen.arenas_ld.bulk.field." + field)) {
                out.add(row.before().getString() + "->" + row.after().getString());
            }
        }
        return out;
    }

    private static void copy(GameTestHelper helper, ServerPlayer player, BlockPos absolute) {
        ArenasNetwork.dispatchServer(new SetupPayloads.Copy(helper.getLevel().dimension(), absolute), player);
    }

    // ── tests ────────────────────────────────────────────────────────────────

    /**
     * Set objective with only Mob cap ticked: the preview lists only mob_cap rows for the rooms that change (one room
     * already has 40), Apply sets the cap and leaves every other objective value each room's own. Guards: no field
     * ticked, an unknown mob, a blank "from" mob and only foreign rooms are refused without a preview; a foreign room
     * next to a real one and a ticked room in an unloaded chunk are noted (the chunk is never loaded).
     */
    public static void objectiveOnlyTickedFields(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos r2 = new BlockPos(0, 1, 3);
        BlockPos r3 = new BlockPos(0, 1, 6);
        BlockPos stray = new BlockPos(4, 1, 0);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        for (BlockPos pos : List.of(r1, r2, r3, stray)) {
            helper.setBlock(pos, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        }
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerLevel level = helper.getLevel();
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                RoomControllerBlockEntity b = helper.getBlockEntity(r2);
                RoomControllerBlockEntity c = helper.getBlockEntity(r3);
                RoomControllerBlockEntity foreign = helper.getBlockEntity(stray);
                BlockPos far = helper.absolutePos(new BlockPos(1, 1, 1))
                    .offset(170_000 + level.random.nextInt(4096) * 16, 0, 170_000);
                for (RoomControllerBlockEntity room : List.of(a, b, c)) {
                    dbs.addRoom(room.getBlockPos());
                }
                dbs.addRoom(far);
                a.setObjective(objective(RoomObjectiveConfig.Type.SURVIVE, 90, 25, 0));
                b.setObjective(objective(RoomObjectiveConfig.Type.SURVIVE, 120, 50, 0));
                c.setObjective(objective(RoomObjectiveConfig.Type.SURVIVE, 60, 25, 40));
                RoomObjectiveConfig oldA = a.getObjective();
                RoomObjectiveConfig oldB = b.getObjective();

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                BlockPos boss = dbs.getBlockPos();
                List<BlockPos> ticked = List.of(a.getBlockPos(), b.getBlockPos(), c.getBlockPos(), far,
                    foreign.getBlockPos());
                RoomObjectiveConfig values = new RoomObjectiveConfig(RoomObjectiveConfig.Type.KILL_ALL, 5, 5,
                    "minecraft:pig", false, Optional.empty(), List.of(), 99, Optional.empty(), Optional.empty(), 40);
                SetupPayloads.BulkPlan plan = preview(helper, builder, boss, ticked,
                    new BulkOp.SetObjective(BulkOp.F_MOB_CAP, values));
                helper.assertTrue(plan.totalRows() == 2 && plan.rows().size() == 2 && plan.rooms() == 2
                        && plan.spawners() == 0 && changes(plan, "mob_cap").equals(List.of("0->40", "0->40")),
                    "only the two mob caps that change are listed: " + rows(plan));
                helper.assertTrue(anyKey(plan.notes(), "message.arenas_ld.bulk.rooms_not_loaded")
                        && anyKey(plan.notes(), "message.arenas_ld.bulk.foreign"),
                    "the unloaded and the foreign room are noted: " + rows(plan));
                helper.assertTrue(!level.getChunkSource().hasChunk(far.getX() >> 4, far.getZ() >> 4),
                    "the unloaded room's chunk was not loaded");

                apply(builder, plan.token());
                for (RoomControllerBlockEntity room : List.of(a, b, c)) {
                    helper.assertTrue(room.getObjective().maxAliveMobs() == 40, "mob cap set: " + room.getObjective());
                }
                RoomObjectiveConfig nowA = a.getObjective();
                RoomObjectiveConfig nowB = b.getObjective();
                helper.assertTrue(nowA.type() == oldA.type() && nowA.surviveSeconds() == 90
                        && nowA.entryPercent() == oldA.entryPercent() && nowA.protectMobId().equals(oldA.protectMobId())
                        && nowB.surviveSeconds() == 120 && nowB.entryPercent() == oldB.entryPercent()
                        && nowB.type() == RoomObjectiveConfig.Type.SURVIVE,
                    "the unticked values stay each room's own: " + nowA + " / " + nowB);
                helper.assertTrue(foreign.getObjective().maxAliveMobs() == 0, "the foreign room is untouched");

                // Audit 2027-01-02, M2: "Auto start" alone is a change too.
                SetupPayloads.BulkPlan auto = preview(helper, builder, boss, List.of(a.getBlockPos(), b.getBlockPos()),
                    new BulkOp.SetObjective(BulkOp.F_AUTO_START, new RoomObjectiveConfig(RoomObjectiveConfig.Type.KILL_ALL, 5, 5,
                        "", false, Optional.empty(), List.of(), 0, Optional.empty(), Optional.empty(), 0, true)));
                helper.assertTrue(auto.totalRows() == 2, "two rooms get auto start: " + rows(auto));
                apply(builder, auto.token());
                helper.assertTrue(a.getObjective().autoStart() && b.getObjective().autoStart() && !c.getObjective().autoStart(),
                    "auto start set in the two picked rooms");

                // Refusals: no preview, the reason on the action bar.
                record Case(BulkOp op, List<BlockPos> rooms, String key) {
                }
                for (Case refused : List.of(
                        new Case(new BulkOp.SetObjective(0, values), ticked, "message.arenas_ld.bulk.no_fields"),
                        new Case(new BulkOp.ReplaceMob("minecraft:zombie", "minecraft:not_a_mob", 0), ticked,
                            "message.arenas_ld.bulk.unknown_mob"),
                        new Case(new BulkOp.ReplaceMob(" ", "minecraft:husk", 0), ticked, "message.arenas_ld.bulk.need_from"),
                        new Case(new BulkOp.SetObjective(BulkOp.F_MOB_CAP, values), List.of(foreign.getBlockPos()),
                            "message.arenas_ld.bulk.no_rooms"))) {
                    List<Object> sent = previewSent(builder, boss, refused.rooms(), refused.op());
                    helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                        && anyKey(messages(sent, true), refused.key()), refused.key() + ": " + keys(allMessages(sent)));
                }
                // A position that isn't a loaded boss spawner.
                List<Object> sent = previewSent(builder, a.getBlockPos(), ticked, new BulkOp.SetObjective(BulkOp.F_MOB_CAP, values));
                helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                        && anyKey(messages(sent, true), "message.arenas_ld.overview.dbs_not_loaded"),
                    "a room position is not an instance: " + keys(allMessages(sent)));
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Replace zombie → husk: only zombie spawners change, attributes, counts and waves stay. Then a hand edit of a
     * part the bulk edit never touched (a count) and one of a part it did (a mob); {@code /arenasld room undo}
     * reverts the rest, keeps both hand edits and names the kept mob.
     */
    public static void replaceMobUndoKeepsHandEdits(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos s1 = new BlockPos(2, 1, 0);
        BlockPos s2 = new BlockPos(4, 1, 0);
        BlockPos r2 = new BlockPos(0, 1, 4);
        BlockPos s3 = new BlockPos(2, 1, 4);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(r2, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        for (BlockPos pos : List.of(s1, s2, s3)) {
            helper.setBlock(pos, BlockRegistry.MOB_SPAWNER_BLOCK);
        }
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                RoomControllerBlockEntity b = helper.getBlockEntity(r2);
                MobSpawnerBlockEntity zombieA = helper.getBlockEntity(s1);
                MobSpawnerBlockEntity pig = helper.getBlockEntity(s2);
                MobSpawnerBlockEntity zombieB = helper.getBlockEntity(s3);
                dbs.addRoom(a.getBlockPos());
                dbs.addRoom(b.getBlockPos());
                a.addSpawner(zombieA.getBlockPos());
                a.addSpawner(pig.getBlockPos());
                b.addSpawner(zombieB.getBlockPos());
                List<AttributeData> attributes = List.of(new AttributeData("minecraft:generic.max_health", 40.0));
                zombieA.setEntityDefinition(new EntityDefinition("minecraft:zombie", attributes, new EquipmentData(), 3,
                    List.of(), 2, "", 100));
                pig.setEntityDefinition(def("minecraft:pig", 2, List.of(), 1));
                zombieB.setEntityDefinition(def("zombie", 1, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(),
                    List.of(a.getBlockPos(), b.getBlockPos()), new BulkOp.ReplaceMob("zombie", "minecraft:husk", 0));
                helper.assertTrue(plan.totalRows() == 2 && plan.spawners() == 2 && plan.rooms() == 0
                        && changes(plan, "mob").size() == 2, "two zombie spawners change: " + rows(plan));
                List<Object> sent = apply(builder, plan.token());
                helper.assertTrue(anyKey(messages(sent, false), "message.arenas_ld.bulk.applied"),
                    "the result is in chat: " + keys(allMessages(sent)));
                EntityDefinition gotA = zombieA.getEntityDefinition();
                helper.assertTrue(gotA.mobId().equals("minecraft:husk") && gotA.attributes().equals(attributes)
                        && gotA.spawnCount() == 3 && gotA.wave() == 2, "the mob changed, the rest stayed: " + gotA);
                helper.assertTrue(zombieB.getEntityDefinition().mobId().equals("minecraft:husk")
                    && pig.getEntityDefinition().mobId().equals("minecraft:pig"), "only zombies changed");

                // Hand edits since: a count (never touched by the bulk edit) and a mob (touched).
                EntityDefinition d = zombieA.getEntityDefinition();
                zombieA.setEntityDefinition(new EntityDefinition(d.mobId(), d.attributes(), d.equipment(), 7,
                    d.spawnOffsets(), d.wave(), d.nbt(), d.splitStrength()));
                EntityDefinition e = zombieB.getEntityDefinition();
                zombieB.setEntityDefinition(new EntityDefinition("minecraft:stray", e.attributes(), e.equipment(),
                    e.spawnCount(), e.spawnOffsets(), e.wave(), e.nbt(), e.splitStrength()));

                sent = command(builder, "arenasld room undo");
                helper.assertTrue(zombieA.getEntityDefinition().mobId().equals("minecraft:zombie")
                        && zombieA.getEntityDefinition().spawnCount() == 7,
                    "the mob goes back, the hand-edited count stays: " + zombieA.getEntityDefinition());
                helper.assertTrue(zombieB.getEntityDefinition().mobId().equals("minecraft:stray"),
                    "the hand-edited mob is kept: " + zombieB.getEntityDefinition());
                helper.assertTrue(anyKey(messages(sent, false), "message.arenas_ld.bulk.undo.done")
                        && anyKey(messages(sent, false), "message.arenas_ld.setup.undo.kept")
                        && anyKey(messages(sent, false), "message.arenas_ld.dungeon_tool.copy.part.mob"),
                    "the undo names the kept mob: " + keys(allMessages(sent)));
                sent = command(builder, "arenasld room undo");
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.undo.none"),
                    "the bulk edit was one undo entry: " + keys(allMessages(sent)));
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Scale counts 150%: 0 stays 0 ("unset"), 1 → 2, 4 → 6, 60 → 64 (the editor's max), a boss spawner is left alone.
     * With "Not more than the spawn positions" a spawner with 4 positions and count 4 stays at 4 (nothing to do);
     * without it, it goes to 6. Shift waves by +2 moves only the filtered mob's spawners.
     */
    public static void scaleCountsAndWaves(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos r2 = new BlockPos(0, 1, 5);
        List<BlockPos> spawnersA = List.of(new BlockPos(2, 1, 0), new BlockPos(3, 1, 0), new BlockPos(4, 1, 0),
            new BlockPos(5, 1, 0));
        BlockPos bossSpawner = new BlockPos(6, 1, 0);
        BlockPos positioned = new BlockPos(2, 1, 5);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(r2, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        for (BlockPos pos : spawnersA) {
            helper.setBlock(pos, BlockRegistry.MOB_SPAWNER_BLOCK);
        }
        helper.setBlock(bossSpawner, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(positioned, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                RoomControllerBlockEntity b = helper.getBlockEntity(r2);
                dbs.addRoom(a.getBlockPos());
                dbs.addRoom(b.getBlockPos());
                int[] counts = {0, 1, 4, 60};
                List<MobSpawnerBlockEntity> spawners = new ArrayList<>();
                for (int i = 0; i < spawnersA.size(); i++) {
                    MobSpawnerBlockEntity spawner = helper.getBlockEntity(spawnersA.get(i));
                    a.addSpawner(spawner.getBlockPos());
                    spawner.setEntityDefinition(def(i == 3 ? "minecraft:skeleton" : "minecraft:zombie", counts[i],
                        List.of(), 1));
                    spawners.add(spawner);
                }
                DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(bossSpawner);
                a.addSpawner(boss.getBlockPos());
                boss.setEntityDefinition(def("minecraft:wither_skeleton", 2, List.of(), 1));
                MobSpawnerBlockEntity four = helper.getBlockEntity(positioned);
                b.addSpawner(four.getBlockPos());
                four.setEntityDefinition(def("minecraft:zombie", 4, List.of(new BlockPos(1, 1, 0),
                    new BlockPos(2, 1, 0), new BlockPos(3, 1, 0), new BlockPos(4, 1, 0)), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                BlockPos instance = dbs.getBlockPos();
                SetupPayloads.BulkPlan plan = preview(helper, builder, instance, List.of(a.getBlockPos()),
                    new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, false));
                helper.assertTrue(changes(plan, "count").equals(List.of("1->2", "4->6", "60->64")) && plan.totalRows() == 3,
                    "0 stays, 1 → 2, 4 → 6, 60 → 64, boss untouched: " + rows(plan));
                helper.assertTrue(anyKey(plan.notes(), "message.arenas_ld.bulk.counts_note"), "the counts note is shown");
                apply(builder, plan.token());
                helper.assertTrue(spawners.get(0).getEntityDefinition().spawnCount() == 0
                        && spawners.get(1).getEntityDefinition().spawnCount() == 2
                        && spawners.get(2).getEntityDefinition().spawnCount() == 6
                        && spawners.get(3).getEntityDefinition().spawnCount() == 64
                        && boss.getEntityDefinition().spawnCount() == 2, "the counts were written");

                // The cap at the spawn positions: nothing to do; without the cap, it scales.
                plan = preview(helper, builder, instance, List.of(b.getBlockPos()),
                    new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, true));
                helper.assertTrue(plan.totalRows() == 0 && anyKey(plan.notes(), "screen.arenas_ld.setup.nothing"),
                    "capped at its 4 positions, nothing changes: " + rows(plan));
                apply(builder, plan.token());
                helper.assertTrue(four.getEntityDefinition().spawnCount() == 4, "still 4: " + four.getEntityDefinition());
                plan = preview(helper, builder, instance, List.of(b.getBlockPos()),
                    new BulkOp.ScaleCounts(150, BulkOp.SpawnerFilter.ANY, false));
                helper.assertTrue(changes(plan, "count").equals(List.of("4->6")), "uncapped: " + rows(plan));

                // Waves +2 for skeletons only.
                plan = preview(helper, builder, instance, List.of(a.getBlockPos(), b.getBlockPos()),
                    new BulkOp.Waves(false, 2, new BulkOp.SpawnerFilter("skeleton", 0)));
                helper.assertTrue(changes(plan, "wave").equals(List.of("1->3")), "only the skeleton moves: " + rows(plan));
                apply(builder, plan.token());
                helper.assertTrue(spawners.get(3).getEntityDefinition().wave() == 3
                    && spawners.get(1).getEntityDefinition().wave() == 1, "the wave was written");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * A ticked room changed after the preview: Apply writes nothing and a fresh preview with the "changed since" note
     * is sent; applying that one works. A stale or foreign token, and Apply from another dimension, write nothing.
     */
    public static void changedSincePreview(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos r2 = new BlockPos(0, 1, 4);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(r2, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                RoomControllerBlockEntity b = helper.getBlockEntity(r2);
                dbs.addRoom(a.getBlockPos());
                dbs.addRoom(b.getBlockPos());
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                List<BlockPos> rooms = List.of(a.getBlockPos(), b.getBlockPos());
                RoomObjectiveConfig values = objective(RoomObjectiveConfig.Type.SURVIVE, 60, 25, 30);
                BulkOp op = new BulkOp.SetObjective(BulkOp.F_MOB_CAP, values);
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(), rooms, op);

                b.setRoomName("Edited elsewhere");
                List<Object> sent = apply(builder, plan.token());
                helper.assertTrue(a.getObjective().maxAliveMobs() == 0 && b.getObjective().maxAliveMobs() == 0,
                    "nothing was written");
                List<SetupPayloads.BulkPlan> fresh = payloads(sent, SetupPayloads.BulkPlan.class);
                helper.assertTrue(fresh.size() == 1 && anyKey(fresh.getFirst().notes(), "message.arenas_ld.bulk.changed_since")
                        && fresh.getFirst().token() != plan.token(),
                    "a fresh preview with the note: " + (fresh.isEmpty() ? keys(allMessages(sent)) : rows(fresh.getFirst())));
                // The old token is gone.
                sent = apply(builder, plan.token());
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.bulk.plan_expired")
                    && a.getObjective().maxAliveMobs() == 0, "the old token is refused: " + keys(allMessages(sent)));

                plan = preview(helper, builder, dbs.getBlockPos(), rooms, op);
                sent = apply(builder, plan.token() + 1);
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.bulk.plan_expired")
                    && a.getObjective().maxAliveMobs() == 0, "a wrong token is refused");

                plan = preview(helper, builder, dbs.getBlockPos(), rooms, op);
                apply(builder, plan.token());
                helper.assertTrue(a.getObjective().maxAliveMobs() == 30 && b.getObjective().maxAliveMobs() == 30
                    && b.getRoomName().equals("Edited elsewhere"), "the fresh preview applies");

                // Apply from another dimension writes nothing.
                ServerLevel nether = builder.server.getLevel(Level.NETHER);
                if (nether != null) {
                    plan = preview(helper, builder, dbs.getBlockPos(), rooms,
                        new BulkOp.SetObjective(BulkOp.F_MOB_CAP, objective(RoomObjectiveConfig.Type.SURVIVE, 60, 25, 50)));
                    builder.teleportTo(nether, 0.5, 100, 0.5, 0f, 0f);
                    sent = apply(builder, plan.token());
                    helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.bulk.plan_expired")
                        && a.getObjective().maxAliveMobs() == 30, "Apply from another dimension: " + keys(allMessages(sent)));
                }
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * The clipboard ops: with an empty clipboard or the wrong kind they are refused (need_spawner_clip /
     * need_room_clip). Paste mob takes the copied spawner's mob setup and keeps each target's count, wave and name;
     * Set reward puts the copied room's reward on every ticked room. A clipboard changed after the preview: nothing.
     */
    public static void clipboardOps(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos source = new BlockPos(0, 1, 0);
        BlockPos sourceSpawner = new BlockPos(2, 1, 0);
        BlockPos r1 = new BlockPos(0, 1, 3);
        BlockPos t1 = new BlockPos(2, 1, 3);
        BlockPos r2 = new BlockPos(0, 1, 6);
        BlockPos t2 = new BlockPos(2, 1, 6);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        for (BlockPos pos : List.of(source, r1, r2)) {
            helper.setBlock(pos, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        }
        for (BlockPos pos : List.of(sourceSpawner, t1, t2)) {
            helper.setBlock(pos, BlockRegistry.MOB_SPAWNER_BLOCK);
        }
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity template = helper.getBlockEntity(source);
                MobSpawnerBlockEntity husk = helper.getBlockEntity(sourceSpawner);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                RoomControllerBlockEntity b = helper.getBlockEntity(r2);
                MobSpawnerBlockEntity ta = helper.getBlockEntity(t1);
                MobSpawnerBlockEntity tb = helper.getBlockEntity(t2);
                dbs.addRoom(a.getBlockPos());
                dbs.addRoom(b.getBlockPos());
                template.addSpawner(husk.getBlockPos());
                a.addSpawner(ta.getBlockPos());
                b.addSpawner(tb.getBlockPos());
                List<AttributeData> attributes = List.of(new AttributeData("minecraft:generic.armor", 5.0));
                husk.setEntityDefinition(new EntityDefinition("minecraft:husk", attributes, new EquipmentData(), 9,
                    List.of(), 5, "", 100));
                ta.setSpawnerName("Front");
                ta.setEntityDefinition(def("minecraft:pig", 2, List.of(), 3));
                tb.setEntityDefinition(def("minecraft:cow", 1, List.of(), 1));
                RoomRewardConfig reward = new RoomRewardConfig("", List.of(), 50L, 3, List.of());
                template.setRoomReward(reward);

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                BlockPos instance = dbs.getBlockPos();
                List<BlockPos> rooms = List.of(a.getBlockPos(), b.getBlockPos());
                BulkOp pasteMob = new BulkOp.PasteMob(BulkOp.SpawnerFilter.ANY);
                List<Object> sent = previewSent(builder, instance, rooms, pasteMob);
                helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                        && anyKey(messages(sent, true), "message.arenas_ld.bulk.need_spawner_clip"),
                    "empty clipboard: " + keys(allMessages(sent)));
                copy(helper, builder, template.getBlockPos());
                sent = previewSent(builder, instance, rooms, pasteMob);
                helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                        && anyKey(messages(sent, true), "message.arenas_ld.bulk.need_spawner_clip"),
                    "a room on the clipboard: " + keys(allMessages(sent)));

                // Set reward from the copied room.
                SetupPayloads.BulkPlan plan = preview(helper, builder, instance, rooms, new BulkOp.SetReward());
                helper.assertTrue(plan.rooms() == 2 && plan.totalRows() == 2, "two rewards change: " + rows(plan));
                apply(builder, plan.token());
                helper.assertTrue(a.getRoomReward().currency() == 50L && b.getRoomReward().currency() == 50L
                    && a.getRoomReward().skillXp() == 3, "the reward was set: " + a.getRoomReward());

                copy(helper, builder, husk.getBlockPos());
                sent = previewSent(builder, instance, rooms, new BulkOp.SetReward());
                helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                        && anyKey(messages(sent, true), "message.arenas_ld.bulk.need_room_clip"),
                    "a spawner on the clipboard: " + keys(allMessages(sent)));

                // A clipboard changed after the preview: nothing is written.
                plan = preview(helper, builder, instance, rooms, pasteMob);
                copy(helper, builder, husk.getBlockPos());
                sent = apply(builder, plan.token());
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.clipboard_changed")
                    && ta.getEntityDefinition().mobId().equals("minecraft:pig"), "clipboard changed: " + keys(allMessages(sent)));

                plan = preview(helper, builder, instance, rooms, pasteMob);
                apply(builder, plan.token());
                EntityDefinition got = ta.getEntityDefinition();
                helper.assertTrue(got.mobId().equals("minecraft:husk") && got.attributes().equals(attributes)
                        && got.spawnCount() == 2 && got.wave() == 3 && ta.getSpawnerName().equals("Front"),
                    "the mob setup is pasted, count, wave and name stay: " + got + " " + ta.getSpawnerName());
                helper.assertTrue(tb.getEntityDefinition().mobId().equals("minecraft:husk")
                    && tb.getEntityDefinition().spawnCount() == 1, "the other room too: " + tb.getEntityDefinition());
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /** A creative non-op is refused on BulkPreview and BulkApply (even with an op's token) and changes nothing. */
    public static void nonOpRefused(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                dbs.addRoom(a.getBlockPos());
                BulkOp op = new BulkOp.SetObjective(BulkOp.F_MOB_CAP, objective(RoomObjectiveConfig.Type.SURVIVE, 60, 25, 30));
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(), List.of(a.getBlockPos()), op);

                ServerPlayer stranger = join(helper, moddedClient, made);
                stranger.setGameMode(GameType.CREATIVE);
                drain(stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.BulkPreview(dbs.getBlockPos(), List.of(a.getBlockPos()), op),
                    stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.BulkApply(plan.token()), stranger);
                List<Object> sent = drain(stranger);
                long refusals = messages(sent, false).stream().filter(m -> hasKey(m, NO_PERMISSION)).count();
                helper.assertTrue(refusals == 2, "two packets, two refusals: " + keys(allMessages(sent)));
                helper.assertTrue(payloads(sent, SetupPayloads.BulkPlan.class).isEmpty()
                    && payloads(sent, SetupPayloads.State.class).isEmpty(), "a non-op gets no preview or state");
                helper.assertTrue(a.getObjective().maxAliveMobs() == 0, "the non-op changed nothing");

                // The builder's own plan still applies.
                apply(builder, plan.token());
                helper.assertTrue(a.getObjective().maxAliveMobs() == 30, "the op's plan was not touched by the stranger");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * A room with a run on it (LeDok: live edits are always allowed): the preview notes it is live, Apply writes the
     * spawner, the run and its mobs are left alone.
     */
    public static void liveRoomAllowed(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos s1 = new BlockPos(2, 1, 0);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(s1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
            RoomControllerBlockEntity a = helper.getBlockEntity(r1);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(s1);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                dbs.addRoom(a.getBlockPos());
                a.addSpawner(spawner.getBlockPos());
                spawner.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                a.activate(level, TierConfig.defaultFor(DifficultyTier.EASY), 1.0);
                helper.assertTrue(a.isActivated() && !a.isCleared(), "the room runs");
                List<UUID> alive = List.copyOf(a.getAliveMobs());

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(), List.of(a.getBlockPos()),
                    new BulkOp.ReplaceMob("minecraft:pig", "minecraft:cow", 0));
                helper.assertTrue(anyKey(plan.notes(), "message.arenas_ld.bulk.live") && plan.totalRows() == 1,
                    "the preview says the room is live: " + rows(plan));
                apply(builder, plan.token());
                helper.assertTrue(spawner.getEntityDefinition().mobId().equals("minecraft:cow"),
                    "a live room is edited: " + spawner.getEntityDefinition());
                helper.assertTrue(a.isActivated() && !a.isCleared() && List.copyOf(a.getAliveMobs()).equals(alive),
                    "the run is left alone: " + a.getAliveMobs());
            } finally {
                removeAll(helper, made);
                for (UUID uuid : List.copyOf(a.getAliveMobs())) {
                    Entity mob = level.getEntity(uuid);
                    if (mob != null) {
                        mob.discard();
                    }
                }
                a.reset(level);
            }
            helper.succeed();
        });
    }

    /** A bulk edit and its undo are in the admin change log as setup_bulk and setup_bulk_undo, with old → new values. */
    public static void adminLogEntries(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos r1 = new BlockPos(0, 1, 0);
        BlockPos s1 = new BlockPos(2, 1, 0);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(r1, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(s1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            List<ServerPlayer> made = new ArrayList<>();
            AtomicReference<List<AdminLog.Entry>> afterEdit = new AtomicReference<>();
            AtomicReference<List<AdminLog.Entry>> afterUndo = new AtomicReference<>();
            ServerPlayer builder;
            String name;
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(BOSS);
                RoomControllerBlockEntity a = helper.getBlockEntity(r1);
                MobSpawnerBlockEntity spawner = helper.getBlockEntity(s1);
                dbs.addRoom(a.getBlockPos());
                a.addSpawner(spawner.getBlockPos());
                spawner.setEntityDefinition(def("minecraft:zombie", 1, List.of(), 1));
                builder = join(helper, moddedClient, made);
                op(builder);
                name = builder.getGameProfile().getName();
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(), List.of(a.getBlockPos()),
                    new BulkOp.ReplaceMob("minecraft:zombie", "minecraft:husk", 0));
                apply(builder, plan.token());
                AdminLog.read(server, e -> name.equals(e.actor), 20, afterEdit::set);
            } catch (RuntimeException e) {
                removeAll(helper, made);
                throw e;
            }
            ServerPlayer actor = builder;
            waitFor(helper, 60, () -> afterEdit.get() != null, "the first log read", () -> {
                try {
                    List<AdminLog.Entry> entries = afterEdit.get();
                    helper.assertTrue(entries.stream().anyMatch(e -> e.via != null && e.via.contains("setup_bulk")
                            && e.changes != null && e.changes.stream().anyMatch(c -> c.old() != null
                                && c.old().contains("zombie") && c.now() != null && c.now().contains("husk"))),
                        "the bulk edit is logged with old → new: " + describe(entries));
                    command(actor, "arenasld room undo");
                    AdminLog.read(server, e -> name.equals(e.actor), 20, afterUndo::set);
                } catch (RuntimeException e) {
                    removeAll(helper, made);
                    throw e;
                }
                waitFor(helper, 60, () -> afterUndo.get() != null, "the second log read", () -> {
                    try {
                        List<AdminLog.Entry> entries = afterUndo.get();
                        helper.assertTrue(entries.stream().anyMatch(e -> e.via != null && e.via.contains("setup_bulk_undo")
                                && e.changes != null && e.changes.stream().anyMatch(c -> c.old() != null
                                    && c.old().contains("husk") && c.now() != null && c.now().contains("zombie"))),
                            "the undo is logged with old → new: " + describe(entries));
                    } finally {
                        removeAll(helper, made);
                    }
                    helper.succeed();
                });
            });
        });
    }

    /**
     * A large instance: 70 rooms with every objective value changing (420 rows): the plan carries 400 rows and counts
     * all 420, and it survives a network round trip. Every op and the BulkApply payload round trip too.
     */
    public static void largeInstanceAndRoundTrip(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        List<BlockPos> rooms = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            BlockPos pos = new BlockPos(i % 8, 1 + i / 64, (i / 8) % 8);
            rooms.add(pos);
            helper.setBlock(pos, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        }
        BlockPos boss = new BlockPos(7, 5, 7);
        helper.setBlock(boss, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(boss);
                List<BlockPos> absolute = new ArrayList<>();
                for (BlockPos pos : rooms) {
                    absolute.add(helper.absolutePos(pos));
                    dbs.addRoom(helper.absolutePos(pos));
                }
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                RoomObjectiveConfig values = new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 90, 20,
                    "minecraft:pig", true, Optional.empty(), List.of(), 50, Optional.empty(), Optional.empty(), 40);
                SetupPayloads.BulkPlan plan = preview(helper, builder, dbs.getBlockPos(), absolute,
                    new BulkOp.SetObjective(BulkOp.F_ALL, values));
                helper.assertTrue(plan.rows().size() == SetupPayloads.MAX_BULK_ROWS && plan.totalRows() == 420
                    && plan.rooms() == 70, "400 rows of 420, 70 rooms: " + plan.rows().size() + " / " + plan.totalRows()
                    + " / " + plan.rooms());
                var registries = helper.getLevel().registryAccess();
                SetupPayloads.BulkPlan back = roundTrip(registries, plan, SetupPayloads.BulkPlan.STREAM_CODEC);
                helper.assertTrue(back.token() == plan.token() && back.totalRows() == plan.totalRows()
                        && back.rooms() == plan.rooms() && back.spawners() == plan.spawners()
                        && back.rows().size() == plan.rows().size() && back.notes().size() == plan.notes().size()
                        && rows(back).equals(rows(plan)) && back.title().getString().equals(plan.title().getString()),
                    "the big plan decodes: " + back.rows().size());
                apply(builder, plan.token());
                RoomControllerBlockEntity last = helper.getBlockEntity(rooms.getLast());
                helper.assertTrue(last.getObjective().maxAliveMobs() == 40 && last.getObjective().surviveSeconds() == 90
                    && last.getObjective().type() == RoomObjectiveConfig.Type.SURVIVE, "the last room was written");

                // An over-long plan is cut to MAX_BULK_ROWS on the wire.
                List<SetupPayloads.BulkRow> many = new ArrayList<>();
                for (int i = 0; i < SetupPayloads.MAX_BULK_ROWS + 20; i++) {
                    many.add(new SetupPayloads.BulkRow(Component.literal("r" + i), Component.literal("b"),
                        Component.translatable("screen.arenas_ld.bulk.field.count"), Component.literal("1"),
                        Component.literal("2")));
                }
                SetupPayloads.BulkPlan cut = roundTrip(registries, new SetupPayloads.BulkPlan(7L, Component.literal("t"),
                    many, many.size(), 1, 2, List.of(Component.literal("n"))), SetupPayloads.BulkPlan.STREAM_CODEC);
                helper.assertTrue(cut.rows().size() == SetupPayloads.MAX_BULK_ROWS && cut.totalRows() == many.size(),
                    "the encoder caps the rows: " + cut.rows().size());

                BulkOp.SpawnerFilter filter = new BulkOp.SpawnerFilter("minecraft:zombie", 3);
                for (BulkOp op : List.of(new BulkOp.SetObjective(BulkOp.F_MOB_CAP | BulkOp.F_ENTRY, values),
                        new BulkOp.ReplaceMob("minecraft:zombie", "minecraft:husk", 2),
                        new BulkOp.ScaleCounts(150, filter, true), new BulkOp.Waves(false, -2, filter),
                        new BulkOp.Waves(true, 4, BulkOp.SpawnerFilter.ANY), new BulkOp.PasteMob(filter),
                        new BulkOp.SetReward())) {
                    SetupPayloads.BulkPreview preview = new SetupPayloads.BulkPreview(dbs.getBlockPos(),
                        List.copyOf(absolute.subList(0, 3)), op);
                    helper.assertTrue(roundTrip(registries, preview, SetupPayloads.BulkPreview.STREAM_CODEC).equals(preview),
                        "BulkPreview round trip: " + op);
                }
                SetupPayloads.BulkApply applyPayload = new SetupPayloads.BulkApply(-987654321L);
                helper.assertTrue(roundTrip(registries, applyPayload, SetupPayloads.BulkApply.STREAM_CODEC).equals(applyPayload),
                    "BulkApply round trip");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    private static <T> T roundTrip(net.minecraft.core.RegistryAccess registries, T value,
                                   net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> codec) {
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        codec.encode(buf, value);
        T back = codec.decode(buf);
        if (buf.readableBytes() != 0) {
            throw new IllegalStateException(buf.readableBytes() + " bytes left after decoding " + value);
        }
        return back;
    }
}
