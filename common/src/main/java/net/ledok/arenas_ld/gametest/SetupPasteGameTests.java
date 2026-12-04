package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.packet.SetupPayloads;
import net.ledok.arenas_ld.dungeon.room.RoomEffectData;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.dungeon.setup.PasteOption;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.join;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.keys;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.messages;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.op;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.payloads;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.removeAll;
import static net.ledok.arenas_ld.gametest.RoomSetupGameTests.waitFor;

/**
 * Faster room setup, phase 3 (4.48.0) regressions: builder copy/paste with preview and undo
 * ({@code BuilderSetup}). Payloads go through the real server receivers ({@link ArenasNetwork#dispatchServer}).
 * Shared by the Fabric and NeoForge holders.
 */
public final class SetupPasteGameTests {
    private static final String NO_PERMISSION = "message.arenas_ld.room_controller.no_permission";

    private SetupPasteGameTests() {
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static EntityDefinition def(String mob, int count, List<BlockPos> offsets, int wave) {
        return new EntityDefinition(mob, List.of(), new EquipmentData(), count, offsets, wave, "", 100);
    }

    private static ResourceKey<Level> dim(GameTestHelper helper) {
        return helper.getLevel().dimension();
    }

    private static void copy(GameTestHelper helper, ServerPlayer player, BlockPos absolute) {
        ArenasNetwork.dispatchServer(new SetupPayloads.Copy(dim(helper), absolute), player);
    }

    /** Copy is done; previews {@code target} with {@code mask} and returns the one plan sent (fails without one). */
    private static SetupPayloads.Plan preview(GameTestHelper helper, ServerPlayer player, BlockPos target, int mask) {
        drain(player);
        ArenasNetwork.dispatchServer(new SetupPayloads.Preview(target, mask), player);
        List<Object> sent = drain(player);
        List<SetupPayloads.Plan> plans = payloads(sent, SetupPayloads.Plan.class);
        if (plans.size() != 1) {
            helper.fail("expected one preview, got " + plans.size() + ": " + keys(messages(sent, true)));
        }
        return plans.getFirst();
    }

    /** Applies {@code plan} and returns everything sent back. */
    private static List<Object> apply(ServerPlayer player, SetupPayloads.Plan plan) {
        drain(player);
        ArenasNetwork.dispatchServer(new SetupPayloads.Apply(plan.token()), player);
        return drain(player);
    }

    private static List<Object> undo(ServerPlayer player) {
        drain(player);
        ArenasNetwork.dispatchServer(new SetupPayloads.Undo(), player);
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

    private static SetupPayloads.State lastState(GameTestHelper helper, List<Object> sent) {
        List<SetupPayloads.State> states = payloads(sent, SetupPayloads.State.class);
        if (states.isEmpty()) {
            helper.fail("no clipboard state sent");
        }
        return states.getLast();
    }

    // ── tests ────────────────────────────────────────────────────────────────

    /**
     * A room pasted onto a differently built room: positions are not offered (not even when the client asks for
     * them), counts stay off by default, the preview names how each spawner was paired (name, link order) and
     * counts the unpaired one; a boss spawner never pairs with a mob spawner, even at the same offset. With every
     * option the names change but the target keeps its own spawn positions; undo restores it all.
     */
    public static void otherLayoutPaste(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos roomA = new BlockPos(0, 1, 0);
        BlockPos s1 = new BlockPos(2, 1, 0);
        BlockPos s2 = new BlockPos(4, 1, 0);
        BlockPos s3 = new BlockPos(6, 1, 0);
        BlockPos roomB = new BlockPos(0, 1, 6);
        BlockPos t1 = new BlockPos(6, 1, 6);
        BlockPos t2 = new BlockPos(4, 1, 7);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(s1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(s2, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(s3, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(t1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(t2, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                RoomControllerBlockEntity a = helper.getBlockEntity(roomA);
                RoomControllerBlockEntity b = helper.getBlockEntity(roomB);
                MobSpawnerBlockEntity src1 = helper.getBlockEntity(s1);
                MobSpawnerBlockEntity src2 = helper.getBlockEntity(s2);
                DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(s3);
                MobSpawnerBlockEntity dst1 = helper.getBlockEntity(t1);
                MobSpawnerBlockEntity dst2 = helper.getBlockEntity(t2);
                a.addSpawner(src1.getBlockPos());
                a.addSpawner(src2.getBlockPos());
                a.addSpawner(boss.getBlockPos());
                b.addSpawner(dst1.getBlockPos());
                b.addSpawner(dst2.getBlockPos());
                a.setRoomName("Template");
                b.setRoomName("Copy");
                src1.setSpawnerName("Archer");
                src1.setEntityDefinition(def("minecraft:skeleton", 4, List.of(new BlockPos(0, 1, 2)), 2));
                src2.setEntityDefinition(def("minecraft:zombie", 3, List.of(), 1));
                boss.setEntityDefinition(def("minecraft:wither_skeleton", 1, List.of(), 3));
                dst1.setSpawnerName("archer");
                List<BlockPos> ownOffsets = List.of(new BlockPos(0, 1, 1));
                dst1.setEntityDefinition(def("minecraft:pig", 1, ownOffsets, 1));
                dst2.setEntityDefinition(def("minecraft:cow", 0, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, a.getBlockPos());
                SetupPayloads.Plan plan = preview(helper, builder, b.getBlockPos(), -1);
                int positions = PasteOption.POSITIONS.bit();
                int counts = PasteOption.COUNTS.bit();
                helper.assertTrue(!plan.sameLayout() && (plan.allowed() & positions) == 0
                    && (plan.mask() & (positions | counts)) == 0, "other layout: no positions, counts off: " + plan);
                helper.assertTrue(anyKey(plan.lines(), "screen.arenas_ld.setup.other_layout")
                        && anyKey(plan.lines(), "screen.arenas_ld.setup.match.name")
                        && anyKey(plan.lines(), "screen.arenas_ld.setup.match.order")
                        && !anyKey(plan.lines(), "screen.arenas_ld.setup.match.offset")
                        && anyKey(plan.lines(), "screen.arenas_ld.setup.line.unmatched"),
                    "the preview names the pairing and the unpaired boss spawner: " + keys(plan.lines()));

                // A client asking for everything still gets no positions.
                plan = preview(helper, builder, b.getBlockPos(), PasteOption.ALL);
                helper.assertTrue((plan.mask() & positions) == 0 && (plan.mask() & counts) != 0,
                    "the server limits the mask to what the target allows: " + plan.mask());
                apply(builder, plan);
                EntityDefinition got1 = dst1.getEntityDefinition();
                helper.assertTrue(got1.mobId().equals("minecraft:skeleton") && got1.spawnCount() == 4
                        && got1.wave() == 2 && got1.spawnOffsets().equals(ownOffsets),
                    "the name-paired spawner took the mob but kept its positions: " + got1);
                helper.assertTrue(dst1.getSpawnerName().equals("Archer") && b.getRoomName().equals("Template"),
                    "names pasted with every option: " + dst1.getSpawnerName() + " / " + b.getRoomName());
                helper.assertTrue(dst2.getEntityDefinition().mobId().equals("minecraft:zombie"),
                    "the order-paired spawner took the zombie: " + dst2.getEntityDefinition());
                helper.assertTrue(boss.getEntityDefinition().mobId().equals("minecraft:wither_skeleton"),
                    "the source boss spawner is untouched");
                helper.assertTrue(b.getSpawnerPositions().equals(List.of(dst1.getBlockPos(), dst2.getBlockPos())),
                    "links are never pasted: " + b.getSpawnerPositions());

                undo(builder);
                helper.assertTrue(dst1.getEntityDefinition().mobId().equals("minecraft:pig")
                        && dst1.getSpawnerName().equals("archer") && dst2.getEntityDefinition().mobId().equals("minecraft:cow")
                        && b.getRoomName().equals("Copy") && dst1.getEntityDefinition().spawnCount() == 1,
                    "undo restores the room and both spawners: " + dst1.getEntityDefinition() + " " + b.getRoomName());
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Onto a copy with the same layout the goal zone, protect position, respawn points and spawn positions are
     * pasted by default.
     */
    public static void sameLayoutPositions(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos roomA = new BlockPos(0, 1, 0);
        BlockPos spawnerA = new BlockPos(2, 1, 0);
        BlockPos roomB = new BlockPos(0, 1, 6);
        BlockPos spawnerB = new BlockPos(2, 1, 6);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                RoomControllerBlockEntity a = helper.getBlockEntity(roomA);
                RoomControllerBlockEntity b = helper.getBlockEntity(roomB);
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                a.addSpawner(sa.getBlockPos());
                b.addSpawner(sb.getBlockPos());
                RoomObjectiveConfig base = RoomObjectiveConfig.DEFAULT;
                a.setObjective(new RoomObjectiveConfig(RoomObjectiveConfig.Type.REACH_ZONE, base.surviveSeconds(), 5,
                    base.protectMobId(), base.protectStationary(), Optional.empty(), List.of(), 60,
                    Optional.empty(), Optional.empty(), 4));
                a.setZone(helper.absolutePos(new BlockPos(1, 1, 2)), helper.absolutePos(new BlockPos(3, 2, 3)));
                a.setProtectPos(helper.absolutePos(new BlockPos(1, 2, 0)));
                a.addRespawnPointOffset(new BlockPos(1, 0, 1));
                sa.setEntityDefinition(def("minecraft:zombie", 2, List.of(new BlockPos(0, 1, 1), new BlockPos(0, 1, 2)), 1));
                sb.setEntityDefinition(def("minecraft:pig", 0, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, a.getBlockPos());
                SetupPayloads.Plan plan = preview(helper, builder, b.getBlockPos(), -1);
                helper.assertTrue(plan.sameLayout() && PasteOption.POSITIONS.in(plan.mask())
                        && PasteOption.COUNTS.in(plan.mask()) && anyKey(plan.lines(), "screen.arenas_ld.setup.same_layout"),
                    "same layout: positions and counts on: " + plan);
                apply(builder, plan);
                RoomObjectiveConfig got = b.getObjective();
                RoomObjectiveConfig want = a.getObjective();
                helper.assertTrue(got.type() == RoomObjectiveConfig.Type.REACH_ZONE && got.maxAliveMobs() == 4
                    && got.entryPercent() == 60, "the objective settings were pasted: " + got);
                helper.assertTrue(want.zoneCornerA().isPresent() && got.zoneCornerA().equals(want.zoneCornerA())
                        && got.zoneCornerB().equals(want.zoneCornerB()) && got.protectOffset().isPresent()
                        && got.protectOffset().equals(want.protectOffset()),
                    "the goal zone and protect position were pasted: " + got);
                helper.assertTrue(b.getRespawnPointOffsets().equals(a.getRespawnPointOffsets()),
                    "the respawn points were pasted: " + b.getRespawnPointOffsets());
                helper.assertTrue(sb.getEntityDefinition().spawnOffsets().equals(sa.getEntityDefinition().spawnOffsets())
                    && sb.getEntityDefinition().spawnCount() == 2, "spawn positions and count: " + sb.getEntityDefinition());
                helper.assertTrue(b.getZoneCornerA().equals(b.getBlockPos().offset(got.zoneCornerA().get())),
                    "the zone is relative to the target room");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * A spawner with attributes, equipment and summon data pasted onto a spawner with 3 spawn positions: the mob
     * setup and wave change, its positions and count stay. {@code /arenasld room undo} restores it.
     */
    public static void spawnerPasteKeepsPositions(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                EquipmentData gear = new EquipmentData();
                gear.items[0] = new ItemStack(Items.DIAMOND_HELMET);
                gear.chances[0] = 50;
                sa.setEntityDefinition(new EntityDefinition("minecraft:husk",
                    List.of(new AttributeData("minecraft:generic.max_health", 80.0)), gear, 5, List.of(), 3,
                    "{Glowing:1b}", 100));
                List<BlockPos> own = List.of(new BlockPos(0, 1, 1), new BlockPos(1, 1, 1), new BlockPos(1, 1, 0));
                sb.setEntityDefinition(def("minecraft:pig", 3, own, 1));
                sb.setSpawnerName("Pen");

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, sa.getBlockPos());
                SetupPayloads.Plan plan = preview(helper, builder, sb.getBlockPos(), -1);
                helper.assertTrue(!plan.room() && PasteOption.MOBS.in(plan.mask()) && PasteOption.WAVES.in(plan.mask())
                        && !PasteOption.COUNTS.in(plan.mask()) && !PasteOption.NAME.in(plan.mask())
                        && PasteOption.COUNTS.in(plan.allowed()) && PasteOption.NAME.in(plan.allowed()),
                    "a target with positions keeps its count by default: " + plan);
                apply(builder, plan);
                EntityDefinition got = sb.getEntityDefinition();
                helper.assertTrue(got.mobId().equals("minecraft:husk") && got.attributes().size() == 1
                        && ItemStack.matches(got.equipment().items[0], gear.items[0]) && got.equipment().chances[0] == 50
                        && got.nbt().equals("{Glowing:1b}") && got.wave() == 3,
                    "mob, attributes, equipment, summon data and wave pasted: " + got);
                helper.assertTrue(got.spawnOffsets().equals(own) && got.spawnCount() == 3 && sb.getSpawnerName().equals("Pen"),
                    "positions, count and name stay: " + got + " " + sb.getSpawnerName());
                helper.assertTrue(got.equipment() != sa.getEntityDefinition().equipment()
                        && got.equipment().items[0] != sa.getEntityDefinition().equipment().items[0],
                    "the equipment is a copy, not shared with the source");

                List<Object> sent = command(builder, "arenasld room undo");
                EntityDefinition back = sb.getEntityDefinition();
                helper.assertTrue(back.mobId().equals("minecraft:pig") && back.attributes().isEmpty()
                        && back.equipment().items[0].isEmpty() && back.nbt().isEmpty() && back.wave() == 1
                        && back.spawnOffsets().equals(own),
                    "the undo command restores the spawner: " + back + " " + keys(allMessages(sent)));
                helper.assertTrue(anyKey(messages(sent, false), "message.arenas_ld.setup.undo.done"),
                    "the undo is confirmed in chat: " + keys(allMessages(sent)));
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * The target changes after the preview: Apply writes nothing and sends a new preview with the "changed since"
     * note, whose token then works. A new Copy drops the old preview.
     */
    public static void changedSincePreview(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        BlockPos spawnerC = new BlockPos(5, 1, 6);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerC, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                MobSpawnerBlockEntity sc = helper.getBlockEntity(spawnerC);
                sa.setEntityDefinition(def("minecraft:husk", 2, List.of(), 2));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                sc.setEntityDefinition(def("minecraft:sheep", 1, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, sa.getBlockPos());
                SetupPayloads.Plan plan = preview(helper, builder, sb.getBlockPos(), -1);
                // Another builder (or a tool click) changes the target in between.
                sb.setEntityDefinition(def("minecraft:cow", 1, List.of(), 1));
                List<Object> sent = apply(builder, plan);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:cow"),
                    "a changed target is not written: " + sb.getEntityDefinition());
                List<SetupPayloads.Plan> again = payloads(sent, SetupPayloads.Plan.class);
                helper.assertTrue(again.size() == 1 && RoomSetupGameTests.hasKey(again.getFirst().note(),
                    "message.arenas_ld.setup.changed_since") && again.getFirst().token() != plan.token(),
                    "a fresh preview with the note: " + again);
                apply(builder, again.getFirst());
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:husk"),
                    "the fresh preview's token pastes: " + sb.getEntityDefinition());

                // Copy again after a preview: the old token is dead.
                plan = preview(helper, builder, sc.getBlockPos(), -1);
                copy(helper, builder, sb.getBlockPos());
                sent = apply(builder, plan);
                helper.assertTrue(sc.getEntityDefinition().mobId().equals("minecraft:sheep")
                        && anyKey(messages(sent, true), "message.arenas_ld.setup.plan_expired"),
                    "a new copy drops the old preview: " + keys(allMessages(sent)));
                // An applied token can't be replayed.
                SetupPayloads.Plan once = preview(helper, builder, sc.getBlockPos(), -1);
                apply(builder, once);
                sc.setEntityDefinition(def("minecraft:sheep", 1, List.of(), 1));
                apply(builder, once);
                helper.assertTrue(sc.getEntityDefinition().mobId().equals("minecraft:sheep"),
                    "a used token writes nothing again");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Eleven pastes: only the last ten can be undone, by packet and by command, newest first; the state tells the
     * undo depth.
     */
    public static void undoDepth(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                // Each paste brings another mob, so each undo has exactly its own paste to revert (undo reverts only
                // what the paste changed and is unchanged since).
                List<String> mobs = List.of("minecraft:zombie", "minecraft:husk", "minecraft:skeleton", "minecraft:stray",
                    "minecraft:creeper", "minecraft:spider", "minecraft:cow", "minecraft:sheep", "minecraft:chicken",
                    "minecraft:wolf", "minecraft:fox");
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                List<Object> sent = List.of();
                for (int i = 0; i < 11; i++) {
                    sa.setEntityDefinition(def(mobs.get(i), 1, List.of(), 1));
                    copy(helper, builder, sa.getBlockPos());
                    sent = apply(builder, preview(helper, builder, sb.getBlockPos(), -1));
                    helper.assertTrue(sb.getEntityDefinition().mobId().equals(mobs.get(i)), "paste " + i);
                }
                SetupPayloads.State state = lastState(helper, sent);
                helper.assertTrue(state.kind() == SetupPayloads.State.SPAWNER && state.undoDepth() == 10,
                    "ten pastes kept for undo: " + state);
                for (int i = 10; i >= 1; i--) {
                    sent = i % 2 == 0 ? undo(builder) : command(builder, "arenasld room undo");
                    helper.assertTrue(sb.getEntityDefinition().mobId().equals(mobs.get(i - 1)),
                        "undo " + i + " restores paste " + i + "'s before-state: " + sb.getEntityDefinition());
                }
                helper.assertTrue(lastState(helper, sent).undoDepth() == 0, "nothing left to undo");
                sent = undo(builder);
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.undo.none")
                    && sb.getEntityDefinition().mobId().equals(mobs.getFirst()),
                    "the eleventh undo has nothing: " + keys(allMessages(sent)));
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Live edits are allowed (LeDok 2026-11-28): pasting onto a room with a run on it writes the setup, adds the
     * "next wave" note and leaves the run (activation, alive mobs) alone.
     */
    public static void livePasteAllowed(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos roomA = new BlockPos(0, 1, 0);
        BlockPos spawnerA = new BlockPos(2, 1, 0);
        BlockPos roomB = new BlockPos(0, 1, 6);
        BlockPos spawnerB = new BlockPos(2, 1, 6);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity a = helper.getBlockEntity(roomA);
            RoomControllerBlockEntity b = helper.getBlockEntity(roomB);
            MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
            MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                a.addSpawner(sa.getBlockPos());
                b.addSpawner(sb.getBlockPos());
                sa.setEntityDefinition(def("minecraft:zombie", 2, List.of(), 1));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                b.activate(level, TierConfig.defaultFor(DifficultyTier.EASY), 1.0);
                helper.assertTrue(b.isActivated() && !b.isCleared(), "the target room runs");
                List<UUID> alive = List.copyOf(b.getAliveMobs());

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, a.getBlockPos());
                List<Object> sent = apply(builder, preview(helper, builder, b.getBlockPos(), -1));
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:zombie"),
                    "a live room is pasted: " + sb.getEntityDefinition());
                helper.assertTrue(anyKey(messages(sent, false), "message.arenas_ld.dungeon_tool.copy.live_note"),
                    "the chat line says it applies from the next wave: " + keys(allMessages(sent)));
                helper.assertTrue(b.isActivated() && !b.isCleared() && List.copyOf(b.getAliveMobs()).equals(alive),
                    "the run is left alone: " + b.getAliveMobs());
                undo(builder);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:pig") && b.isActivated(),
                    "a live room is undone too, run kept");
            } finally {
                removeAll(helper, made);
                for (UUID uuid : List.copyOf(b.getAliveMobs())) {
                    Entity mob = level.getEntity(uuid);
                    if (mob != null) {
                        mob.discard();
                    }
                }
                b.reset(level);
            }
            helper.succeed();
        });
    }

    /**
     * A creative non-op is refused with "no permission" on Copy, Preview, Apply and Undo, and has no undo command;
     * nothing changes. An op who loses op can't undo either; with op back, the undo is still there.
     */
    public static void nonOpRefused(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                sa.setEntityDefinition(def("minecraft:zombie", 1, List.of(), 1));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, sa.getBlockPos());
                apply(builder, preview(helper, builder, sb.getBlockPos(), -1));
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:zombie"), "the op pasted");

                ServerPlayer stranger = join(helper, moddedClient, made);
                stranger.setGameMode(GameType.CREATIVE);
                drain(stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.Copy(dim(helper), sb.getBlockPos()), stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.Preview(sa.getBlockPos(), -1), stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.Apply(0L), stranger);
                ArenasNetwork.dispatchServer(new SetupPayloads.Undo(), stranger);
                List<Object> sent = drain(stranger);
                long refusals = messages(sent, false).stream()
                    .filter(m -> RoomSetupGameTests.hasKey(m, NO_PERMISSION)).count();
                helper.assertTrue(refusals == 4, "four packets, four refusals: " + keys(allMessages(sent)));
                helper.assertTrue(payloads(sent, SetupPayloads.Plan.class).isEmpty()
                    && payloads(sent, SetupPayloads.State.class).isEmpty(), "a non-op gets no preview or state");
                command(stranger, "arenasld room undo");
                helper.assertTrue(sa.getEntityDefinition().mobId().equals("minecraft:zombie")
                    && sb.getEntityDefinition().mobId().equals("minecraft:zombie"), "the non-op changed nothing");

                // The builder loses op: the undo is refused, then works again with op back.
                MinecraftServer server = builder.server;
                server.getPlayerList().getOps().remove(builder.getGameProfile());
                sent = undo(builder);
                helper.assertTrue(anyKey(messages(sent, false), NO_PERMISSION)
                    && sb.getEntityDefinition().mobId().equals("minecraft:zombie"), "a deopped builder can't undo");
                op(builder);
                undo(builder);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:pig"),
                    "the undo was kept: " + sb.getEntityDefinition());
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /** Logging out empties the clipboard, the preview and the undo history. */
    public static void logoutClears(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                sa.setEntityDefinition(def("minecraft:zombie", 1, List.of(), 1));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, sa.getBlockPos());
                apply(builder, preview(helper, builder, sb.getBlockPos(), -1));
                SetupPayloads.Plan pending = preview(helper, builder, sb.getBlockPos(), -1);

                ArenasEvents.firePlayer(ArenasEvents.PLAYER_DISCONNECT, builder, builder.server);
                List<Object> sent = apply(builder, pending);
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.plan_expired"),
                    "the preview is gone: " + keys(allMessages(sent)));
                drain(builder);
                ArenasNetwork.dispatchServer(new SetupPayloads.Preview(sa.getBlockPos(), -1), builder);
                sent = drain(builder);
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.clipboard_empty"),
                    "the clipboard is empty: " + keys(allMessages(sent)));
                sent = undo(builder);
                helper.assertTrue(anyKey(messages(sent, true), "message.arenas_ld.setup.undo.none")
                    && sb.getEntityDefinition().mobId().equals("minecraft:zombie"), "the undo history is empty");
                drain(builder);
                net.ledok.arenas_ld.dungeon.setup.BuilderSetup.sendState(builder);
                SetupPayloads.State state = lastState(helper, drain(builder));
                helper.assertTrue(state.kind() == SetupPayloads.State.EMPTY && state.undoDepth() == 0,
                    "the state is empty: " + state);
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /** A paste and its undo are in the admin change log as setup_paste and setup_paste_undo, with the old values. */
    public static void adminLogEntries(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            List<ServerPlayer> made = new ArrayList<>();
            AtomicReference<List<AdminLog.Entry>> afterPaste = new AtomicReference<>();
            AtomicReference<List<AdminLog.Entry>> afterUndo = new AtomicReference<>();
            ServerPlayer builder;
            String name;
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                sa.setEntityDefinition(def("minecraft:zombie", 1, List.of(), 1));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                builder = join(helper, moddedClient, made);
                op(builder);
                name = builder.getGameProfile().getName();
                copy(helper, builder, sa.getBlockPos());
                apply(builder, preview(helper, builder, sb.getBlockPos(), -1));
                AdminLog.read(server, e -> name.equals(e.actor), 20, afterPaste::set);
            } catch (RuntimeException e) {
                removeAll(helper, made);
                throw e;
            }
            ServerPlayer actor = builder;
            waitFor(helper, 60, () -> afterPaste.get() != null, "the first log read", () -> {
                try {
                    List<AdminLog.Entry> entries = afterPaste.get();
                    helper.assertTrue(entries.stream().anyMatch(e -> e.via != null && e.via.contains("setup_paste")
                            && e.changes != null && e.changes.stream().anyMatch(c -> c.old() != null && c.old().contains("pig"))),
                        "the paste is logged with the old mob: " + describe(entries));
                    undo(actor);
                    AdminLog.read(server, e -> name.equals(e.actor), 20, afterUndo::set);
                } catch (RuntimeException e) {
                    removeAll(helper, made);
                    throw e;
                }
                waitFor(helper, 60, () -> afterUndo.get() != null, "the second log read", () -> {
                    try {
                        List<AdminLog.Entry> entries = afterUndo.get();
                        helper.assertTrue(entries.stream().anyMatch(e -> e.via != null && e.via.contains("setup_paste_undo")
                                && e.changes != null && e.changes.stream().anyMatch(c -> c.old() != null && c.old().contains("zombie"))),
                            "the undo is logged with the old mob: " + describe(entries));
                    } finally {
                        removeAll(helper, made);
                    }
                    helper.succeed();
                });
            });
        });
    }

    /**
     * Undo reverts only what the paste changed and nobody changed since. Room B gets only MOBS from room A; then the
     * builder edits B's reward, the pasted spawner's count, and the unmatched spawner's wave. Undo puts the old mob
     * back and keeps all three later edits. A part the paste changed and that was edited again since is kept too,
     * and named in the undo message.
     */
    public static void undoKeepsLaterEdits(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos roomA = new BlockPos(0, 1, 0);
        BlockPos s1 = new BlockPos(2, 1, 0);
        BlockPos roomB = new BlockPos(0, 1, 6);
        BlockPos t1 = new BlockPos(2, 1, 6);
        BlockPos t2 = new BlockPos(4, 1, 6);
        BlockPos lone = new BlockPos(6, 1, 0);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(s1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(t1, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(t2, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(lone, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                RoomControllerBlockEntity a = helper.getBlockEntity(roomA);
                RoomControllerBlockEntity b = helper.getBlockEntity(roomB);
                MobSpawnerBlockEntity src = helper.getBlockEntity(s1);
                MobSpawnerBlockEntity dst = helper.getBlockEntity(t1);
                MobSpawnerBlockEntity other = helper.getBlockEntity(t2);
                MobSpawnerBlockEntity single = helper.getBlockEntity(lone);
                a.addSpawner(src.getBlockPos());
                b.addSpawner(dst.getBlockPos());
                b.addSpawner(other.getBlockPos());
                a.setRoomReward(new RoomRewardConfig("", List.of(), 10L, 0, List.of()));
                src.setEntityDefinition(def("minecraft:skeleton", 4, List.of(), 2));
                dst.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                other.setEntityDefinition(def("minecraft:cow", 1, List.of(), 1));
                single.setEntityDefinition(def("minecraft:pig", 1, List.of(), 1));
                RoomRewardConfig ownReward = new RoomRewardConfig("", List.of(), 20L, 0, List.of());
                b.setRoomReward(ownReward);

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, a.getBlockPos());
                apply(builder, preview(helper, builder, b.getBlockPos(), PasteOption.MOBS.bit()));
                helper.assertTrue(dst.getEntityDefinition().mobId().equals("minecraft:skeleton")
                        && b.getRoomReward().equals(ownReward), "only the mob is pasted: " + dst.getEntityDefinition());

                // Later edits to parts the paste never touched.
                RoomRewardConfig newReward = new RoomRewardConfig("", List.of(), 99L, 0, List.of());
                b.setRoomReward(newReward);
                EntityDefinition d = dst.getEntityDefinition();
                dst.setEntityDefinition(new EntityDefinition(d.mobId(), d.attributes(), d.equipment(), 7,
                    d.spawnOffsets(), d.wave(), d.nbt(), d.splitStrength()));
                other.setEntityDefinition(def("minecraft:cow", 1, List.of(), 4));

                List<Object> sent = undo(builder);
                EntityDefinition back = dst.getEntityDefinition();
                helper.assertTrue(back.mobId().equals("minecraft:pig") && back.spawnCount() == 7,
                    "the pasted mob goes back, the later count stays: " + back + " " + keys(allMessages(sent)));
                helper.assertTrue(b.getRoomReward().equals(newReward) && other.getEntityDefinition().wave() == 4,
                    "the later reward and the unmatched spawner's wave stay: " + b.getRoomReward() + " "
                        + other.getEntityDefinition());
                helper.assertTrue(!anyKey(allMessages(sent), "message.arenas_ld.setup.undo.kept"),
                    "nothing the paste wrote was edited since: " + keys(allMessages(sent)));

                // A pasted part edited again since: kept, and named.
                copy(helper, builder, src.getBlockPos());
                apply(builder, preview(helper, builder, single.getBlockPos(), -1));
                helper.assertTrue(single.getEntityDefinition().mobId().equals("minecraft:skeleton")
                    && single.getEntityDefinition().wave() == 2, "spawner pasted: " + single.getEntityDefinition());
                EntityDefinition p = single.getEntityDefinition();
                single.setEntityDefinition(new EntityDefinition("minecraft:stray", p.attributes(), p.equipment(),
                    p.spawnCount(), p.spawnOffsets(), p.wave(), p.nbt(), p.splitStrength()));
                sent = undo(builder);
                helper.assertTrue(single.getEntityDefinition().mobId().equals("minecraft:stray")
                        && single.getEntityDefinition().wave() == 1,
                    "the re-edited mob stays, the pasted wave goes back: " + single.getEntityDefinition());
                helper.assertTrue(anyKey(messages(sent, false), "message.arenas_ld.setup.undo.kept")
                        && anyKey(messages(sent, false), "message.arenas_ld.dungeon_tool.copy.part.mob"),
                    "the kept part is named: " + keys(allMessages(sent)));
                SetupPayloads.State state = lastState(helper, sent);
                helper.assertTrue(!state.warn() && anyKey(List.of(state.notice()), "message.arenas_ld.setup.undo.done"),
                    "the undo result is sent as a notice: " + state);
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Only what comes from the clipboard is sanitized: a target with an out-of-range wave (0) and a reward effect
     * longer than the editor allows keeps both through a paste that doesn't take them, the preview doesn't list them
     * as changes, and undo puts the exact old values back.
     */
    public static void pasteKeepsUnsanitizedTargetValues(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos spawnerA = new BlockPos(1, 1, 1);
        BlockPos spawnerB = new BlockPos(5, 1, 1);
        BlockPos roomA = new BlockPos(1, 1, 5);
        BlockPos roomB = new BlockPos(5, 1, 5);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                RoomControllerBlockEntity ra = helper.getBlockEntity(roomA);
                RoomControllerBlockEntity rb = helper.getBlockEntity(roomB);
                sa.setEntityDefinition(def("minecraft:husk", 2, List.of(), 3));
                sb.setEntityDefinition(def("minecraft:pig", 1, List.of(), 0)); // an old save: wave 0
                ra.setRoomName("Template");
                RoomRewardConfig longEffect = new RoomRewardConfig("",
                    List.of(new RoomEffectData("minecraft:speed", 7200, 1)), 0L, 0, List.of());
                rb.setRoomReward(longEffect);

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                copy(helper, builder, sa.getBlockPos());
                SetupPayloads.Plan plan = preview(helper, builder, sb.getBlockPos(), PasteOption.MOBS.bit());
                helper.assertTrue(!anyKey(plan.lines(), "message.arenas_ld.dungeon_tool.copy.part.wave"),
                    "an unpasted wave is not a change: " + plan.lines());
                apply(builder, plan);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:husk")
                    && sb.getEntityDefinition().wave() == 0, "the target's own wave stays: " + sb.getEntityDefinition());
                undo(builder);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:pig")
                    && sb.getEntityDefinition().wave() == 0, "undo restores exactly: " + sb.getEntityDefinition());

                copy(helper, builder, ra.getBlockPos());
                plan = preview(helper, builder, rb.getBlockPos(), PasteOption.NAME.bit());
                helper.assertTrue(!anyKey(plan.lines(), "message.arenas_ld.dungeon_tool.copy.part.reward"),
                    "an unpasted reward is not a change: " + plan.lines());
                apply(builder, plan);
                helper.assertTrue(rb.getRoomName().equals("Template") && rb.getRoomReward().equals(longEffect),
                    "the target's own reward stays as it was: " + rb.getRoomReward());
                undo(builder);
                helper.assertTrue(rb.getRoomName().isEmpty() && rb.getRoomReward().equals(longEffect),
                    "undo restores the name, the reward untouched: " + rb.getRoomReward());
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Wrong targets get a reason and no preview: a room onto a spawner, a spawner onto a room, a block onto
     * itself. The Plan and State payloads survive a network round trip.
     */
    public static void wrongTargetsAndRoundTrip(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos room = new BlockPos(1, 1, 1);
        BlockPos spawner = new BlockPos(5, 1, 1);
        helper.setBlock(room, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawner, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                BlockPos roomAbs = helper.absolutePos(room);
                BlockPos spawnerAbs = helper.absolutePos(spawner);
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                record Case(BlockPos from, BlockPos onto, String key) {
                }
                for (Case c : List.of(new Case(roomAbs, spawnerAbs, "message.arenas_ld.setup.needs_room"),
                        new Case(spawnerAbs, roomAbs, "message.arenas_ld.setup.needs_spawner"),
                        new Case(roomAbs, roomAbs, "message.arenas_ld.dungeon_tool.copy.same_block"),
                        new Case(spawnerAbs, spawnerAbs, "message.arenas_ld.dungeon_tool.copy.same_block"))) {
                    copy(helper, builder, c.from());
                    drain(builder);
                    ArenasNetwork.dispatchServer(new SetupPayloads.Preview(c.onto(), -1), builder);
                    List<Object> sent = drain(builder);
                    helper.assertTrue(payloads(sent, SetupPayloads.Plan.class).isEmpty()
                        && anyKey(messages(sent, true), c.key()), c.key() + ": " + keys(allMessages(sent)));
                    // The refusal also reaches an open screen (the action bar is drawn under it), as a warning.
                    SetupPayloads.State refused = lastState(helper, sent);
                    helper.assertTrue(refused.warn() && refused.hasNotice() && anyKey(List.of(refused.notice()), c.key()),
                        c.key() + " is sent as a warning notice: " + refused);
                }
                // A copy of a block that isn't a room or spawner keeps the clipboard as it was.
                ArenasNetwork.dispatchServer(new SetupPayloads.Copy(dim(helper), helper.absolutePos(new BlockPos(3, 1, 3))), builder);
                drain(builder);
                net.ledok.arenas_ld.dungeon.setup.BuilderSetup.sendState(builder);
                helper.assertTrue(lastState(helper, drain(builder)).kind() == SetupPayloads.State.SPAWNER,
                    "copying air leaves the clipboard alone");

                copy(helper, builder, roomAbs);
                SetupPayloads.Plan plan = new SetupPayloads.Plan(123456789012L, roomAbs, true,
                    Component.literal("Paste Hall onto Hall 2"), PasteOption.ALL, 5, true,
                    List.of(Component.literal("line 1"), Component.translatable("screen.arenas_ld.setup.same_layout")), 2,
                    Component.translatable("message.arenas_ld.setup.changed_since"));
                var registries = helper.getLevel().registryAccess();
                SetupPayloads.Plan back = roundTrip(registries, plan, SetupPayloads.Plan.STREAM_CODEC);
                helper.assertTrue(back.equals(plan), "Plan round trip: " + back);
                SetupPayloads.State state = new SetupPayloads.State(SetupPayloads.State.ROOM,
                    Component.literal("Hall"), 7, Component.literal("Spawner"),
                    Component.translatable("message.arenas_ld.setup.needs_room"), true);
                helper.assertTrue(roundTrip(registries, state, SetupPayloads.State.STREAM_CODEC).equals(state),
                    "State round trip");
                SetupPayloads.Copy copy = new SetupPayloads.Copy(dim(helper), roomAbs);
                helper.assertTrue(roundTrip(registries, copy, SetupPayloads.Copy.STREAM_CODEC).equals(copy), "Copy round trip");
                SetupPayloads.Preview preview = new SetupPayloads.Preview(spawnerAbs, -1);
                helper.assertTrue(roundTrip(registries, preview, SetupPayloads.Preview.STREAM_CODEC).equals(preview),
                    "Preview round trip (mask -1)");
                SetupPayloads.Apply apply = new SetupPayloads.Apply(-42L);
                helper.assertTrue(roundTrip(registries, apply, SetupPayloads.Apply.STREAM_CODEC).equals(apply), "Apply round trip");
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
