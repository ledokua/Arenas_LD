package net.ledok.arenas_ld.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFiles;
import net.ledok.arenas_ld.dungeon.run.DungeonOutcome;
import net.ledok.arenas_ld.dungeon.run.DungeonPhase;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.stats.RunStats;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Low audit fixes for dungeons: L1 (the stray sweep of an earlier run's mobs), L4 (the START button after a run ends
 * or a player leaves), L5 (a door glow left over a reconnect) and L7 (no downs on the exit timer).
 */
public final class LowAuditDungeonGameTests {
    private static final BlockPos ANCHOR = new BlockPos(1, 1, 1);
    private static final BlockPos CONTROLLER = new BlockPos(8, 1, 8);
    private static final BlockPos ENTRANCE_DOOR = ANCHOR.offset(2, 0, 0);
    private static final BlockPos MIDDLE_DOOR = ANCHOR.offset(2, 0, 4);
    private static final BlockPos HOME = new BlockPos(6, 1, 3);

    /** Two rooms, hall → throne, behind the START button (the same file the START button run test uses). */
    private static final String FILE = """
        {
          "startButton": true, "startRoom": "hall", "finalRoom": "throne",
          "rooms": {
            "hall": { "name": "Hall", "doors": [[2, 0, 0], [2, 0, 4]], "respawns": [[1, 0, 2]],
                      "spawns": [{ "at": [0, -1, 4], "mobId": "minecraft:zombie" }] },
            "throne": { "doors": [[2, 0, 4]], "respawns": [[4, 0, 4]],
                        "objective": { "type": "kill_boss", "autoStart": true },
                        "spawns": [{ "at": [5, -1, 6], "mobId": "minecraft:zombie", "boss": true }] }
          }
        }
        """;

    private LowAuditDungeonGameTests() {
    }

    // ── L1: the stray sweep ─────────────────────────────────────────────────

    /**
     * Only a mob an earlier run on this instance left goes: this run's own, another instance's and an untagged run
     * mob stay.
     */
    public static void strayMobSweep(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos dbsPos = helper.absolutePos(ANCHOR);
        long startTick = 1000L;
        String instance = RunStats.MOB_TAG_PREFIX + RunStats.instanceKeyPrefix(level.dimension(), dbsPos);
        Pig earlier = pig(helper, new BlockPos(2, 1, 2), instance + "999");
        Pig own = pig(helper, new BlockPos(3, 1, 2), instance + startTick);
        Pig otherInstance = pig(helper, new BlockPos(4, 1, 2), RunStats.MOB_TAG_PREFIX
            + RunStats.instanceKeyPrefix(level.dimension(), dbsPos.offset(0, 0, 1)) + "999");
        Pig untagged = pig(helper, new BlockPos(5, 1, 2), null);
        Set<ChunkPos> chunks = new HashSet<>();
        for (Pig pig : List.of(earlier, own, otherInstance, untagged)) {
            chunks.add(pig.chunkPosition());
        }
        try {
            int swept = DungeonRunLifecycle.sweepStrayMobs(level, level.dimension(), dbsPos, startTick, chunks);
            helper.assertTrue(swept == 1 && earlier.isRemoved(), "the earlier run's mob goes: " + swept);
            helper.assertTrue(own.isAlive(), "this run's own mob stays");
            helper.assertTrue(otherInstance.isAlive(), "another instance's mob stays");
            helper.assertTrue(untagged.isAlive(), "a run mob without a run key stays");
        } finally {
            for (Pig pig : List.of(earlier, own, otherInstance, untagged)) {
                pig.discard();
            }
        }
        helper.succeed();
    }

    private static Pig pig(GameTestHelper helper, BlockPos rel, @org.jetbrains.annotations.Nullable String runKey) {
        Pig pig = helper.spawn(EntityType.PIG, rel);
        pig.setPersistenceRequired();
        pig.setNoAi(true);
        pig.addTag(EntityEquipmentHelper.RUN_MOB_TAG);
        if (runKey != null) {
            pig.addTag(runKey);
        }
        return pig;
    }

    // ── L4, L5, L7: a START run that is left, then ended while it waits ─────

