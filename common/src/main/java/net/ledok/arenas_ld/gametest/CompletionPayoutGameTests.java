package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.rewards.TierRewards;
import net.ledok.arenas_ld.util.PlayerStatsStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The completion payout of a won dungeon and raid ({@code handleWin} through
 * {@link net.ledok.arenas_ld.rewards.CompletionPayout}), the first test that wins a run end to end: the
 * eligible winner gets the tier's loot and a counted win, a player who left gets nothing, the tier's
 * reward command runs once, the run result is reported once, and a second win on the same run pays and
 * reports nothing. A practice dungeon run pays and reports nothing. The tier codecs keep their reward
 * keys, so live controllers load the same rewards after the TierRewards view was added.
 */
public final class CompletionPayoutGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);
    private static final BlockPos RAID = new BlockPos(3, 1, 1);
    /** A vanilla table whose pools always roll at least one item. */
    private static final String LOOT = "minecraft:chests/simple_dungeon";
    private static final String SCORE_HOLDER = "#arenas_gt_payout";
    private static final List<ArenasApi.RunResult> RUN_RESULTS = new CopyOnWriteArrayList<>();
    private static boolean listenerAdded;

    private CompletionPayoutGameTests() {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static ServerPlayer player(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, List<ServerPlayer> made) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        made.add(player);
        moddedClient.accept(player);
        player.getInventory().clearContent();
        return player;
    }

    private static int itemCount(ServerPlayer player) {
        Inventory inventory = player.getInventory();
        int count = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            count += inventory.getItem(i).getCount();
        }
        return count;
    }

    private static int wins(MinecraftServer server, UUID uuid, PlayerStatsStore.Mode mode) {
        return PlayerStatsStore.get(server).stats(uuid).wins(mode);
    }

    private static long results(ResourceLocation id) {
        return RUN_RESULTS.stream().filter(r -> id.equals(r.activity())).count();
    }

    private static void listen() {
        if (!listenerAdded) {
            listenerAdded = true;
            ArenasApi.addRunListener(RUN_RESULTS::add);
        }
    }

    private static RunParticipant participant(ServerPlayer player, RunParticipant.ParticipantStatus status) {
        return new RunParticipant(player.getUUID(), player.getScoreboardName(), status, 0L, 0);
    }

    private static void invoke(Class<?> owner, String name, Class<?>[] types, Object... args) {
        try {
            var method = owner.getDeclaredMethod(name, types);
            method.setAccessible(true); // package-private: the run lifecycle calls these itself
            method.invoke(null, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }

    private static void call(Object target, String name, Class<?> type, Object arg) {
        try {
            var method = target.getClass().getDeclaredMethod(name, type);
            method.setAccessible(true);
            method.invoke(target, arg);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }

    /** A scoreboard objective the tier's reward command adds 1 to, so the test can count the command's runs. */
    private static Objective objective(ServerLevel level, String name) {
        Scoreboard board = level.getServer().getScoreboard();
        return board.addObjective(name, ObjectiveCriteria.DUMMY, net.minecraft.network.chat.Component.literal(name),
            ObjectiveCriteria.RenderType.INTEGER, false, null);
    }

    private static int score(ServerLevel level, Objective objective) {
        var info = level.getServer().getScoreboard().getPlayerScoreInfo(ScoreHolder.forNameOnly(SCORE_HOLDER), objective);
        return info == null ? 0 : info.value();
    }

    /** A dungeon win: loot, win count and command once for the winner, nothing for a leaver, nothing twice. */
    public static void dungeonWinPays(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        listen();
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_payout_d_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            helper.assertTrue(level.getServer().reloadableRegistries().getLootTable(
                    net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE,
                        ResourceLocation.parse(LOOT))) != LootTable.EMPTY, "the vanilla test table exists");
            String objectiveName = "gtpd" + suffix();
            Objective objective = objective(level, objectiveName);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer winner = player(helper, moddedClient, made);
                ServerPlayer leaver = player(helper, moddedClient, made);
                TierConfig tier = TierConfig.NORMAL_DEFAULT.withRewardCommands(List.of(
                    "scoreboard players add " + SCORE_HOLDER + " " + objectiveName + " 1"));
                tier = new TierConfig(tier.healthMultiplier(), tier.damageMultiplier(), LOOT, tier.dungeonTimeSeconds(),
                    true, 0L, 0, tier.rewardCommands(), false, -1);
                DungeonRun run = new DungeonRun(DifficultyTier.NORMAL, tier, false, helper.absolutePos(DUNGEON),
                    level.dimension(), level.getGameTime(), winner.getScoreboardName());
                call(run, "addParticipant", RunParticipant.class, participant(winner, RunParticipant.ParticipantStatus.ACTIVE));
                call(run, "addParticipant", RunParticipant.class, participant(leaver, RunParticipant.ParticipantStatus.REMOVED));
                int winsBefore = wins(server, winner.getUUID(), PlayerStatsStore.Mode.DUNGEON);
                int leaverWinsBefore = wins(server, leaver.getUUID(), PlayerStatsStore.Mode.DUNGEON);

                Class<?>[] types = {ServerLevel.class, DungeonControllerBlockEntity.class, DungeonRun.class};
                invoke(DungeonRunLifecycle.class, "handleWin", types, level, controller, run);
                int items = itemCount(winner);
                helper.assertTrue(items > 0, "the winner got the tier's loot");
                helper.assertTrue(itemCount(leaver) == 0, "a player who left gets no loot");
                helper.assertTrue(wins(server, winner.getUUID(), PlayerStatsStore.Mode.DUNGEON) == winsBefore + 1,
                    "the winner's win is counted");
                helper.assertTrue(wins(server, leaver.getUUID(), PlayerStatsStore.Mode.DUNGEON) == leaverWinsBefore,
                    "the leaver's win is not");
                helper.assertTrue(score(level, objective) == 1, "the reward command ran once: " + score(level, objective));
                helper.assertTrue(results(id) == 1, "the win was reported once");
                helper.assertTrue(run.outcome() == net.ledok.arenas_ld.dungeon.run.DungeonOutcome.WIN
                    && run.phase() == net.ledok.arenas_ld.dungeon.run.DungeonPhase.CLOSING, "the run is won and closing");

                invoke(DungeonRunLifecycle.class, "handleWin", types, level, controller, run);
                helper.assertTrue(itemCount(winner) == items, "a second win pays no loot");
                helper.assertTrue(wins(server, winner.getUUID(), PlayerStatsStore.Mode.DUNGEON) == winsBefore + 1,
                    "a second win counts nothing");
                helper.assertTrue(score(level, objective) == 1, "a second win runs no command");
                helper.assertTrue(results(id) == 1, "a second win reports nothing");
            } finally {
                server.getScoreboard().removeObjective(objective);
                for (ServerPlayer player : made) {
                    server.getPlayerList().remove(player);
                }
            }
            helper.succeed();
        });
    }

    /** A raid win pays through the same path: loot, win count and command once, nothing for a leaver or twice. */
    public static void raidWinPays(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        listen();
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(RAID);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_payout_r_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            String objectiveName = "gtpr" + suffix();
            Objective objective = objective(level, objectiveName);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer winner = player(helper, moddedClient, made);
                ServerPlayer leaver = player(helper, moddedClient, made);
                RaidTierConfig base = RaidTierConfig.NORMAL_DEFAULT;
                RaidTierConfig tier = new RaidTierConfig(base.healthMultiplier(), base.damageMultiplier(), LOOT,
                    base.raidTimeSeconds(), true, 0L, 0, base.regenerationPerPlayer(), base.hpScalePerPlayer(),
                    List.of("scoreboard players add " + SCORE_HOLDER + " " + objectiveName + " 1"), false, -1);
                RaidRun run = new RaidRun(UUID.randomUUID(), winner.getScoreboardName(), DifficultyTier.NORMAL, tier,
                    false, helper.absolutePos(RAID), level.dimension(), level.getGameTime());
                call(run, "addParticipant", RunParticipant.class, participant(winner, RunParticipant.ParticipantStatus.ACTIVE));
                call(run, "addParticipant", RunParticipant.class, participant(leaver, RunParticipant.ParticipantStatus.REMOVED));
                int winsBefore = wins(server, winner.getUUID(), PlayerStatsStore.Mode.RAID);

                Class<?>[] types = {ServerLevel.class, RaidControllerBlockEntity.class, RaidRun.class};
                invoke(RaidRunLifecycle.class, "handleWin", types, level, controller, run);
                int items = itemCount(winner);
                helper.assertTrue(items > 0, "the winner got the tier's loot");
                helper.assertTrue(itemCount(leaver) == 0, "a player who left gets no loot");
                helper.assertTrue(wins(server, winner.getUUID(), PlayerStatsStore.Mode.RAID) == winsBefore + 1,
                    "the winner's raid win is counted");
                helper.assertTrue(score(level, objective) == 1, "the reward command ran once: " + score(level, objective));
                helper.assertTrue(results(id) == 1, "the win was reported once");
                helper.assertTrue(run.outcome() == net.ledok.arenas_ld.raid.run.RaidOutcome.WIN, "the raid is won");

                invoke(RaidRunLifecycle.class, "handleWin", types, level, controller, run);
                helper.assertTrue(itemCount(winner) == items, "a second win pays no loot");
                helper.assertTrue(wins(server, winner.getUUID(), PlayerStatsStore.Mode.RAID) == winsBefore + 1,
                    "a second win counts nothing");
                helper.assertTrue(score(level, objective) == 1, "a second win runs no command");
                helper.assertTrue(results(id) == 1, "a second win reports nothing");
            } finally {
                server.getScoreboard().removeObjective(objective);
                for (ServerPlayer player : made) {
                    server.getPlayerList().remove(player);
                }
            }
            helper.succeed();
        });
    }

    /**
     * A practice (test room) dungeon run that reaches the win pays, counts and reports nothing, and the tier
     * codecs still write the reward keys live controllers were saved with.
     */
    public static void practiceAndKeys(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        listen();
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_payout_p_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer tester = player(helper, moddedClient, made);
                TierConfig base = TierConfig.NORMAL_DEFAULT;
                TierConfig tier = new TierConfig(base.healthMultiplier(), base.damageMultiplier(), LOOT,
                    base.dungeonTimeSeconds(), true, 0L, 0, List.of(), false, -1);
                DungeonRun run = new DungeonRun(DifficultyTier.NORMAL, tier, false, helper.absolutePos(DUNGEON),
                    level.dimension(), level.getGameTime(), tester.getScoreboardName());
                call(run, "addParticipant", RunParticipant.class, participant(tester, RunParticipant.ParticipantStatus.ACTIVE));
                call(run, "setPractice", boolean.class, true);
                int winsBefore = wins(server, tester.getUUID(), PlayerStatsStore.Mode.DUNGEON);
                invoke(DungeonRunLifecycle.class, "handleWin",
                    new Class<?>[]{ServerLevel.class, DungeonControllerBlockEntity.class, DungeonRun.class},
                    level, controller, run);
                helper.assertTrue(itemCount(tester) == 0, "a practice run pays no loot");
                helper.assertTrue(wins(server, tester.getUUID(), PlayerStatsStore.Mode.DUNGEON) == winsBefore,
                    "a practice run counts no win");
                helper.assertTrue(results(id) == 0, "a practice run is not reported");
            } finally {
                for (ServerPlayer player : made) {
                    server.getPlayerList().remove(player);
                }
            }

            // The TierRewards view reads the same four fields, and the saved keys are the old ones.
            TierConfig dungeonTier = new TierConfig(1, 1, "a:b", 60, true, 7L, 9, List.of("say hi"), false, -1);
            RaidTierConfig raidTier = new RaidTierConfig(1, 1, "a:b", 60, true, 7L, 9, 0, 0.1, List.of("say hi"), false, -1);
            TierRewards expected = new TierRewards("a:b", 7L, 9, List.of("say hi"));
            helper.assertTrue(dungeonTier.rewards().equals(expected) && raidTier.rewards().equals(expected),
                "dungeon and raid tiers with the same numbers pay the same");
            CompoundTag dungeonTag = (CompoundTag) TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, dungeonTier).getOrThrow();
            CompoundTag raidTag = raidTier.toNbt();
            for (String key : Set.of("perPlayerLootTable", "rewardCurrency", "skillExperiencePerWin", "rewardCommands")) {
                helper.assertTrue(dungeonTag.contains(key) && raidTag.contains(key), "the saved reward key " + key + " stays");
            }
            helper.assertTrue(TierConfig.CODEC.parse(NbtOps.INSTANCE, dungeonTag).getOrThrow().rewards().equals(expected)
                    && RaidTierConfig.fromNbt(raidTag).rewards().equals(expected), "the rewards load back unchanged");
            helper.succeed();
        });
    }

    private static net.ledok.arenas_ld.rewards.RewardTable table(GameTestHelper helper, String json) {
        var result = net.ledok.arenas_ld.rewards.RewardTables.parse(helper.getLevel().registryAccess(),
            com.google.gson.JsonParser.parseString(json));
        helper.assertTrue(result.error().isEmpty(), "the test table parses: " + result.error().map(e -> e.message()).orElse(""));
        return result.result().orElseThrow();
    }

    private static int count(ServerPlayer player, net.minecraft.world.item.Item item) {
        return player.getInventory().countItem(item);
    }

    /**
     * A dungeon win with a data-driven reward table (4.47.0): its unscaled pool pays exactly its stack even on a
     * hardcore run (×2 loot), a pool of another tier pays nothing, replace_tier_loot skips the tier's own table, the
     * run pays the table it snapshotted at start, "possible drops" lists the table, broken files fail to parse, and a
     * scaled pool takes the loot multiplier.
     */
    public static void rewardTablePays(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        listen();
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_payout_t_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            var paid = table(helper, """
                {"replace_tier_loot": true, "pools": [
                  {"id": "chase", "tiers": ["normal"], "items": [{"id": "minecraft:diamond", "count": 3}]},
                  {"id": "hard_only", "tiers": ["hard"], "items": [{"id": "minecraft:emerald", "count": 5}]},
                  {"id": "extra", "tiers": ["normal"], "loot_table": "minecraft:chests/igloo_chest", "rolls": 0}
                ]}""");
            var later = table(helper, """
                {"pools": [{"items": [{"id": "minecraft:emerald", "count": 7}]}]}""");
            List<ServerPlayer> made = new ArrayList<>();
            try {
                net.ledok.arenas_ld.rewards.RewardTables.putTest(id, paid);
                ServerPlayer winner = player(helper, moddedClient, made);
                TierConfig base = TierConfig.NORMAL_DEFAULT;
                TierConfig tier = new TierConfig(base.healthMultiplier(), base.damageMultiplier(), LOOT,
                    base.dungeonTimeSeconds(), true, 0L, 0, List.of(), false, -1);
                controller.setTierConfig(DifficultyTier.NORMAL, tier);
                controller.setTierConfig(DifficultyTier.HARD, tier);
                controller.setTierConfig(DifficultyTier.EASY, tier);
                // Hardcore doubles loot rolls; the unscaled chase pool must stay at 3.
                DungeonRun run = new DungeonRun(DifficultyTier.NORMAL, tier, true, helper.absolutePos(DUNGEON),
                    level.dimension(), level.getGameTime(), winner.getScoreboardName());
                call(run, "addParticipant", RunParticipant.class, participant(winner, RunParticipant.ParticipantStatus.ACTIVE));
                run.rewardTable().take(id);
                // A reload mid-run: the run keeps paying the table it started with.
                net.ledok.arenas_ld.rewards.RewardTables.putTest(id, later);

                invoke(DungeonRunLifecycle.class, "handleWin",
                    new Class<?>[]{ServerLevel.class, DungeonControllerBlockEntity.class, DungeonRun.class},
                    level, controller, run);
                helper.assertTrue(count(winner, net.minecraft.world.item.Items.DIAMOND) == 3,
                    "the unscaled pool paid exactly its 3 diamonds: " + count(winner, net.minecraft.world.item.Items.DIAMOND));
                helper.assertTrue(count(winner, net.minecraft.world.item.Items.EMERALD) == 0,
                    "neither the hard-only pool nor the reloaded table paid");
                helper.assertTrue(itemCount(winner) == 3, "replace_tier_loot skipped the tier's own table: " + itemCount(winner));

                // "Possible drops": the pool table is listed, the replaced tier table is not, the chase item is shown.
                net.ledok.arenas_ld.rewards.RewardTables.putTest(id, paid);
                List<String> tables = controller.rewardLootTables(DifficultyTier.NORMAL);
                helper.assertTrue(tables.contains("minecraft:chests/igloo_chest") && !tables.contains(LOOT),
                    "the reward table's loot table replaces the tier's in possible drops: " + tables);
                helper.assertTrue(net.ledok.arenas_ld.activity.LobbyCreation.drops(server, id, "normal").stream()
                    .anyMatch(stack -> stack.is(net.minecraft.world.item.Items.DIAMOND)), "the chase item is a possible drop");
                // The table has a hard-only pool, so replace_tier_loot covers hard too; easy has no pool and keeps its table.
                helper.assertTrue(!controller.rewardLootTables(DifficultyTier.HARD).contains(LOOT),
                    "a tier with a pool loses its own table to replace_tier_loot");
                helper.assertTrue(controller.rewardLootTables(DifficultyTier.EASY).contains(LOOT),
                    "a tier the table has no pool for keeps its own table");
            } finally {
                net.ledok.arenas_ld.rewards.RewardTables.clearTest(id);
                for (ServerPlayer player : made) {
                    server.getPlayerList().remove(player);
                }
            }

            // Broken files fail loudly instead of paying something else.
            for (String broken : List.of("{\"pools\": [{\"id\": \"empty\"}]}",
                    "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"tiers\": [\"impossible\"]}]}",
                    "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"chance\": 2}]}",
                    "{\"activities\": []}")) {
                helper.assertTrue(net.ledok.arenas_ld.rewards.RewardTables.parse(level.registryAccess(),
                    com.google.gson.JsonParser.parseString(broken)).error().isPresent(), "a broken table fails: " + broken);
            }

            // A scaled pool takes the loot multiplier (×2 here), an unscaled one does not.
            var pools = table(helper, """
                {"pools": [{"id": "s", "scaled": true, "items": [{"id": "minecraft:stone"}]},
                           {"id": "u", "items": [{"id": "minecraft:dirt"}]}]}""");
            var doubled = List.of(net.ledok.arenas_ld.rewards.RewardModifier.more(
                net.ledok.arenas_ld.rewards.RewardModifier.Stat.LOOT, 2.0, "gt", "gt"));
            var payout = net.ledok.arenas_ld.rewards.CompletionPayout.payPools(level, pools, DifficultyTier.NORMAL, doubled,
                null, net.minecraft.world.phys.Vec3.atCenterOf(helper.absolutePos(DUNGEON)));
            long stone = payout.items().stream().filter(st -> st.is(net.minecraft.world.item.Items.STONE)).mapToInt(st -> st.getCount()).sum();
            long dirt = payout.items().stream().filter(st -> st.is(net.minecraft.world.item.Items.DIRT)).mapToInt(st -> st.getCount()).sum();
            helper.assertTrue(stone == 2 && dirt == 1, "scaled ×2, unscaled ×1: stone " + stone + ", dirt " + dirt);
            helper.assertTrue(payout.lines().size() == 2 && payout.draws() == 3, "one Rewards line per paying pool");
            helper.succeed();
        });
    }

    /**
     * The {@code arenas_ld:run} loot condition (4.47.0): parsed from JSON, true only for runs that satisfy every given
     * field, false outside a reward roll, and the thread-local run is restored after a nested roll.
     */
    public static void runLootCondition(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var ops = level.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
        var condition = net.ledok.arenas_ld.rewards.RunLootCondition.CODEC.codec().parse(ops, com.google.gson.JsonParser.parseString("""
            {"hardcore": true, "modes": ["dungeon"], "difficulties": ["hard"], "modifiers": ["frozen_ground"],
             "excluded_modifiers": ["items_to_xp"], "min_party": 2, "max_party": 4}""")).getOrThrow();
        var mode = net.ledok.arenas_ld.rewards.RewardModifiers.Mode.DUNGEON;
        java.util.function.Function<List<String>, net.ledok.arenas_ld.rewards.RunRewardContext> run = picked ->
            net.ledok.arenas_ld.rewards.RunRewardContext.of(null, "hard", mode, false, picked, 3);
        helper.assertTrue(condition.matches(run.apply(List.of("hardcore_run", "frozen_ground"))), "a matching run passes");
        helper.assertFalse(condition.matches(run.apply(List.of("frozen_ground"))), "not hardcore fails");
        helper.assertFalse(condition.matches(run.apply(List.of("hardcore_run", "frozen_ground", "items_to_xp"))),
            "an excluded modifier fails");
        helper.assertFalse(condition.matches(net.ledok.arenas_ld.rewards.RunRewardContext.of(null, "hard", mode, true,
            List.of("frozen_ground"), 0)), "an unknown party size fails a party bound");
        helper.assertFalse(condition.matches(net.ledok.arenas_ld.rewards.RunRewardContext.of(null, "hard",
            net.ledok.arenas_ld.rewards.RewardModifiers.Mode.RAID, true, List.of("frozen_ground"), 3)), "another mode fails");
        helper.assertFalse(condition.matches(null), "no run fails");

        // Rolled through a real table: the gated diamond drops only while a matching run is current.
        var gated = net.minecraft.world.level.storage.loot.LootTable.lootTable().withPool(
            net.minecraft.world.level.storage.loot.LootPool.lootPool().add(
                net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem(net.minecraft.world.item.Items.DIAMOND)
                    .when(() -> condition))).build();
        var params = new net.minecraft.world.level.storage.loot.LootParams.Builder(level)
            .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN,
                net.minecraft.world.phys.Vec3.atCenterOf(helper.absolutePos(DUNGEON)))
            .create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.CHEST);
        var matching = net.ledok.arenas_ld.rewards.RunRewardContext.of(null, "hard", mode, true, List.of("frozen_ground"), 2);
        helper.assertTrue(gated.getRandomItems(params).isEmpty(), "outside a run the entry is gated off");
        var rolled = net.ledok.arenas_ld.rewards.RunLootCondition.with(matching, () -> gated.getRandomItems(params));
        helper.assertTrue(rolled.size() == 1 && rolled.get(0).is(net.minecraft.world.item.Items.DIAMOND),
            "inside a matching run the entry drops");
        net.ledok.arenas_ld.rewards.RunLootCondition.with(matching, () -> {
            net.ledok.arenas_ld.rewards.RunLootCondition.with(run.apply(List.of()), () -> null);
            helper.assertTrue(net.ledok.arenas_ld.rewards.RunLootCondition.current() == matching,
                "a nested roll restores the outer run");
            return null;
        });
        helper.assertTrue(net.ledok.arenas_ld.rewards.RunLootCondition.current() == null, "nothing leaks after the roll");
        helper.succeed();
    }

    /**
     * Contribution floors and top-damage pools (4.47.0): the floor's measures are OR'ed, a measure without data is
     * ignored and no data at all passes; below the floor a pool pays below_factor of its draws (0: skipped with a
     * line); a top_damage pool pays only the top damage dealer; without contribution data both pay as before.
     */
    public static void contributionFloor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        double nan = Double.NaN;
        var gate = new net.ledok.arenas_ld.rewards.RewardTable.ContributionGate(0.25, 0.3, 0, 0, 0, 0.5);
        helper.assertTrue(gate.passes(new net.ledok.arenas_ld.rewards.Contribution.Shares(0.3, nan, nan, nan, nan)),
            "enough damage passes");
        helper.assertTrue(gate.passes(new net.ledok.arenas_ld.rewards.Contribution.Shares(0.05, 0.6, nan, nan, nan)),
            "a healer passes on healing alone (OR)");
        helper.assertFalse(gate.passes(new net.ledok.arenas_ld.rewards.Contribution.Shares(0.05, 0.1, 0.9, 1, 1)),
            "low damage and low healing fail (unset measures don't help)");
        helper.assertFalse(gate.passes(new net.ledok.arenas_ld.rewards.Contribution.Shares(0.05, nan, nan, nan, nan)),
            "no healing data is ignored, not a pass");
        helper.assertTrue(gate.passes(new net.ledok.arenas_ld.rewards.Contribution.Shares(nan, nan, nan, nan, nan)),
            "no data at all passes");

        for (String broken : List.of(
                "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"requires_contribution\": {}}]}",
                "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"requires_contribution\": {\"damage_share\": 2}}]}",
                "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"requires_contribution\": {\"damage_share\": 0.2, \"below_factor\": -1}}]}",
                "{\"pools\": [{\"items\": [{\"id\": \"minecraft:stone\"}], \"distribution\": \"most\"}]}")) {
            helper.assertTrue(net.ledok.arenas_ld.rewards.RewardTables.parse(level.registryAccess(),
                com.google.gson.JsonParser.parseString(broken)).error().isPresent(), "a broken table fails: " + broken);
        }

        var table = table(helper, """
            {"pools": [{"id": "soft", "rolls": 2, "items": [{"id": "minecraft:stone"}],
                        "requires_contribution": {"damage_share": 0.25}},
                       {"id": "hard", "items": [{"id": "minecraft:dirt"}],
                        "requires_contribution": {"damage_share": 0.25, "below_factor": 0}},
                       {"id": "showcase", "items": [{"id": "minecraft:diamond"}], "distribution": "top_damage"}]}""");
        UUID carry = UUID.randomUUID();
        UUID leech = UUID.randomUUID();
        var contribution = net.ledok.arenas_ld.rewards.Contribution.ofShares(java.util.Map.of(
            carry, new net.ledok.arenas_ld.rewards.Contribution.Shares(0.95, nan, nan, 1, 1),
            leech, new net.ledok.arenas_ld.rewards.Contribution.Shares(0.05, nan, nan, 1, 0)), carry, "Carry");
        var origin = net.minecraft.world.phys.Vec3.atCenterOf(helper.absolutePos(DUNGEON));

        var top = net.ledok.arenas_ld.rewards.CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(),
            null, origin, null, null, new net.ledok.arenas_ld.rewards.Contribution.View(contribution, carry));
        helper.assertTrue(itemCount(top, net.minecraft.world.item.Items.STONE) == 2
                && itemCount(top, net.minecraft.world.item.Items.DIRT) == 1
                && itemCount(top, net.minecraft.world.item.Items.DIAMOND) == 1,
            "the top contributor gets every pool in full");

        var low = net.ledok.arenas_ld.rewards.CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(),
            null, origin, null, null, new net.ledok.arenas_ld.rewards.Contribution.View(contribution, leech));
        helper.assertTrue(itemCount(low, net.minecraft.world.item.Items.STONE) == 1,
            "below the floor the soft pool pays half its draws");
        helper.assertTrue(itemCount(low, net.minecraft.world.item.Items.DIRT) == 0,
            "below the floor a below_factor 0 pool pays nothing");
        helper.assertTrue(itemCount(low, net.minecraft.world.item.Items.DIAMOND) == 0,
            "a top_damage pool skips everyone else");
        // soft: draws + below line; hard: skip line; showcase: skip line.
        helper.assertTrue(low.lines().size() == 4, "every cut or skip says why: " + low.lines().size());

        var unknown = net.ledok.arenas_ld.rewards.CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(),
            null, origin, null, null, null);
        helper.assertTrue(itemCount(unknown, net.minecraft.world.item.Items.STONE) == 2
                && itemCount(unknown, net.minecraft.world.item.Items.DIRT) == 1
                && itemCount(unknown, net.minecraft.world.item.Items.DIAMOND) == 1,
            "without contribution data every pool pays in full");
        helper.succeed();
    }

    private static int itemCount(net.ledok.arenas_ld.rewards.CompletionPayout.TablePayout payout,
                                 net.minecraft.world.item.Item item) {
        return payout.items().stream().filter(st -> st.is(item)).mapToInt(st -> st.getCount()).sum();
    }
}
