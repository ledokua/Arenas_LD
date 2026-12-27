package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.SettingsCommands;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.RunMobSpawning;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.MobArenaMobData;
import net.ledok.arenas_ld.util.PendingRestoreStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Health multipliers without a max-health row (4.62.5): the mob's own max health is multiplied, as a row's value is, in
 * dungeons, raids and arenas, and its minions get the same scaling.
 */
public final class HealthScalingGameTests {
    private static final String HEALTH = "minecraft:generic.max_health";
    private static final String ARMOR = "minecraft:generic.armor";

    private HealthScalingGameTests() {
    }

    /** Dungeon mobs and a dungeon boss, with and without a row, and a minion. */
    public static void dungeonMobs(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // A husk has 20 max health of its own.
        expect(helper, spawn(helper, List.of(), 2.5, true), 50, "no rows");
        expect(helper, spawn(helper, List.of(new AttributeData(ARMOR, 4.0)), 2.5, true), 50, "only another row");
        expect(helper, spawn(helper, List.of(new AttributeData(HEALTH, 40.0)), 2.5, true), 100, "with a row, as before");
        expect(helper, spawn(helper, List.of(new AttributeData("generic.max_health", 40.0)), 2.5, true), 100,
            "a row without the namespace");
        expect(helper, spawn(helper, List.of(), 1.0, true), 20, "multiplier 1");
        expect(helper, spawn(helper, List.of(), 0.75, true), 15, "an easier tier");

        // Summon data sets the size, and with it the health: size 4 = 16. Without it a cube is size 1 with 20.
        expect(helper, spawn(helper, new EntityDefinition("minecraft:magma_cube", List.of(), new EquipmentData()), 2.5, true),
            50, "a magma cube without summon data");
        expect(helper, spawn(helper, new EntityDefinition("minecraft:magma_cube", List.of(), new EquipmentData(), 1, List.of(),
            1, "{Size:3}", 100), 2.5, true), 40, "a size-4 magma cube");

        // Minions: a vex has 14 of its own.
        expect(helper, minionOf(helper, spawn(helper, List.of(), 2.5, true)), 35, "its minion");
        expect(helper, minionOf(helper, spawn(helper, List.of(), 2.5, false)), 14, "its minion, Scale minions off");

        // A PROTECT target is spawned with 1.0 everywhere: its own health.
        LivingEntity villager = EntityType.VILLAGER.create(level);
        EntityEquipmentHelper.applyScaledAttributes(villager, List.of(), level.registryAccess(), 1.0, 1.0, 1.0);
        helper.assertTrue(villager.getMaxHealth() == 20.0f, "a protect target is not scaled");

        BlockPos bossRel = new BlockPos(5, 1, 5);
        helper.setBlock(bossRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        DungeonBossSpawnerBlockEntity spawner = helper.getBlockEntity(bossRel);
        spawner.setEntityDefinition(new EntityDefinition("minecraft:husk", List.of(), new EquipmentData()));
        expect(helper, spawner.spawnSingleScaled(level, 3.0), 60, "a dungeon boss without rows");
        helper.succeed();
    }

    /** A raid boss without rows takes the tier's multiplier. */
    public static void raidBoss(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            RaidBossSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            String id = MediumAuditGameTests.testId("gt_hp_raid_");
            helper.assertTrue(ActivityRegistry.changeId(controller, id) == null, "test id set");
            helper.assertTrue(SettingsCommands.setTier(server, ResourceLocation.parse(id), "normal", "health_multiplier",
                "2.5", "gt").refusal() == null, "Normal ×2.5");
            spawner.setMobId("minecraft:iron_golem");
            spawner.setAttributes(List.of());
            spawner.setEntrancePosition(helper.absolutePos(new BlockPos(5, 1, 2)), level.dimension());
            helper.assertTrue(controller.addInstance(helper.absolutePos(spawnerRel), level.dimension()), "instance linked");
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            LivingEntity boss = null;
            try {
                helper.assertTrue(controller.createLobby(player) && controller.toggleReady(player)
                    && controller.startRaid(player), "the raid starts");
                RaidRun run = controller.getActiveRuns().values().iterator().next();
                helper.assertTrue(run.bossUuid() != null && level.getEntity(run.bossUuid()) instanceof LivingEntity,
                    "the boss is there");
                boss = (LivingEntity) level.getEntity(run.bossUuid());
                helper.assertTrue(boss.getMaxHealth() == 250.0f && boss.getHealth() == 250.0f,
                    "an iron golem's own 100 × 2.5: " + boss.getHealth() + "/" + boss.getMaxHealth());
            } finally {
                net.ledok.arenas_ld.raid.run.RaidRunLifecycle.exitEarly(server, player);
                server.getPlayerList().remove(player);
                PendingRestoreStore.get(server).take(player.getUUID());
                if (boss != null) {
                    boss.discard();
                }
            }
            helper.succeed();
        });
    }

    /** Arena wave mobs without rows take the party multiplier (here two players, +100% each). */
    public static void arenaMobs(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ArenaSpawnerBlockEntity spawner = helper.getBlockEntity(spawnerRel);
            spawner.setBattleRadius(4);
            spawner.setMobs(List.of(new MobArenaMobData("minecraft:husk", List.of(), new EquipmentData(), 10, 1, 100, false)));
            helper.assertTrue(controller.setHpScalePerPlayer(1.0), "+100% per extra player");
            ServerPlayer owner = helper.makeMockServerPlayerInLevel();
            ServerPlayer member = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(owner);
            moddedClient.accept(member);
            Runnable cleanup = () -> {
                for (ServerPlayer player : List.of(member, owner)) {
                    ArenaRunLifecycle.exitEarly(server, player);
                    server.getPlayerList().remove(player);
                    PendingRestoreStore.get(server).take(player.getUUID());
                }
            };
            ArenaRun run;
            try {
                run = MediumAuditGameTests.startArena(helper, controller, spawnerRel, owner, member, "gt_hp_arena_");
            } catch (RuntimeException e) {
                cleanup.run();
                throw e;
            }
            float[] health = new float[1];
            MediumAuditGameTests.whenTrue(helper, 1_000, () -> {
                for (UUID uuid : run.aliveMobs()) {
                    if (level.getEntity(uuid) instanceof LivingEntity mob) {
                        health[0] = mob.getMaxHealth();
                        return true;
                    }
                }
                return false;
            }, () -> "a wave mob (phase " + run.phase() + ", wave " + run.currentWave() + ")", cleanup, () -> {
                cleanup.run();
                helper.assertTrue(health[0] == 40.0f, "a husk's own 20 × 2 players: " + health[0]);
                helper.succeed();
            });
        });
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static LivingEntity spawn(GameTestHelper helper, List<AttributeData> rows, double multiplier,
                                      boolean scaleMinions) {
        return spawn(helper, new EntityDefinition("minecraft:husk", rows, new EquipmentData()), multiplier, scaleMinions);
    }

    private static LivingEntity spawn(GameTestHelper helper, EntityDefinition definition, double multiplier,
                                      boolean scaleMinions) {
        List<LivingEntity> mobs = RunMobSpawning.spawn(helper.getLevel(), definition,
            helper.absolutePos(new BlockPos(3, 1, 3)), multiplier, 1, scaleMinions, false, "game test");
        helper.assertTrue(mobs.size() == 1, "one mob");
        ((Mob) mobs.getFirst()).setNoAi(true);
        return mobs.getFirst();
    }

    private static LivingEntity minionOf(GameTestHelper helper, LivingEntity summoner) {
        var vex = EntityType.VEX.create(helper.getLevel());
        vex.moveTo(summoner.getX(), summoner.getY() + 1, summoner.getZ());
        vex.setOwner((Mob) summoner);
        vex.setNoAi(true);
        helper.getLevel().addFreshEntity(vex);
        return vex;
    }

    /** The mob is at full health with this max health; it is removed. */
    private static void expect(GameTestHelper helper, LivingEntity mob, double max, String what) {
        helper.assertTrue(mob != null && Math.abs(mob.getMaxHealth() - max) < 0.01 && mob.getHealth() == mob.getMaxHealth(),
            what + ": " + (mob == null ? "no mob" : mob.getHealth() + "/" + mob.getMaxHealth()) + ", expected " + max);
        mob.discard();
    }
}
