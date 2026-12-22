package net.ledok.arenas_ld.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFiles;
import net.ledok.arenas_ld.dungeon.file.FileDungeon;
import net.ledok.arenas_ld.dungeon.file.FileRoom;
import net.ledok.arenas_ld.dungeon.proximity.ProximityMachine;
import net.ledok.arenas_ld.dungeon.run.DungeonOutcome;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.ProximityRun;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 4.63.0 proximity progression, on a synthetic dungeon built in the test space (8×8×8): a stone floor with a bend
 * (the court, entered from the gate's corner), a corridor, the hall with a second trigger on a side route, and the
 * keep one floor up (a stone deck at y 4) with the final boss. The test players don't walk: they are teleported, as
 * a party member would walk in. Every mob has {@code NoAI}, so nothing moves out of the test space.
 *
 * <pre>
 *   z
 *   7  . . . h h K K K     h = hall's side-route trigger, K = keep (upper deck, trigger at y 5-6)
 *   6  . H . h h K K K     H = hall's mob
 *   5  h h h c c K K K     h = hall's main trigger (x 0-2, z 3-5), c = corridor (transit, x 3-4)
 *   4  h h h c c K K K
 *   3  h h h c c . . .
 *   2  . . . t t a a t     t = court's trigger (x 3-7, z 0-2), a = the court's alternative spots
 *   1  . E . t t p p t     p = the court's own spots, E = the entrance (gate)
 *   0  A . . t t t t t     A = the boss spawner (anchor)
 *      0 1 2 3 4 5 6 7  x
 * </pre>
 */
public final class ProximityDungeonGameTests {
    private static final BlockPos ANCHOR = new BlockPos(0, 1, 0);
    private static final BlockPos CONTROLLER = new BlockPos(7, 1, 7);
    private static final BlockPos ENTRANCE = new BlockPos(1, 1, 1);
    private static final BlockPos IN_COURT = new BlockPos(4, 1, 1);
    private static final BlockPos HALL_SIDE_ROUTE = new BlockPos(3, 1, 6);
    private static final BlockPos IN_KEEP = new BlockPos(7, 5, 5);

    /** Positions are relative to the anchor (test position minus 0 1 0). */
    static final String FILE = """
        {
          "progression": "proximity",
          "startRoom": "gate", "finalRoom": "keep",
          "encounters": ["court", "hall", "keep"],
          "proximity": { "warningTicks": 20, "checkInterval": 2, "retryTicks": 10, "maxRetries": 3 },
          "testNoPayout": true,
          "rooms": {
            "gate": { "name": "Gate", "respawns": [[1, 0, 1]] },
            "corridor": { "name": "Corridor", "box": [[3, 0, 3], [4, 2, 5]] },
            "court": { "name": "Court", "triggers": [ [[3, 0, 0], [7, 2, 2]] ], "respawns": [[4, 0, 0]],
              "spawns": [ { "at": [5, -1, 1], "mobId": "minecraft:husk", "spawnCount": 2, "nbt": "{NoAI:1b}",
                            "spawnOffsets": [[0, 1, 0], [1, 1, 0]], "alternatives": [[0, 1, 1], [1, 1, 1]] } ] },
            "hall": { "name": "Hall", "triggers": [ [[0, 0, 3], [2, 2, 5]], [[3, 0, 6], [4, 1, 7]] ],
              "respawns": [[1, 0, 3]],
              "spawns": [ { "at": [1, -1, 6], "mobId": "minecraft:husk", "nbt": "{NoAI:1b}" } ] },
            "keep": { "name": "Keep", "triggers": [ [[5, 4, 4], [7, 5, 7]] ], "respawns": [[5, 4, 5]],
              "objective": { "type": "kill_boss" },
              "spawns": [ { "at": [6, 3, 6], "mobId": "minecraft:vindicator", "boss": true, "nbt": "{NoAI:1b}" },
                          { "at": [5, 3, 4], "mobId": "minecraft:husk", "nbt": "{NoAI:1b}" } ] }
          }
        }
        """;

    private ProximityDungeonGameTests() {
    }

    // ── the tests ────────────────────────────────────────────────────────────

    /**
     * The whole path: nothing spawns while the party waits at the entrance; a scout in a later encounter's trigger
     * starts nothing; entering the court warns, leaving cancels, re-entering warns afresh and spawns the pack once;
     * a retreat leaves the pack owned and not refilled; the side route starts the hall; the keep upstairs is won only
     * when its tracked boss dies, and a testNoPayout run pays nothing.
     */
    public static void encounters(GameTestHelper helper) {
        setUp(helper, FILE, (ctx) -> {
            DungeonRun run = ctx.run;
            ProximityRun progress = run.proximity();
            FileRoom court = ctx.dungeon.room("court");
            FileRoom hall = ctx.dungeon.room("hall");
            FileRoom keep = ctx.dungeon.room("keep");
            Set<UUID> pack = new HashSet<>();
            int[] warningAtReentry = new int[1];
            new Script(helper, ctx.cleanup)
                .check("a proximity run starts at the court", () -> progress != null && progress.current().equals("court")
                    && state(run) == ProximityMachine.State.DORMANT)
                .idle(30)
                .check("nothing spawns while the party waits at the entrance", () -> runMobs(helper).isEmpty()
                    && !court.isActivated() && state(run) == ProximityMachine.State.DORMANT)
                .check("the party arrived at the entrance", () -> ctx.player.blockPosition().equals(helper.absolutePos(ENTRANCE)))
                .then(() -> moveTo(helper, ctx.player, HALL_SIDE_ROUTE))
                .idle(20)
                .check("a scout in the hall's trigger starts nothing", () -> runMobs(helper).isEmpty()
                    && !hall.isActivated() && state(run) == ProximityMachine.State.DORMANT)
                .then(() -> moveTo(helper, ctx.player, IN_COURT))
                .waitFor("the court warns", 6, () -> state(run) == ProximityMachine.State.WARNING)
                .idle(8)
                .check("still warning", () -> state(run) == ProximityMachine.State.WARNING && runMobs(helper).isEmpty())
                .then(() -> moveTo(helper, ctx.player, ENTRANCE))
                .waitFor("leaving cancels the warning", 4, () -> state(run) == ProximityMachine.State.DORMANT)
                .idle(25)
                .check("a cancelled warning spawns nothing", () -> runMobs(helper).isEmpty() && !court.isActivated())
                .then(() -> moveTo(helper, ctx.player, IN_COURT))
                .waitFor("re-entering warns again", 6, () -> state(run) == ProximityMachine.State.WARNING)
                .then(() -> warningAtReentry[0] = progress.machine().warningLeft())
                .check("a fresh warning", () -> warningAtReentry[0] >= 17)
                .waitFor("the court's pack spawns", 30, () -> state(run) == ProximityMachine.State.ACTIVE)
                .check("two mobs on their own spots", () -> {
                    pack.addAll(court.getAliveMobs());
                    return pack.size() == 2 && runMobs(helper).size() == 2
                        && positions(helper, pack).equals(Set.of(new BlockPos(5, 1, 1), new BlockPos(6, 1, 1)));
                }, () -> "pack " + positions(helper, court.getAliveMobs()) + " run mobs " + runMobs(helper).size())
                .then(() -> moveTo(helper, ctx.player, ENTRANCE))
                .idle(30)
                .check("a retreat leaves the pack owned and not refilled", () -> state(run) == ProximityMachine.State.ACTIVE
                    && court.getAliveMobs().equals(pack) && runMobs(helper).size() == 2
                    && pack.stream().allMatch(uuid -> ArenasLdMod.DUNGEON_MANAGER.getRunForEntity(uuid) == run))
                .then(() -> kill(helper, pack))
                .waitFor("the court clears, the hall is next", 40, () -> progress.current().equals("hall"))
                .check("the court is cleared", () -> progress.cleared().equals(List.of("court")) && court.isCleared())
                .then(() -> moveTo(helper, ctx.player, HALL_SIDE_ROUTE))
                .waitFor("the side route starts the hall", 40, () -> state(run) == ProximityMachine.State.ACTIVE
                    && hall.getAliveMobs().size() == 1)
                .then(() -> kill(helper, hall.getAliveMobs()))
                .waitFor("the keep is next", 40, () -> progress.current().equals("keep"))
                .then(() -> moveTo(helper, ctx.player, IN_KEEP))
                .waitFor("the keep spawns upstairs", 40, () -> state(run) == ProximityMachine.State.ACTIVE)
                .check("its boss is tracked", () -> progress.boss() != null && keep.getBossMobs().equals(Set.of(progress.boss()))
                    && keep.getAliveMobs().size() == 2)
                .then(() -> {
                    List<UUID> adds = new ArrayList<>(keep.getAliveMobs());
                    adds.remove(progress.boss());
                    kill(helper, adds);
                })
                .idle(5)
                .check("the adds dying wins nothing", () -> run.outcome() == DungeonOutcome.IN_PROGRESS
                    && state(run) == ProximityMachine.State.ACTIVE)
                .then(() -> kill(helper, List.of(progress.boss())))
                .waitFor("the boss's death wins the run", 60, () -> run.outcome() == DungeonOutcome.WIN)
                .check("the death was recorded, nothing was paid", () -> progress.bossDied() && run.testNoPayout()
                    && ctx.controller.leaderboardEntryCount() == 0)
                .run();
        });
    }

    /**
     * A spectator or a downed party member in a trigger starts nothing (with a live player there as the control:
     * that one does warn). Downing makes the player a spectator too, so the test turns them back to survival: only
     * the downed mark keeps them out.
     */
    public static void eligibility(GameTestHelper helper) {
        setUp(helper, FILE, (ctx) -> {
            DungeonRun run = ctx.run;
            new Script(helper, ctx.cleanup)
                .then(() -> {
                    ctx.player.setGameMode(GameType.SPECTATOR);
                    moveTo(helper, ctx.player, IN_COURT);
                })
                .idle(20)
                .check("a spectator in the trigger starts nothing", () -> state(run) == ProximityMachine.State.DORMANT
                    && runMobs(helper).isEmpty() && ctx.player.blockPosition().equals(helper.absolutePos(IN_COURT)),
                    () -> state(run) + " at " + ctx.player.blockPosition())
                .then(() -> ctx.player.setGameMode(GameType.ADVENTURE))
                .waitFor("a live player there warns (the control)", 6, () -> state(run) == ProximityMachine.State.WARNING)
                .then(() -> {
                    DungeonRunLifecycle.handlePlayerDown(helper.getLevel(), ctx.controller, run, ctx.player);
                    ctx.player.setGameMode(GameType.SURVIVAL);
                })
                .check("the player is downed", () -> run.isDowned(ctx.player.getUUID()))
                .waitFor("downed, they no longer count: the warning is cancelled", 4,
                    () -> state(run) == ProximityMachine.State.DORMANT)
                .idle(25)
                .check("a downed player in the trigger starts nothing", () -> state(run) == ProximityMachine.State.DORMANT
                    && runMobs(helper).isEmpty() && run.isDowned(ctx.player.getUUID())
                    && ctx.dungeon.room("court").fileRoom().triggered(ctx.player.blockPosition().subtract(ctx.dungeon.anchor())),
                    () -> state(run) + " at " + ctx.player.blockPosition() + " downed " + run.isDowned(ctx.player.getUUID()))
                .run();
        });
    }

    /** The final boss gone without dying (discarded) is no win: the run ends lost. */
    public static void bossMissing(GameTestHelper helper) {
        String onlyKeep = FILE.replace("\"encounters\": [\"court\", \"hall\", \"keep\"]", "\"encounters\": [\"keep\"]");
        setUp(helper, onlyKeep, (ctx) -> {
            DungeonRun run = ctx.run;
            ProximityRun progress = run.proximity();
            new Script(helper, ctx.cleanup)
                .then(() -> moveTo(helper, ctx.player, IN_KEEP))
                .waitFor("the keep spawns", 40, () -> state(run) == ProximityMachine.State.ACTIVE && progress.boss() != null)
                .then(() -> {
                    Entity boss = helper.getLevel().getEntity(progress.boss());
                    if (boss != null) {
                        boss.discard();
                    }
                })
                .waitFor("the run ends", 60, () -> run.outcome() != DungeonOutcome.IN_PROGRESS)
                .check("lost, not won", () -> run.outcome() == DungeonOutcome.LOSS_FORCED && !progress.bossDied(),
                    () -> "outcome " + run.outcome() + " bossDied " + progress.bossDied())
                .run();
        });
    }

    /**
     * Blocked spots: with every spot of the court blocked nothing spawns and the encounter waits; with one own spot
     * and one alternative free, the pack spawns there, once.
     */
    public static void blockedSpots(GameTestHelper helper) {
        BlockPos[] spots = {new BlockPos(5, 1, 1), new BlockPos(6, 1, 1), new BlockPos(5, 1, 2), new BlockPos(6, 1, 2)};
        for (BlockPos spot : spots) {
            helper.setBlock(spot, Blocks.STONE);
        }
        setUp(helper, FILE, (ctx) -> {
            DungeonRun run = ctx.run;
            FileRoom court = ctx.dungeon.room("court");
            new Script(helper, ctx.cleanup)
                .then(() -> moveTo(helper, ctx.player, IN_COURT))
                .waitFor("every spot blocked: the court waits", 40, () -> state(run) == ProximityMachine.State.BLOCKED)
                .check("nothing spawned", () -> runMobs(helper).isEmpty() && !court.isActivated()
                    && run.proximity().machine().blockedCount() == 1)
                .then(() -> {
                    helper.setBlock(spots[0], Blocks.AIR);
                    helper.setBlock(spots[2], Blocks.AIR);
                })
                .waitFor("the retry spawns the pack", 80, () -> state(run) == ProximityMachine.State.ACTIVE)
                .check("one on its own spot, one on an alternative", () -> runMobs(helper).size() == 2
                    && positions(helper, court.getAliveMobs()).equals(Set.of(spots[0], spots[2])),
                    () -> "pack at " + positions(helper, court.getAliveMobs()))
                .idle(30)
                .check("spawned once", () -> runMobs(helper).size() == 2 && court.getAliveMobs().size() == 2)
                .run();
        });
    }

    // ── fixture ──────────────────────────────────────────────────────────────

    /** What a test gets once its run started. */
    private record Context(DungeonRun run, FileDungeon dungeon, DungeonControllerBlockEntity controller,
                           ServerPlayer player, Runnable cleanup) {
    }

    /** Builds the dungeon, loads {@code json} as its file, starts a run with one player, then runs {@code test}. */
    private static void setUp(GameTestHelper helper, String json, Consumer<Context> test) {
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
                if (x >= 5 && z >= 4) {
                    helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE); // the keep's deck
                }
            }
        }
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(CONTROLLER, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            DungeonControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation fileId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_proximity_" + suffix);
            DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> with = new HashMap<>(DungeonFiles.all());
            with.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test", file, null));
            DungeonFiles.setForTest(with);
            dbs.setDungeonFileId(fileId);
            dbs.setEntrancePosition(helper.absolutePos(ENTRANCE), level.dimension());
            FileDungeon dungeon = dbs.fileDungeon();
            helper.assertTrue(dungeon != null && dungeon.file().isProximity(), "the proximity file is placed");
            helper.assertTrue(ActivityRegistry.changeId(controller, "arenas_ld:gt_proximity_run_" + suffix) == null, "test id");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(ENTRANCE.offset(1, 0, 0)));
            Runnable cleanup = () -> {
                DungeonRunLifecycle.exitEarly(level.getServer(), player);
                level.getServer().getPlayerList().remove(player);
                // Only this test's file goes: the batch's other tests run their own files at the same time.
                Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> now = new HashMap<>(DungeonFiles.all());
                now.remove(fileId);
                DungeonFiles.setForTest(now);
                for (LivingEntity mob : runMobs(helper)) {
                    mob.discard();
                }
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
            if (run == null || run.proximity() == null) {
                cleanup.run();
                helper.fail("the proximity run starts: " + run);
                return;
            }
            // The run's arrival teleport puts the party at the entrance a few ticks after the start: wait for it, or
            // it would undo the test's first move.
            BlockPos entrance = helper.absolutePos(ENTRANCE);
            new Script(helper, cleanup)
                .waitFor("the party arrives at the entrance", 60, () -> player.blockPosition().equals(entrance))
                .idle(5)
                .then(() -> test.accept(new Context(run, dungeon, controller, player, cleanup)))
                .handOff();
        });
    }

    private static ProximityMachine.State state(DungeonRun run) {
        return run.proximity().machine().state();
    }

    private static void moveTo(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
        BlockPos at = helper.absolutePos(relative);
        player.teleportTo(helper.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
    }

    /** The live run mobs in the test space. */
    private static List<LivingEntity> runMobs(GameTestHelper helper) {
        return helper.getLevel().getEntitiesOfClass(LivingEntity.class, helper.getBounds(),
            mob -> mob.isAlive() && mob.getTags().contains(EntityEquipmentHelper.RUN_MOB_TAG));
    }

    /** Where these mobs stand, relative to the test (not {@code helper.relativePos}: 1.21.1's turns it 180°). */
    private static Set<BlockPos> positions(GameTestHelper helper, java.util.Collection<UUID> mobs) {
        Set<BlockPos> out = new HashSet<>();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        for (UUID uuid : mobs) {
            Entity entity = helper.getLevel().getEntity(uuid);
            if (entity != null) {
                out.add(entity.blockPosition().subtract(origin));
            }
        }
        return out;
    }

    private static void kill(GameTestHelper helper, java.util.Collection<UUID> mobs) {
        for (UUID uuid : List.copyOf(mobs)) {
            Entity entity = helper.getLevel().getEntity(uuid);
            if (entity != null) {
                entity.kill();
            }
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
        player.setGameMode(GameType.SURVIVAL);
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
            net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE, 20 * 600, 4, false, false));
        return player;
    }

    /**
     * A test as a list of steps, one polled per tick: wait for a condition (failing after a number of ticks), check
     * one now, idle, or act. The cleanup runs before any failure and after the last step, then the test succeeds.
     */
    private static final class Script {
        private record Step(String what, int ticks, BooleanSupplier ready, Supplier<String> detail, Runnable then,
                            boolean mustHoldNow) {
        }

        private final GameTestHelper helper;
        private final Runnable cleanup;
        private final List<Step> steps = new ArrayList<>();
        private boolean handOff;

        Script(GameTestHelper helper, Runnable cleanup) {
            this.helper = helper;
            this.cleanup = cleanup;
        }

        Script waitFor(String what, int ticks, BooleanSupplier ready) {
            steps.add(new Step(what, ticks, ready, () -> "", () -> { }, false));
            return this;
        }

        Script check(String what, BooleanSupplier ok) {
            return check(what, ok, () -> "");
        }

        Script check(String what, BooleanSupplier ok, Supplier<String> detail) {
            steps.add(new Step(what, 0, ok, detail, () -> { }, true));
            return this;
        }

        Script then(Runnable action) {
            steps.add(new Step("", 0, () -> true, () -> "", action, false));
            return this;
        }

        Script idle(int ticks) {
            int[] left = {ticks};
            steps.add(new Step("idle", ticks + 1, () -> left[0]-- <= 0, () -> "", () -> { }, false));
            return this;
        }

        void run() {
            step(0, steps.isEmpty() ? 0 : steps.getFirst().ticks());
        }

        /** Runs the steps, the last of which starts the next script: no cleanup or success at the end. */
        void handOff() {
            handOff = true;
            run();
        }

        private void step(int index, int ticksLeft) {
            while (index < steps.size()) {
                Step step = steps.get(index);
                boolean ready;
                try {
                    ready = step.ready().getAsBoolean();
                } catch (RuntimeException e) {
                    cleanup.run();
                    throw e;
                }
                if (!ready) {
                    if (step.mustHoldNow() || ticksLeft <= 0) {
                        String detail = step.detail().get();
                        cleanup.run();
                        helper.fail((step.mustHoldNow() ? "failed: " : "timed out waiting: ") + step.what()
                            + (detail.isEmpty() ? "" : " (" + detail + ")"));
                        return;
                    }
                    int next = index;
                    int budget = ticksLeft - 1;
                    helper.runAfterDelay(1, () -> step(next, budget));
                    return;
                }
                try {
                    step.then().run();
                } catch (RuntimeException e) {
                    cleanup.run();
                    throw e;
                }
                index++;
                if (index < steps.size()) {
                    Step following = steps.get(index);
                    ticksLeft = following.ticks();
                    if (!following.mustHoldNow() && !following.what().isEmpty() && following.ticks() > 0) {
                        // A wait starts on the next tick: what the last action did needs a tick to show.
                        int next = index;
                        int budget = ticksLeft;
                        helper.runAfterDelay(1, () -> step(next, budget));
                        return;
                    }
                }
            }
            if (!handOff) {
                cleanup.run();
                helper.succeed();
            }
        }
    }
}
