package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.CooldownClock;
import net.ledok.arenas_ld.util.RunChunkTickets;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 4.47.0 performance batch: the per-tick trims must not change what players and staff see. */
public final class PerformanceGameTests {
    private PerformanceGameTests() {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** Runs {@code then} on the first tick {@code ready} holds, failing after {@code ticks} ticks. */
    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, String what, Runnable then) {
        if (ready.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            helper.fail("timed out waiting: " + what);
        } else {
            helper.runAfterDelay(1, () -> whenTrue(helper, ticks - 1, ready, what, then));
        }
    }

    /** A survival test player (the mock player counts as creative). */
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

    /**
     * Once-a-second cooldowns never end early: for every phase of the second, a start before or
     * after the controller counted its cooldowns that tick, and a range of lengths, the instance
     * frees no sooner than the old per-tick countdown did and at most a second later.
     */
    public static void cooldownClock(GameTestHelper helper) {
        int[] lengths = {1, 2, 19, 20, 21, 37, 60, 100, 6000};
        for (int length : lengths) {
            for (int phase = 0; phase < CooldownClock.STEP_TICKS; phase++) {
                for (boolean startBeforeCount : new boolean[]{true, false}) {
                    long start = 1000L + phase;
                    int remaining;
                    long t = start;
                    if (startBeforeCount) {
                        // e.g. a boss dying in the entity tick, before block entities tick
                        remaining = CooldownClock.aligned(length, t, false);
                        remaining = CooldownClock.advance(remaining, CooldownClock.isStep(t));
                    } else {
                        // the run ended in the controller's own tick, after it counted cooldowns
                        remaining = CooldownClock.aligned(length, t, true);
                    }
                    while (remaining > 0 && t < start + length + 100) {
                        t++;
                        remaining = CooldownClock.advance(remaining, CooldownClock.isStep(t));
                    }
                    // The old countdown took one off per controller tick, the start tick included
                    // when the cooldown began before the controller ticked.
                    long oldFree = start + length - (startBeforeCount ? 1 : 0);
                    String what = "length " + length + ", phase " + phase + (startBeforeCount ? ", before" : ", after")
                        + ": freed at +" + (t - start) + ", per-tick at +" + (oldFree - start);
                    helper.assertTrue(remaining <= 0, "never freed: " + what);
                    helper.assertTrue(t >= oldFree, "ended early: " + what);
                    helper.assertTrue(t <= oldFree + CooldownClock.STEP_TICKS, "more than a second late: " + what);
                }
            }
        }
        helper.assertTrue(CooldownClock.advance(1, false) == 0, "a staff reset (one tick left) ends between steps");
        helper.assertTrue(CooldownClock.advance(25, false) == 25, "between steps nothing else counts down");
        helper.succeed();
    }