    /**
     * A START-button run with two players: a stale door glow goes on reconnect (another glow stays); the member who
     * leaves loses the button; staff ending the run takes it from the owner, a press on the exit timer starts nothing,
     * and a lethal hit then downs nobody.
     */
    public static void startButtonAfterEnd(GameTestHelper helper) {
        helper.setBlock(ANCHOR, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(CONTROLLER, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(ENTRANCE_DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(MIDDLE_DOOR, BlockRegistry.PHASE_BLOCK);
        helper.setBlock(ANCHOR.offset(0, -1, 4), net.minecraft.world.level.block.Blocks.STONE);
        helper.setBlock(ANCHOR.offset(5, -1, 6), net.minecraft.world.level.block.Blocks.STONE);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonBossSpawnerBlockEntity dbs = helper.getBlockEntity(ANCHOR);
            DungeonControllerBlockEntity controller = helper.getBlockEntity(CONTROLLER);
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            ResourceLocation fileId = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_low_start_" + suffix);
            DungeonFile file = DungeonFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(FILE)).getOrThrow();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> before = DungeonFiles.all();
            Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> with = new HashMap<>(before);
            with.put(fileId, new ActivityFiles.Entry<>(fileId, ActivityFiles.Source.CONFIG, "test", file, null));
            DungeonFiles.setForTest(with);
            dbs.setDungeonFileId(fileId);
            dbs.setEntrancePosition(helper.absolutePos(HOME), level.dimension());

            Map<UUID, List<ArenasApi.Prompt>> shown = new ConcurrentHashMap<>();
            Map<UUID, List<ResourceLocation>> hidden = new ConcurrentHashMap<>();
            var oldProvider = ArenasApi.promptProvider();
            ArenasApi.setPromptProvider(new ArenasApi.PromptProvider() {
                public boolean isSupported(ServerPlayer p) { return true; }
                public boolean show(ServerPlayer p, ArenasApi.Prompt prompt) {
                    shown.computeIfAbsent(p.getUUID(), k -> new CopyOnWriteArrayList<>()).add(prompt);
                    return true;
                }
                public void hide(ServerPlayer p, ResourceLocation id) {
                    hidden.computeIfAbsent(p.getUUID(), k -> new CopyOnWriteArrayList<>()).add(id);
                }
            });
            helper.assertTrue(ActivityRegistry.changeId(controller, "arenas_ld:gt_low_start_" + suffix) == null, "test id");
            controller.addInstance(dbs.getBlockPos(), level.dimension());
            ServerPlayer owner = survivalPlayer(helper, helper.absolutePos(HOME.offset(0, 0, 1)));
            ServerPlayer member = survivalPlayer(helper, helper.absolutePos(HOME.offset(1, 0, 1)));
            Runnable cleanup = () -> {
                ArenasApi.setPromptProvider(oldProvider);
                DungeonRunLifecycle.exitEarly(server, member);
                DungeonRunLifecycle.exitEarly(server, owner);
                server.getPlayerList().remove(member);
                server.getPlayerList().remove(owner);
                DungeonFiles.setForTest(before);
            };
            try {
                UUID lobbyId = controller.createLobby(owner).orElseThrow();
                helper.assertTrue(controller.invitePlayer(owner, member.getUUID())
                    && controller.acceptInvite(member, lobbyId), "the member joins");
                controller.toggleReady(owner);
                controller.toggleReady(member);
                net.ledok.arenas_ld.networking.SpawnerPacketHandlers.performStartRun(owner, controller);
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            DungeonRun run = controller.getActiveRuns().get(dbs.getBlockPos());
            check(helper, cleanup, run != null && run.startButton() == DungeonRun.START_WAITING
                && run.participants().size() == 2, "the two-player run waits for START");
            // 4.62.1, for Eden's ally frames: both members of the run, one shared list.
            Map<UUID, List<ArenasApi.RunAlly>> allies = ArenasApi.runAllies(server);
            List<ArenasApi.RunAlly> both = allies.get(owner.getUUID());
            check(helper, cleanup, both != null && both == allies.get(member.getUUID()) && both.size() == 2
                && both.stream().allMatch(ally -> ally.state() == ArenasApi.AllyState.ALIVE && ally.secondsLeft() == -1),
                "runAllies has both members alive: " + both);
            whenTrue(helper, cleanup, 40, () -> shown.containsKey(owner.getUUID()) && shown.containsKey(member.getUUID()),
                () -> "both see the START prompt: " + shown.keySet(), () -> {
                ResourceLocation id = shown.get(owner.getUUID()).getFirst().id();

                // L5: a door glow (infinite, hidden) left from before a disconnect goes on reconnect; a glow from
                // elsewhere (visible, timed) stays.
                owner.addEffect(new MobEffectInstance(MobEffects.GLOWING, MobEffectInstance.INFINITE_DURATION, 0, false, false));
                DungeonRunLifecycle.handlePlayerDisconnect(server, owner);
                DungeonRunLifecycle.handlePlayerReconnect(server, owner);
                check(helper, cleanup, !owner.hasEffect(MobEffects.GLOWING), "the stale door glow is gone");
                owner.addEffect(new MobEffectInstance(MobEffects.GLOWING, 200, 0, false, true));
                DungeonRunLifecycle.handlePlayerDisconnect(server, owner);
                DungeonRunLifecycle.handlePlayerReconnect(server, owner);
                check(helper, cleanup, owner.hasEffect(MobEffects.GLOWING), "another glow stays");
                owner.removeEffect(MobEffects.GLOWING);

                // L4: the member who leaves loses the button; the run goes on, still waiting.
                check(helper, cleanup, DungeonRunLifecycle.exitEarly(server, member), "the member leaves");
                Map<UUID, List<ArenasApi.RunAlly>> left = ArenasApi.runAllies(server);
                check(helper, cleanup, !left.containsKey(member.getUUID()) && left.get(owner.getUUID()).stream()
                    .anyMatch(ally -> ally.player().equals(member.getUUID()) && ally.state() == ArenasApi.AllyState.OUT),
                    "runAllies: the member is out and has no run: " + left.get(owner.getUUID()));
                check(helper, cleanup, hidden.getOrDefault(member.getUUID(), List.of()).contains(id),
                    "the member's START prompt is hidden: " + hidden);
                check(helper, cleanup, run.phase() == DungeonPhase.RUNNING && run.startButton() == DungeonRun.START_WAITING,
                    "the run still waits: " + run.phase());

                // L4: staff ends the run while it waits: the owner's button goes, and a press starts nothing.
                check(helper, cleanup, DungeonRunLifecycle.forceEnd(server, controller, run)
                    && run.phase() == DungeonPhase.CLOSING && run.outcome() == DungeonOutcome.ENDED_BY_STAFF,
                    "staff ends the run: " + run.phase() + " " + run.outcome());
                check(helper, cleanup, hidden.getOrDefault(owner.getUUID(), List.of()).contains(id),
                    "the owner's START prompt is hidden: " + hidden);
                check(helper, cleanup, !DungeonRunLifecycle.pressStart(owner)
                    && run.startButton() == DungeonRun.START_WAITING && run.currentRoomPos() == null,
                    "a press on the exit timer starts nothing: " + run.startButton() + " " + run.currentRoomPos());

                // L7: a lethal hit on the exit timer downs nobody.
                owner.setHealth(1.0F);
                DungeonRunLifecycle.handlePlayerDown(level, controller, run, owner);
                check(helper, cleanup, !run.isDowned(owner.getUUID())
                    && owner.gameMode.getGameModeForPlayer() != GameType.SPECTATOR
                    && owner.getHealth() == owner.getMaxHealth(), "not downed after the run ended: downed "
                    + run.isDowned(owner.getUUID()) + ", mode " + owner.gameMode.getGameModeForPlayer()
                    + ", health " + owner.getHealth());
                cleanup.run();
                helper.succeed();
            });
        });
    }

    // ── helpers ─────────────────────────────────────────────────────────────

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

    /** A survival test player with a real (embedded) connection (the mock player counts as creative). */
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
        player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 20 * 600, 4, false, false));
        return player;
    }
}
