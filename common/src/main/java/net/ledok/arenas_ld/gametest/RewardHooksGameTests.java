package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.SettingsCommands;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.config.ArenasLdConfig;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.rewards.CompletionPayout;
import net.ledok.arenas_ld.rewards.RewardClaims;
import net.ledok.arenas_ld.rewards.RewardModifier;
import net.ledok.arenas_ld.rewards.RewardModifiers;
import net.ledok.arenas_ld.rewards.RewardTable;
import net.ledok.arenas_ld.rewards.RewardTables;
import net.ledok.arenas_ld.rewards.RunRewardContext;
import net.ledok.arenas_ld.rewards.TierRewards;
import net.ledok.arenas_ld.stats.RunDetailsSource;
import net.ledok.arenas_ld.stats.RunStats;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The 4.47.0 reward hooks the payout tests in {@link CompletionPayoutGameTests} don't reach: other mods' completion
 * reward sources, the party-size factor and run-aware modifier sources, the reward claims store (first clear, weekly
 * limit, pity) with its admin commands, and the explicit run level per tier.
 *
 * <p>The API has no way to unregister a source, so the sources these tests add are registered once and only answer
 * while their test has set its activity id (cleared in {@code finally}); every other payout on the shared test
 * server sees them return nothing.
 */
public final class RewardHooksGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);

    /** The activity the completion sources answer for, or null (they give nothing). */
    private static volatile ResourceLocation sourceActivity;
    /** The activity the context modifier source answers for, or null. */
    private static volatile ResourceLocation contextActivity;
    private static final AtomicInteger SOURCE_CALLS = new AtomicInteger();
    /** Whether each winner the paying source saw was online (the Context's {@code online}). */
    private static final Map<UUID, Boolean> SOURCE_SAW_ONLINE = new ConcurrentHashMap<>();
    /** One shared stack handed to every winner: the payout must copy it. */
    private static final ItemStack TEMPLATE = new ItemStack(Items.DIAMOND);
    private static boolean sourcesRegistered;

    private RewardHooksGameTests() {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static synchronized void registerSources() {
        if (sourcesRegistered) {
            return;
        }
        sourcesRegistered = true;
        // Registered first: a source that throws must not stop the ones after it.
        ArenasApi.registerCompletionRewardSource("gt broken", context -> {
            if (context.run().activity() != null && context.run().activity().equals(sourceActivity)) {
                throw new IllegalStateException("gametest: a broken completion source");
            }
            return List.of();
        });
        ArenasApi.registerCompletionRewardSource("gt tokens", context -> {
            if (context.run().activity() == null || !context.run().activity().equals(sourceActivity)) {
                return List.of();
            }
            SOURCE_CALLS.incrementAndGet();
            SOURCE_SAW_ONLINE.put(context.player(), context.online() != null);
            return List.of(TEMPLATE);
        });
        ArenasApi.registerRewardModifierContextSource(context ->
            context.activity() != null && context.activity().equals(contextActivity) && context.partySize() == 2
                ? List.of(RewardModifier.increased(RewardModifier.Stat.XP, 0.1, "gt_context", "gt"))
                : List.of());
    }

    private static boolean hasKey(List<Component> lines, String key) {
        for (Component line : lines) {
            if (line.getContents() instanceof TranslatableContents translatable && translatable.getKey().equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static int count(List<ItemStack> stacks, net.minecraft.world.item.Item item) {
        return stacks.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    private static ItemStack firstStack(ServerPlayer player, net.minecraft.world.item.Item item) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(item)) {
                return inventory.getItem(i);
            }
        }
        return ItemStack.EMPTY;
    }

    private static RunStats runStats(ServerLevel level, Map<UUID, RunParticipant> participants) {
        var view = new net.ledok.arenas_ld.util.DownedSpectators.RunView(new Object(), () -> participants, () -> false,
            uuid -> false, (time, uuid) -> -1L);
        RunStats stats = new RunStats(view, () -> new RunDetailsSource(null, Component.literal("GT sources"), "dungeon",
            DifficultyTier.NORMAL, new ArenasApi.InstanceRef(level.dimension(), BlockPos.ZERO), false, List.of(),
            level.getGameTime(), 100, 50, ""));
        // A real run has counters for everyone who fought; the loot list only records players it has counters for.
        for (RunParticipant participant : participants.values()) {
            stats.counters(participant.playerUuid(), participant.playerName());
        }
        return stats;
    }

    /**
     * Completion reward sources (ArenasApi.registerCompletionRewardSource): every winner gets their own copy of a
     * shared template stack in the inventory and the run's loot list, an offline winner is asked too (online null),
     * a source that throws is skipped while the next still pays, the Rewards tab gets the source's line and counts the
     * items as bonus items, and a practice win never asks the sources.
     */
    public static void completionSources(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        registerSources();
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_sources_" + suffix());
        List<ServerPlayer> made = new ArrayList<>();
        RunStats stats = null;
        try {
            ServerPlayer first = helper.makeMockServerPlayerInLevel();
            made.add(first);
            ServerPlayer second = helper.makeMockServerPlayerInLevel();
            made.add(second);
            for (ServerPlayer player : made) {
                moddedClient.accept(player);
                player.getInventory().clearContent();
            }
            UUID offline = UUID.randomUUID();
            Map<UUID, RunParticipant> participants = new LinkedHashMap<>();
            for (ServerPlayer player : made) {
                participants.put(player.getUUID(), new RunParticipant(player.getUUID(), player.getScoreboardName(),
                    RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
            }
            participants.put(offline, new RunParticipant(offline, "GtOffline", RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
            stats = runStats(level, participants);

            SOURCE_CALLS.set(0);
            SOURCE_SAW_ONLINE.clear();
            sourceActivity = id;
            Vec3 origin = Vec3.atCenterOf(helper.absolutePos(DUNGEON));
            // No tier loot: everything the winners get comes from the source.
            CompletionPayout.Win win = new CompletionPayout.Win(level, CompletionPayout.Mode.DUNGEON, id,
                DifficultyTier.NORMAL, false, List.of(), 0, TierRewards.NONE, null, stats, origin, false);
            CompletionPayout.payWinners(win, List.of(first.getUUID(), second.getUUID(), offline), null);

            helper.assertTrue(SOURCE_CALLS.get() == 3, "the source was asked once per winner: " + SOURCE_CALLS.get());
            helper.assertTrue(Boolean.TRUE.equals(SOURCE_SAW_ONLINE.get(first.getUUID()))
                && Boolean.FALSE.equals(SOURCE_SAW_ONLINE.get(offline)), "the offline winner is asked with online null");
            helper.assertTrue(first.getInventory().countItem(Items.DIAMOND) == 1
                    && second.getInventory().countItem(Items.DIAMOND) == 1,
                "each online winner got the source's diamond, the broken source was skipped");
            firstStack(first, Items.DIAMOND).setCount(5);
            helper.assertTrue(second.getInventory().countItem(Items.DIAMOND) == 1 && TEMPLATE.getCount() == 1,
                "each winner holds their own copy of the template stack");
            for (UUID uuid : List.of(first.getUUID(), offline)) {
                helper.assertTrue(stats.players().get(uuid).loot.contains("1x minecraft:diamond"),
                    "the run's loot list has the source's item: " + stats.players().get(uuid).loot);
            }
            if (RunStats.enabled()) {
                List<String> rewards = stats.players().get(first.getUUID()).toRecord(0, "").rewards;
                helper.assertTrue(!rewards.isEmpty() && rewards.get(0).contains("gui.arenas_ld.run_details.got.bonus"),
                    "the Rewards tab summary counts the items as bonus items: " + rewards);
                helper.assertTrue(rewards.stream().anyMatch(line -> line.contains("message.arenas_ld.reward.extra")
                    && line.contains("gt tokens")), "the Rewards tab names the source: " + rewards);
                helper.assertFalse(rewards.stream().anyMatch(line -> line.contains("gt broken")),
                    "the broken source gave no line");
            }

            CompletionPayout.Win practice = new CompletionPayout.Win(level, CompletionPayout.Mode.DUNGEON, id,
                DifficultyTier.NORMAL, false, List.of(), 0, TierRewards.NONE, null, null, origin, true);
            CompletionPayout.payWinners(practice, List.of(first.getUUID()), null);
            helper.assertTrue(SOURCE_CALLS.get() == 3, "a practice win never asks the sources");
        } finally {
            sourceActivity = null;
            if (stats != null) {
                stats.discard(server);
            }
            for (ServerPlayer player : made) {
                server.getPlayerList().remove(player);
            }
        }
        helper.succeed();
    }

    private static ArenasLdConfig.PartySizeReward reward(double loot, double xp) {
        ArenasLdConfig.PartySizeReward reward = new ArenasLdConfig.PartySizeReward();
        reward.loot = loot;
        reward.xp = xp;
        return reward;
    }

    private static double more(List<RewardModifier> modifiers, RewardModifier.Stat stat) {
        return modifiers.stream().filter(m -> m.stat() == stat && m.kind() == RewardModifier.Kind.MORE
            && RewardModifiers.PARTY_SIZE_SOURCE.equals(m.source())).mapToDouble(RewardModifier::value).findFirst().orElse(1);
    }

    /**
     * The party-size factor ({@code party_size_rewards}): an exact key wins over an "N+" key, the largest "N+" not
     * above the size is used, a bad key never matches and an unknown size (0) adds nothing; the context-aware
     * {@code forRun} includes it while the old overloads don't. A context source sees the party size, and is not
     * asked when the activity is unknown.
     *
     * <p>The sizes used (7 and up) are larger than any party another test starts, so the temporary config can't
     * change their payouts while they run on the same server.
     */
    public static void partySizeAndContextSources(GameTestHelper helper) {
        registerSources();
        ArenasLdConfig config = ArenasLdConfig.getInstance();
        Map<String, ArenasLdConfig.PartySizeReward> saved = config.party_size_rewards;
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_party_" + suffix());
        try {
            Map<String, ArenasLdConfig.PartySizeReward> table = new LinkedHashMap<>();
            table.put("7", reward(2, 1));
            table.put("9+", reward(3, 1.5));
            table.put("10", reward(5, 1));
            table.put("seven", reward(9, 9));
            config.party_size_rewards = table;

            helper.assertTrue(more(RewardModifiers.partySize(7), RewardModifier.Stat.LOOT) == 2
                && RewardModifiers.partySize(7).size() == 1, "an exact key matches, ×1 stats are left out");
            helper.assertTrue(RewardModifiers.partySize(8).isEmpty(), "no key covers 8 (a bad key never matches)");
            helper.assertTrue(more(RewardModifiers.partySize(9), RewardModifier.Stat.LOOT) == 3
                && more(RewardModifiers.partySize(15), RewardModifier.Stat.XP) == 1.5, "9+ covers 9 and 15");
            helper.assertTrue(more(RewardModifiers.partySize(10), RewardModifier.Stat.LOOT) == 5,
                "an exact key overrides the N+ key");
            helper.assertTrue(RewardModifiers.partySize(0).isEmpty(), "an unknown party size adds nothing");

            RewardModifiers.Mode mode = RewardModifiers.Mode.DUNGEON;
            helper.assertTrue(more(RewardModifiers.forRun(RunRewardContext.of(null, "normal", mode, false, List.of(), 7)),
                RewardModifier.Stat.LOOT) == 2, "the context forRun adds the party factor");
            helper.assertTrue(RewardModifiers.forRun(null, "normal", false, mode, List.of()).stream()
                .noneMatch(m -> RewardModifiers.PARTY_SIZE_SOURCE.equals(m.source())), "the old forRun has no party factor");
            config.party_size_rewards = saved;

            contextActivity = id;
            java.util.function.Predicate<List<RewardModifier>> fromContext = list ->
                list.stream().anyMatch(m -> "gt_context".equals(m.source()));
            helper.assertTrue(fromContext.test(RewardModifiers.forRun(RunRewardContext.of(id, "normal", mode, false, List.of(), 2))),
                "a context source sees the party size");
            helper.assertFalse(fromContext.test(RewardModifiers.forRun(RunRewardContext.of(id, "normal", mode, false, List.of(), 3))),
                "and answers only for its own condition");
            helper.assertFalse(fromContext.test(RewardModifiers.forRun(RunRewardContext.of(null, "normal", mode, false, List.of(), 2))),
                "no source is asked without an activity");
        } finally {
            config.party_size_rewards = saved;
            contextActivity = null;
        }
        helper.succeed();
    }

    /**
     * Leavers gain nothing from the party size: each stat takes the lower factor of the starting and finishing sizes
     * (four start and three leave: no solo bonus; alts that leave: no big-party bonus), {@code min_party} reads the
     * players still in and {@code max_party} the players who started. Two gated pools can't share an id (they would
     * share one claim); ungated pools may.
     */
    public static void partySizeLeaversAndPoolIds(GameTestHelper helper) {
        ArenasLdConfig config = ArenasLdConfig.getInstance();
        Map<String, ArenasLdConfig.PartySizeReward> saved = config.party_size_rewards;
        RewardModifiers.Mode mode = RewardModifiers.Mode.DUNGEON;
        try {
            Map<String, ArenasLdConfig.PartySizeReward> table = new LinkedHashMap<>();
            table.put("1", reward(1.5, 1));
            table.put("4+", reward(1, 2));
            config.party_size_rewards = table;

            List<RewardModifier> shrunk = RewardModifiers.forRun(RunRewardContext.of(null, "normal", mode, false, List.of(), 4, 1));
            helper.assertTrue(more(shrunk, RewardModifier.Stat.LOOT) == 1, "four start, three leave: no solo loot bonus");
            helper.assertTrue(more(shrunk, RewardModifier.Stat.XP) == 1, "and no 4+ XP bonus for the one who stayed");
            helper.assertTrue(more(RewardModifiers.forRun(RunRewardContext.of(null, "normal", mode, false, List.of(), 1, 1)),
                RewardModifier.Stat.LOOT) == 1.5, "a real solo run keeps its bonus");
            helper.assertTrue(more(RewardModifiers.forRun(RunRewardContext.of(null, "normal", mode, false, List.of(), 5, 4)),
                RewardModifier.Stat.XP) == 2, "a party still 4+ at payout keeps the 4+ bonus");
            helper.assertTrue(RunRewardContext.of(null, "normal", mode, false, List.of(), 2, 9).finishPartySize() == 2,
                "the finishing size never exceeds the starting size");
        } finally {
            config.party_size_rewards = saved;
        }

        var ops = helper.getLevel().registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
        var condition = net.ledok.arenas_ld.rewards.RunLootCondition.CODEC.codec().parse(ops,
            com.google.gson.JsonParser.parseString("{\"min_party\": 3}")).getOrThrow();
        helper.assertFalse(condition.matches(RunRewardContext.of(null, "hard", mode, false, List.of(), 4, 1)),
            "alts that left don't fill min_party");
        helper.assertTrue(condition.matches(RunRewardContext.of(null, "hard", mode, false, List.of(), 4, 3)),
            "players still in fill min_party");
        var solo = net.ledok.arenas_ld.rewards.RunLootCondition.CODEC.codec().parse(ops,
            com.google.gson.JsonParser.parseString("{\"max_party\": 1}")).getOrThrow();
        helper.assertFalse(solo.matches(RunRewardContext.of(null, "hard", mode, false, List.of(), 4, 1)),
            "a group whose others left is no solo run");

        var dupe = RewardTables.parse(helper.getLevel().registryAccess(), com.google.gson.JsonParser.parseString("""
            {"pools": [{"id": "chase", "weekly_limit": 1, "tiers": ["hard"], "items": [{"id": "minecraft:stone"}]},
                       {"id": "chase", "weekly_limit": 1, "tiers": ["nightmare"], "items": [{"id": "minecraft:dirt"}]}]}"""));
        helper.assertTrue(dupe.error().isPresent() && dupe.error().get().message().contains("chase"),
            "two gated pools with one id fail to load, naming the id");
        table(helper, """
            {"pools": [{"id": "plain", "items": [{"id": "minecraft:stone"}]},
                       {"id": "plain", "items": [{"id": "minecraft:dirt"}]}]}""");
        helper.succeed();
    }

    private static RewardTable table(GameTestHelper helper, String json) {
        var result = RewardTables.parse(helper.getLevel().registryAccess(), com.google.gson.JsonParser.parseString(json));
        helper.assertTrue(result.error().isEmpty(), "the test table parses: " + result.error().map(e -> e.message()).orElse(""));
        return result.result().orElseThrow();
    }

    private static RewardClaims load(CompoundTag tag, MinecraftServer server) {
        try {
            var method = RewardClaims.class.getDeclaredMethod("load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
            method.setAccessible(true); // private: the SavedData factory calls it
            return (RewardClaims) method.invoke(null, tag, server.registryAccess());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("RewardClaims.load", e);
        }
    }

    /**
     * The reward claims store: a gated pool needs an id; a first clear pays once per tier; a weekly limit skips once
     * used up, and a count from an older week no longer counts; pity pays after that many misses and starts over;
     * a skipped pool is no miss; no claimant (the dry run) rolls ungated; the store survives a save and load with
     * unknown and missing fields; and the reset command removes only what it names, "everyone" only with confirm.
     */
    public static void rewardClaims(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_claims_" + suffix());
        Vec3 origin = Vec3.atCenterOf(helper.absolutePos(DUNGEON));
        UUID uuid = UUID.randomUUID();

        var noId = RewardTables.parse(level.registryAccess(), com.google.gson.JsonParser.parseString(
            "{\"pools\": [{\"first_clear\": true, \"items\": [{\"id\": \"minecraft:stone\"}]}]}"));
        helper.assertTrue(noId.error().isPresent(), "a gated pool without an id fails to load");

        RewardTable table = table(helper, """
            {"pools": [{"id": "clear", "first_clear": true, "items": [{"id": "minecraft:diamond"}]},
                       {"id": "weekly", "weekly_limit": 2, "items": [{"id": "minecraft:emerald"}]},
                       {"id": "pity", "pity": 3, "chance": 0, "items": [{"id": "minecraft:gold_ingot"}]},
                       {"id": "capped", "weekly_limit": 1, "pity": 5, "items": [{"id": "minecraft:iron_ingot"}]}]}""");
        RewardClaims store = new RewardClaims();
        CompletionPayout.Claimant claimant = new CompletionPayout.Claimant(store, uuid, id);
        List<CompletionPayout.TablePayout> paid = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            paid.add(CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(), null, origin, null, claimant));
            if (i < 3) {
                helper.assertTrue(store.claim(uuid, RewardClaims.key(id, "pity")).misses() == i + 1,
                    "a chance-0 pool counts a miss each time: " + store.claim(uuid, RewardClaims.key(id, "pity")));
            }
        }
        // Audit 2027-01-02, L29: a loot table that gives nothing (here: it is gone) doesn't use the first clear up.
        RewardTable goneTable = table(helper, """
            {"pools": [{"id": "gone", "first_clear": true, "loot_table": "arenas_ld:gt_no_such_table"}]}""");
        CompletionPayout.payPools(level, goneTable, DifficultyTier.NORMAL, List.of(), null, origin, null, claimant);
        helper.assertTrue(store.claim(uuid, RewardClaims.key(id, "gone")).firstClears().isEmpty(), "nothing came out: still a first clear");
        // Read now: the hard-tier payout below rolls the pity pool again and counts a new miss.
        int missesAfterPity = store.claim(uuid, RewardClaims.key(id, "pity")).misses();
        helper.assertTrue(count(paid.get(0).items(), Items.DIAMOND) == 1 && count(paid.get(1).items(), Items.DIAMOND) == 0
            && hasKey(paid.get(1).lines(), "message.arenas_ld.reward.pool.skip.first_clear"), "a first clear pays once per tier");
        helper.assertTrue(count(CompletionPayout.payPools(level, table, DifficultyTier.HARD, List.of(), null, origin, null,
            claimant).items(), Items.DIAMOND) == 1, "another tier's first clear pays again");
        helper.assertTrue(count(paid.get(0).items(), Items.EMERALD) == 1 && count(paid.get(1).items(), Items.EMERALD) == 1
            && count(paid.get(2).items(), Items.EMERALD) == 0
            && hasKey(paid.get(2).lines(), "message.arenas_ld.reward.pool.skip.weekly"), "a weekly limit of 2 pays twice");
        helper.assertTrue(count(paid.get(3).items(), Items.GOLD_INGOT) == 1
                && hasKey(paid.get(3).lines(), "message.arenas_ld.reward.pool.pity")
                && missesAfterPity == 0,
            "pity pays on the fourth completion and starts over: " + paid.get(3).items() + " " + missesAfterPity);
        helper.assertTrue(count(paid.get(1).items(), Items.IRON_INGOT) == 0
                && store.claim(uuid, RewardClaims.key(id, "capped")).misses() == 0,
            "a pool skipped by its weekly limit is no pity miss");

        // No claimant (the dry run): gated pools roll as if nothing was claimed, and no store is written.
        for (int i = 0; i < 2; i++) {
            helper.assertTrue(count(CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(), null, origin,
                null, null).items(), Items.DIAMOND) == 1, "without a claimant a first clear rolls ungated");
        }

        // Save and load: every field survives; an unknown field or a missing one doesn't break the file.
        RewardClaims.Claim kept = store.claim(uuid, RewardClaims.key(id, "clear"));
        helper.assertTrue(kept.firstClears().equals(EnumSet.of(DifficultyTier.NORMAL, DifficultyTier.HARD)),
            "the first clears were recorded: " + kept);
        RewardClaims reloaded = load(store.save(new CompoundTag(), server.registryAccess()), server);
        for (String pool : List.of("clear", "weekly", "pity", "capped")) {
            String key = RewardClaims.key(id, pool);
            helper.assertTrue(reloaded.claim(uuid, key).equals(store.claim(uuid, key)),
                "the claim on " + pool + " survives a save: " + reloaded.claim(uuid, key));
        }
        long lastWeek = RewardClaims.currentWeek() - 7;
        CompoundTag old = new CompoundTag();
        old.putLong("week", lastWeek);
        old.putInt("week_count", 2);
        old.putString("from_the_future", "ignored");
        CompoundTag pools = new CompoundTag();
        pools.put(RewardClaims.key(id, "weekly"), old);
        pools.put(RewardClaims.key(id, "pity"), new CompoundTag());
        CompoundTag element = new CompoundTag();
        element.putUUID("uuid", uuid);
        element.put("claims", pools);
        ListTag players = new ListTag();
        players.add(element);
        CompoundTag file = new CompoundTag();
        file.put("players", players);
        RewardClaims older = load(file, server);
        RewardClaims.Claim lastWeeks = older.claim(uuid, RewardClaims.key(id, "weekly"));
        helper.assertTrue(lastWeeks.weekCount() == 2 && lastWeeks.countIn(RewardClaims.currentWeek()) == 0,
            "last week's count no longer counts: " + lastWeeks);
        helper.assertTrue(older.claim(uuid, RewardClaims.key(id, "pity")).equals(RewardClaims.Claim.EMPTY),
            "a claim with every field missing loads empty");
        helper.assertTrue(count(CompletionPayout.payPools(level, table, DifficultyTier.NORMAL, List.of(), null, origin, null,
                new CompletionPayout.Claimant(older, uuid, id)).items(), Items.EMERALD) == 1
                && older.claim(uuid, RewardClaims.key(id, "weekly")).countIn(RewardClaims.currentWeek()) == 1,
            "a new week pays the weekly pool again");

        // The admin commands work on the world's store.
        ServerPlayer target = helper.makeMockServerPlayerInLevel();
        RewardClaims world = RewardClaims.get(server);
        ResourceLocation other = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_claims_other_" + suffix());
        try {
            world.paid(target.getUUID(), RewardClaims.key(id, "p1"), DifficultyTier.NORMAL, false);
            world.paid(target.getUUID(), RewardClaims.key(id, "p2"), DifficultyTier.NORMAL, false);
            world.paid(target.getUUID(), RewardClaims.key(other, "p1"), DifficultyTier.NORMAL, false);
            CommandSourceStack source = server.createCommandSourceStack().withSuppressedOutput();
            var dispatcher = server.getCommands().getDispatcher();
            int players0 = world.playerCount();
            try {
                // A selector, not the bare name: a name goes through the profile cache, which the test server lacks.
                // A unique tag, since every mock player has the same name.
                String tag = "gt_claims_" + suffix();
                target.addTag(tag);
                dispatcher.execute("arenasld activity rewards reset @a[tag=" + tag + "] " + id + " p1", source);
                dispatcher.execute("arenasld activity rewards reset everyone", source);
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new IllegalStateException("reward claims command", e);
            }
            var left = world.claims(target.getUUID());
            helper.assertTrue(left.size() == 2 && !left.containsKey(RewardClaims.key(id, "p1"))
                    && left.containsKey(RewardClaims.key(id, "p2")) && left.containsKey(RewardClaims.key(other, "p1")),
                "the reset removed only the named pool: " + left.keySet());
            helper.assertTrue(world.playerCount() == players0, "reset everyone without confirm changes nothing");
        } finally {
            world.reset(target.getUUID(), null, null);
            server.getPlayerList().remove(target);
        }
        helper.succeed();
    }

    /**
     * The explicit run level per tier: an old save without runLevel reads level_N from the loot table, the typed
     * {@code run_level} field (and the {@code settings <id> level} command) overrides it and is range-checked, the
     * with-ers keep it, and {@code default} goes back to the loot table's level.
     */
    public static void runLevel(GameTestHelper helper) {
        // Old saves: no runLevel key loads as -1 and still reads the level from the table id.
        TierConfig dungeonTier = new TierConfig(1, 1, "falleneden:arenas/level_40", 60, true, 0L, 0, List.of(), false, -1);
        CompoundTag dungeonTag = (CompoundTag) TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, dungeonTier).getOrThrow();
        dungeonTag.remove("runLevel");
        TierConfig oldDungeon = TierConfig.CODEC.parse(NbtOps.INSTANCE, dungeonTag).getOrThrow();
        helper.assertTrue(oldDungeon.runLevel() == -1 && oldDungeon.effectiveRunLevel() == 40,
            "an old dungeon tier reads level_40: " + oldDungeon.effectiveRunLevel());
        RaidTierConfig raidTier = new RaidTierConfig(1, 1, "falleneden:arenas/level_40", 60, true, 0L, 0, 0, 0.1,
            List.of(), false, -1);
        CompoundTag raidTag = raidTier.toNbt();
        raidTag.remove("runLevel");
        RaidTierConfig oldRaid = RaidTierConfig.fromNbt(raidTag);
        helper.assertTrue(oldRaid.runLevel() == -1 && oldRaid.effectiveRunLevel() == 40, "an old raid tier reads level_40");
        helper.assertTrue(dungeonTier.withRunLevel(25).withRewardCommands(List.of("say hi")).withAllowBlockBreaking(true)
            .effectiveRunLevel() == 25 && raidTier.withRunLevel(25).withRewardCommands(List.of("say hi"))
            .effectiveRunLevel() == 25, "the with-ers keep an explicit level");

        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_level_" + suffix());
            helper.assertTrue(ActivityRegistry.changeId(controller, id.toString()) == null, "test id set");
            controller.setTierConfig(DifficultyTier.HARD, dungeonTier);
            helper.assertTrue(controller.runLevel(DifficultyTier.HARD) == 40, "the table's level_40 counts by default");

            helper.assertTrue(SettingsCommands.setTier(server, id, "hard", "run_level", "25", "gt").refusal() == null
                && controller.runLevel(DifficultyTier.HARD) == 25, "an explicit level beats the table's");
            helper.assertTrue(SettingsCommands.setTier(server, id, "hard", "reward_currency", "5", "gt").refusal() == null
                && controller.runLevel(DifficultyTier.HARD) == 25, "editing another field keeps the level");
            helper.assertTrue(SettingsCommands.setTier(server, id, "hard", "run_level", "-2", "gt").refusal() != null
                && SettingsCommands.setTier(server, id, "hard", "run_level", "10001", "gt").refusal() != null
                && controller.runLevel(DifficultyTier.HARD) == 25, "out-of-range levels are refused");
            try {
                server.getCommands().getDispatcher().execute("arenasld activity settings " + id + " level hard default",
                    server.createCommandSourceStack().withSuppressedOutput());
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new IllegalStateException("settings level command", e);
            }
            helper.assertTrue(controller.getTierConfigs().get(DifficultyTier.HARD).runLevel() == -1
                && controller.runLevel(DifficultyTier.HARD) == 40, "default goes back to the table's level");
            helper.succeed();
        });
    }
}