    /**
     * A real dungeon controller: a 100-tick cooldown started between steps is still on at +99 and
     * free within a second after +100.
     */
    public static void dungeonCooldownTiming(GameTestHelper helper) {
        BlockPos rel = new BlockPos(1, 1, 1);
        helper.setBlock(rel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        ServerLevel level = helper.getLevel();
        helper.runAfterDelay(3, () -> whenTrue(helper, 40, () -> level.getGameTime() % CooldownClock.STEP_TICKS == 7,
            "a game tick between steps", () -> {
                DungeonControllerBlockEntity dungeon = helper.getBlockEntity(rel);
                BlockPos instancePos = helper.absolutePos(new BlockPos(1, 1, 5));
                helper.assertTrue(dungeon.addInstance(instancePos, level.dimension()), "instance linked");
                helper.assertTrue(dungeon.setCooldownTicks(100), "cooldown set");
                long start = level.getGameTime();
                dungeon.startInstanceCooldown(instancePos);
                pollCooldown(helper, dungeon, instancePos, start);
            }));
    }

    private static void pollCooldown(GameTestHelper helper, DungeonControllerBlockEntity dungeon, BlockPos instancePos, long start) {
        long elapsed = helper.getLevel().getGameTime() - start;
        boolean cooling = dungeon.getInstanceCooldownTimers().getOrDefault(instancePos, 0) > 0;
        if (elapsed <= 99) {
            helper.assertTrue(cooling, "still on cooldown at +" + elapsed);
        } else if (!cooling) {
            helper.assertTrue(dungeon.liveStatus().instances().get(0).state() == ArenasApi.InstanceState.FREE,
                "the API lists it free at +" + elapsed);
            helper.succeed();
            return;
        }
        if (elapsed > 100 + CooldownClock.STEP_TICKS) {
            helper.fail("still on cooldown at +" + elapsed);
            return;
        }
        helper.runAfterDelay(1, () -> pollCooldown(helper, dungeon, instancePos, start));
    }

    /**
     * {@link RunChunkTickets#entitiesLoaded} remembers its answer within a tick, but taking or giving
     * back tickets drops it: the next ask in the same tick checks the new chunks afresh.
     */
    public static void chunkTicketsSettled(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos near = helper.absolutePos(new BlockPos(1, 1, 1));
        BlockPos owned = helper.absolutePos(new BlockPos(2, 1, 2));
        var owner = RunChunkTickets.owner(level.dimension(), owned);
        var nearChunk = new RunChunkTickets.HeldChunk(level.dimension(), new ChunkPos(near));
        // Far from every other test, and never generated: its entities can't be loaded this tick.
        var farChunk = new RunChunkTickets.HeldChunk(level.dimension(),
            new ChunkPos((near.getX() + 30000) >> 4, (near.getZ() - 30000) >> 4));
        // 4.61.0 (audit M5): the answer also waits for the ring the tickets load around a held chunk; the test area is
        // force-loaded, so its ring loads too: start once it has.
        ChunkPos center = nearChunk.chunk();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (!level.areEntitiesLoaded(ChunkPos.asLong(center.x + dx, center.z + dz))) {
                    helper.runAfterDelay(1, () -> chunkTicketsSettled(helper));
                    return;
                }
            }
        }
        try {
            helper.assertTrue(level.areEntitiesLoaded(nearChunk.chunk().toLong()), "the test area's entities are loaded");
            helper.assertTrue(RunChunkTickets.entitiesLoaded(level, owner), "no tickets: settled");

            RunChunkTickets.hold(server, owner, Set.of(nearChunk, farChunk));
            helper.assertTrue(!RunChunkTickets.entitiesLoaded(level, owner), "a chunk still on disk: not settled");
            helper.assertTrue(!RunChunkTickets.entitiesLoaded(level, owner), "asked again this tick: the same answer");

            RunChunkTickets.hold(server, owner, Set.of(nearChunk));
            helper.assertTrue(RunChunkTickets.entitiesLoaded(level, owner),
                "new tickets in the same tick are checked afresh, not answered from the last \"not yet\"");

            RunChunkTickets.hold(server, owner, Set.of(nearChunk, farChunk));
            helper.assertTrue(!RunChunkTickets.entitiesLoaded(level, owner),
                "and the other way round: a remembered \"yes\" is dropped too");

            RunChunkTickets.release(server, owner);
            helper.assertTrue(!RunChunkTickets.isHeld(owner) && RunChunkTickets.entitiesLoaded(level, owner),
                "released: settled again");
        } finally {
            RunChunkTickets.release(server, owner);
        }
        helper.succeed();
    }

    /**
     * The raid run lookup's owner cache: a running raid is found (twice, the second time from the
     * cache), its HUD line for the run details screen is built on send ticks, an ended raid is no
     * longer found, a new raid on the same spawner from another controller is found through the
     * stale entry, and a broken controller makes the lookup answer null without errors.
     */
    public static void raidLookupAndHud(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos firstRel = new BlockPos(1, 1, 1);
        BlockPos secondRel = new BlockPos(1, 1, 9);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(firstRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(secondRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity first = helper.getBlockEntity(firstRel);
            RaidControllerBlockEntity second = helper.getBlockEntity(secondRel);
            net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            ResourceLocation firstId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_perf_raid_" + suffix());
            ResourceLocation secondId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_perf_raid_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(first, firstId.toString()) == null, "first id set");
            helper.assertTrue(ActivityRegistry.changeId(second, secondId.toString()) == null, "second id set");
            BlockPos spawnerPos = helper.absolutePos(spawnerRel);
            spawner.setMobId("minecraft:iron_golem");
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 2)), level.dimension());
            helper.assertTrue(first.addInstance(spawnerPos, level.dimension()), "first controller linked");
            helper.assertTrue(second.addInstance(spawnerPos, level.dimension()), "second controller linked");
            InstanceKey key = new InstanceKey(level.dimension(), spawnerPos);
            ArenasApi.InstanceRef instance = new ArenasApi.InstanceRef(level.dimension(), spawnerPos);
            helper.assertTrue(RaidRunLifecycle.findRun(server, key) == null, "no raid yet");

            ServerPlayer player = survivalPlayer(helper, helper.absolutePos(new BlockPos(3, 1, 6)));
            moddedClient.accept(player);
            RaidRun run;
            try {
                helper.assertTrue(first.createLobby(player) && first.toggleReady(player) && first.startRaid(player),
                    "the first raid starts");
                run = first.getActiveRuns().get(key);
                helper.assertTrue(run != null, "the first controller has the run");
                helper.assertTrue(RaidRunLifecycle.findRun(server, key) == run, "the lookup finds it");
                helper.assertTrue(RaidRunLifecycle.findRun(server, key) == run, "and again (cached owner)");
                helper.assertTrue(RaidRunLifecycle.findOwningController(level, spawnerPos) == first,
                    "the owner is the first controller");
                var boss = run.bossUuid() == null ? null : level.getEntity(run.bossUuid());
                if (boss instanceof net.minecraft.world.entity.Mob mob) {
                    mob.setNoAi(true);
                }
            } catch (RuntimeException e) {
                server.getPlayerList().remove(player);
                throw e;
            }
            whenTrue(helper, 2 * CooldownClock.STEP_TICKS + 2, () -> run.runStatsOrNull() != null
                    && run.runStatsOrNull().lastHud != null, "the raid's HUD line for run details", () -> {
                try {
                    var hud = run.runStatsOrNull().lastHud;
                    helper.assertTrue(hud.bossHpPercent() > 0 && hud.bossHpPercent() <= 100,
                        "the HUD line carries the boss HP: " + hud.bossHpPercent());

                    helper.assertTrue(ArenasApi.forceEnd(server, firstId, instance) == null, "staff end the first raid");
                    ArenasApi.forceEnd(server, firstId, null); // a closing raid is closed at once
                    helper.assertTrue(first.getActiveRuns().isEmpty(), "the first raid is gone");
                    // No lookup in between on purpose: the cache still names the first controller.
                    helper.assertTrue(second.createLobby(player) && second.toggleReady(player) && second.startRaid(player),
                        "a raid on the same spawner starts from the second controller");
                    RaidRun again = second.getActiveRuns().get(key);
                    helper.assertTrue(again != null, "the second controller has the new run");
                    helper.assertTrue(RaidRunLifecycle.findRun(server, key) == again,
                        "the stale cached owner falls back to the walk and finds the new run");
                    helper.assertTrue(RaidRunLifecycle.findOwningController(level, spawnerPos) == second,
                        "the owner is now the second controller");

                    helper.setBlock(secondRel, Blocks.AIR); // broken mid-run
                    helper.assertTrue(RaidRunLifecycle.findRun(server, key) == null,
                        "with the controller broken the lookup answers null");
                    helper.assertTrue(RaidRunLifecycle.findRun(server, key) == null, "and keeps answering null");
                } finally {
                    server.getPlayerList().remove(player);
                }
                helper.succeed();
            });
        });
    }
}
