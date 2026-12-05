package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.rewards.CompletionPayout;
import net.ledok.arenas_ld.rewards.RewardMath;
import net.ledok.arenas_ld.rewards.RewardModifier;
import net.ledok.arenas_ld.rewards.RewardModifiers;
import net.ledok.arenas_ld.rewards.RunRewardContext;
import net.ledok.arenas_ld.rewards.RewardPayout;
import net.ledok.arenas_ld.rewards.RewardTable;
import net.ledok.arenas_ld.rewards.RewardTables;
import net.ledok.arenas_ld.util.EndRewardPerks;
import net.ledok.arenas_ld.util.RewardDelivery;
import net.ledok.arenas_ld.util.RunSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld activity rewards <id> <tier> [hardcore] [as <player>] [simulate <n>]} (op level 2):
 * what a completion of that tier would pay right now, without running the dungeon or raid.
 *
 * <p>It goes through the same steps as {@code handleWin}: the tier's table, currency and XP, the
 * controller's base rolls ({@link RunSettings#lootRolls}), the run-wide modifiers
 * ({@link RewardModifiers#forRun}: hardcore, activity modifiers, events, other mods) and, with
 * {@code as}, that player's LuckPerms bonuses and luck, all through {@link RewardPayout#compute}.
 * {@code simulate} then rolls the table into a throwaway list and counts the items. Nothing is
 * delivered, no reward command runs and nothing is saved. Lobby-picked run modifiers and the rental
 * cut are not included (they belong to one lobby, not to the tier).
 *
 * <p>The activity's data-driven reward table ({@link RewardTables}) is shown and simulated too: its file, each pool
 * of the tier, and whether it replaces the tier's own loot table. {@code rewards tables} lists every loaded table.
 *
 * <p>Loot functions with side effects (a mod's unique-item counter) do run on each roll; the
 * rolls use the level's RandomSource, as a real completion does.
 */
public final class RewardDryRun {
    /** Most table rolls one simulate may do, so a big table times a big n can't stall the tick. */
    static final int MAX_TABLE_ROLLS = 5000;
    /** Most completions one simulate asks for (the roll cap usually stops it first). */
    static final int MAX_COMPLETIONS = 10_000;
    /** Item kinds listed in chat; the rest are counted in one line. */
    private static final int MAX_ITEM_LINES = 20;

    private static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private static final SuggestionProvider<CommandSourceStack> TIERS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId), builder);

    private RewardDryRun() {
    }

    /** The {@code rewards} node; every optional part comes in this order: hardcore, as, simulate. */
    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return literal("rewards")
            // "tables" is a literal, so brigadier tries it before the id argument.
            .then(literal("tables").executes(ctx -> listTables(ctx.getSource())))
            .then(RewardClaimCommands.claimsNode())
            .then(RewardClaimCommands.resetNode())
            .then(argument("id", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS)
                .then(withTail(argument("tier", StringArgumentType.word()).suggests(TIERS), false)
                    .then(withTail(literal("hardcore"), true))));
    }

    /** {@code /arenasld activity rewards tables}: every loaded reward table binding, after a {@code /reload} too. */
    private static int listTables(CommandSourceStack source) {
        var all = RewardTables.all();
        if (all.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.reward_tables.none",
                "data/<namespace>/" + RewardTables.DIRECTORY + "/"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.reward_tables.header", all.size())
            .withStyle(ChatFormatting.GOLD), false);
        for (var entry : all.entrySet()) {
            RewardTable table = entry.getValue().table();
            Component line = Component.translatable("message.arenas_ld.admin.reward_tables.entry", entry.getKey().toString(),
                entry.getValue().file().toString(), table.pools().size(),
                Component.translatable(table.replaceTierLoot() ? "message.arenas_ld.admin.reward_tables.replace"
                    : "message.arenas_ld.admin.reward_tables.add"),
                Component.translatable(ArenasApi.activity(source.getServer(), entry.getKey()).isPresent()
                    ? "message.arenas_ld.admin.reward_tables.placed" : "message.arenas_ld.admin.reward_tables.unplaced"));
            source.sendSuccess(() -> line, false);
        }
        return all.size();
    }

    /** {@code [as <player>] [simulate <n>]} after {@code node}, which itself runs without them. */
    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T withTail(T node, boolean hardcore) {
        return node
            .executes(ctx -> run(ctx, hardcore, false, 0))
            .then(simulate(hardcore, false))
            .then(literal("as")
                .then(argument("player", EntityArgument.player())
                    .executes(ctx -> run(ctx, hardcore, true, 0))
                    .then(simulate(hardcore, true))))
            // 4.49.0: a class level to preview the raid XP cap and the XP level window with, without a player.
            .then(literal("level")
                .then(argument("level", IntegerArgumentType.integer(0, 1000))
                    .executes(ctx -> run(ctx, hardcore, false, 0))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> simulate(boolean hardcore, boolean asPlayer) {
        return literal("simulate")
            .then(argument("n", IntegerArgumentType.integer(1, MAX_COMPLETIONS))
                .executes(ctx -> run(ctx, hardcore, asPlayer, IntegerArgumentType.getInteger(ctx, "n"))));
    }

    /**
     * The tier as the dry run reads it: its rewards in the shape the real payout reads them
     * ({@link net.ledok.arenas_ld.rewards.TierRewards}, via {@code TierConfig.rewards()} or
     * {@code RaidTierConfig.rewards()}), whether it is on, and the modifier mode.
     */
    private record DryRunTier(net.ledok.arenas_ld.rewards.TierRewards pays, boolean enabled, RewardModifiers.Mode mode) {
        String lootTable() {
            return pays.lootTable();
        }

        long currency() {
            return pays.currency();
        }

        int xp() {
            return pays.skillXp();
        }

        int commands() {
            return pays.commands().size();
        }
    }

    private static int run(CommandContext<CommandSourceStack> ctx, boolean hardcore, boolean asPlayer, int completions)
        throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        String tierName = StringArgumentType.getString(ctx, "tier");
        @Nullable ServerPlayer player = asPlayer ? EntityArgument.getPlayer(ctx, "player") : null;
        int previewLevel;
        try {
            previewLevel = IntegerArgumentType.getInteger(ctx, "level");
        } catch (IllegalArgumentException e) {
            previewLevel = -1;
        }

        // May load the controller's chunk, like every admin call that reads its settings.
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        DifficultyTier tier = parseTier(tierName);
        if (tier == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.settings.unknown_tier", tierName,
                java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId)
                    .collect(java.util.stream.Collectors.joining(", "))));
            return 0;
        }
        DryRunTier rewards = switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                TierConfig t = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                yield new DryRunTier(t.rewards(), t.enabled(), RewardModifiers.Mode.DUNGEON);
            }
            case RaidControllerBlockEntity c -> {
                RaidTierConfig t = c.getTierConfig(tier);
                yield new DryRunTier(t.rewards(), t.enabled(), RewardModifiers.Mode.RAID);
            }
            default -> null;
        };
        if (rewards == null) {
            // Arenas pay per wave on their own curve (activity show lists it); they have no tiers.
            source.sendFailure(Component.translatable(host.asBlockEntity() instanceof ArenaControllerBlockEntity
                ? "message.arenas_ld.admin.settings.no_tiers" : "message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        if (!(host.asBlockEntity().getLevel() instanceof ServerLevel world)) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }

        String tierId = ActivityHost.difficultyId(tier);
        // The activity's data-driven reward table as a run starting now would snapshot it.
        @Nullable RewardTables.Bound bound = RewardTables.bound(id);
        @Nullable RewardTable table = bound == null ? null : bound.table();
        boolean replaced = table != null && table.replacesTierLoot(tier);
        String lootTable = replaced || rewards.lootTable() == null ? "" : rewards.lootTable();
        boolean withLoot = !lootTable.isEmpty();
        RunSettings settings = RunSettings.of(host.asBlockEntity());
        double baseRolls = settings.lootRolls();
        // No lobby picks and an unknown party size: what the arenas_ld:run loot condition sees in the simulation too.
        RunRewardContext dryRun = RunRewardContext.of(id, tierId, rewards.mode(), hardcore, List.of(), 0);
        List<RewardModifier> runModifiers = RewardModifiers.forRun(dryRun);
        // EndRewardPerks.forPlayer is what a winner who is online at the end gets.
        List<RewardModifier> perks = player == null ? List.of()
            : EndRewardPerks.forPlayer(player.getUUID(), EndRewardPerks.Mode.valueOf(rewards.mode().name())).modifiers();
        List<RewardModifier> modifiers = RewardPayout.join(perks, runModifiers);
        boolean puffish = net.ledok.arenas_ld.platform.ArenasPlatform.INSTANCE.isModLoaded("puffish_skills");
        boolean raid = rewards.mode() == RewardModifiers.Mode.RAID;
        int runLevel = rewards.pays().runLevel();
        int classLevel = !puffish ? -1 : player != null ? net.ledok.arenas_ld.rewards.RaidExperiencePacing.classLevel(player)
            : previewLevel >= 0 ? previewLevel : runLevel;
        // 4.49.2: no conversions for a winner who gets no XP, as the real payout does it.
        modifiers = net.ledok.arenas_ld.rewards.XpLevelWindow.conversionsFor(modifiers, raid ? "raid" : "dungeon",
            classLevel, runLevel);
        RewardPayout sample = RewardPayout.compute(baseRolls, rewards.currency(), rewards.xp(), modifiers, true, world.random);
        @Nullable Component classLine = null;
        // XP last, as the real payout does it (4.49.0): the raid pacing cap, then the XP level window. The class level is
        // the player's (as <player>), the given one (level <n>), else the tier's run level (a level-matched winner).
        if (puffish) {
            if (raid) {
                sample = net.ledok.arenas_ld.rewards.RaidExperiencePacing.limit(sample, player, classLevel);
            }
            sample = net.ledok.arenas_ld.rewards.XpLevelWindow.apply(sample, raid ? "raid" : "dungeon", classLevel, runLevel);
            if (classLevel >= 0) {
                classLine = Component.translatable("message.arenas_ld.admin.rewards.class_level", classLevel,
                    runLevel < 0 ? "?" : String.valueOf(runLevel)).withStyle(ChatFormatting.GRAY);
            }
        }

        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("message.arenas_ld.admin.rewards.header", id.toString(), tierId)
            .withStyle(ChatFormatting.GOLD));
        lines.add(player != null
            ? Component.translatable("message.arenas_ld.admin.rewards.as_player", player.getGameProfile().getName())
            : Component.translatable("message.arenas_ld.admin.rewards.no_player"));
        if (hardcore) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.hardcore"));
        }
        if (!rewards.enabled()) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.disabled").withStyle(ChatFormatting.YELLOW));
        }
        lines.add(Component.translatable("message.arenas_ld.admin.rewards.table",
            withLoot ? lootTable : Component.translatable("message.arenas_ld.admin.rewards.no_table"),
            RewardMath.number(baseRolls),
            Component.translatable(settings.hasOwnLootRolls() ? "message.arenas_ld.admin.rewards.rolls_own"
                : "message.arenas_ld.admin.rewards.rolls_global")));
        boolean tableMissing = withLoot && !tableExists(world, lootTable);
        if (tableMissing) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.unknown_table", lootTable)
                .withStyle(ChatFormatting.RED));
        }
        if (bound != null) {
            tableLines(bound, tier, replaced, lines);
        }
        // The same breakdown a winner sees in the Rewards tab ("Loot: base 3 · Hardcore ×2 → 6 (rolled 6)").
        if (classLine != null) {
            lines.add(classLine);
        }
        for (Component line : sample.lines(withLoot)) {
            lines.add(line.copy().withStyle(ChatFormatting.GRAY));
        }
        if (rewards.commands() > 0) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.commands", rewards.commands()));
        }

        boolean pools = table != null && table.hasPoolsFor(tier);
        if (completions > 0 && ((withLoot && !tableMissing) || pools)) {
            simulate(world, host, withLoot && !tableMissing ? lootTable : "", pools ? table : null, tier, player,
                baseRolls, rewards, modifiers, completions, lines, dryRun);
        }
        for (Component line : lines) {
            source.sendSuccess(() -> line, false);
        }
        return 1;
    }

    /** One kind of item and how often it came out. */
    private static final class Tally {
        final ItemStack stack;
        long count;
        int completions;
        int lastCompletion = -1;

        Tally(ItemStack stack) {
            this.stack = stack.copyWithCount(1);
        }
    }

    /** The reward table's file and, for this tier, each pool that pays and how ("2 draws, scaled"). */
    private static void tableLines(RewardTables.Bound bound, DifficultyTier tier, boolean replaced, List<Component> lines) {
        RewardTable table = bound.table();
        lines.add(Component.translatable(replaced ? "message.arenas_ld.admin.rewards.reward_table.replaces"
            : "message.arenas_ld.admin.rewards.reward_table", bound.file().toString()));
        List<RewardTable.Pool> pools = table.pools();
        boolean any = false;
        for (int i = 0; i < pools.size(); i++) {
            RewardTable.Pool pool = pools.get(i);
            if (!pool.appliesTo(tier)) {
                continue;
            }
            any = true;
            String what = pool.lootTable().map(ResourceLocation::toString).orElse("");
            if (!pool.items().isEmpty()) {
                StringBuilder items = new StringBuilder();
                for (ItemStack stack : pool.items()) {
                    items.append(items.isEmpty() ? "" : ", ").append(stack.getCount()).append("x ")
                        .append(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()));
                }
                what = what.isEmpty() ? items.toString() : what + " + " + items;
            }
            lines.add(Component.translatable(pool.scaled() ? "message.arenas_ld.admin.rewards.pool.scaled"
                    : "message.arenas_ld.admin.rewards.pool", pool.displayName(i), what, RewardMath.number(pool.rolls()),
                String.format(Locale.ROOT, "%.0f", pool.chance() * 100)).withStyle(ChatFormatting.GRAY));
            if (pool.gated()) {
                // The simulation rolls gated pools as for a player who claimed nothing yet.
                lines.add(Component.translatable("message.arenas_ld.admin.rewards.pool.gated",
                    RewardClaimCommands.gates(pool)).withStyle(ChatFormatting.DARK_GRAY));
            }
            if (pool.distribution() == RewardTable.Distribution.TOP_DAMAGE) {
                lines.add(Component.translatable("message.arenas_ld.admin.rewards.pool.top_damage")
                    .withStyle(ChatFormatting.DARK_GRAY));
            }
            pool.requiresContribution().ifPresent(gate -> lines.add(Component.translatable(
                "message.arenas_ld.admin.rewards.pool.contribution", contributionFloor(gate),
                Math.round(gate.belowFactor() * 100)).withStyle(ChatFormatting.DARK_GRAY)));
        }
        if (!any) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.pool.none").withStyle(ChatFormatting.GRAY));
        }
    }

    /** "25% damage or 30% healing", the floor's measures joined by "or" (any one is enough). */
    private static Component contributionFloor(RewardTable.ContributionGate gate) {
        Component out = null;
        String[] keys = {"damage", "healing", "tanked", "alive", "boss_time"};
        double[] values = {gate.damageShare(), gate.healingShare(), gate.tankedShare(), gate.aliveShare(),
            gate.bossTimeShare()};
        for (int k = 0; k < keys.length; k++) {
            if (values[k] <= 0) {
                continue;
            }
            Component part = Component.translatable("message.arenas_ld.admin.rewards.contribution." + keys[k],
                Math.round(values[k] * 100));
            out = out == null ? part
                : Component.translatable("message.arenas_ld.admin.rewards.contribution.or", out, part);
        }
        return out == null ? Component.empty() : out;
    }

    private static void simulate(ServerLevel world, ActivityHost host, String lootTable, @Nullable RewardTable table,
                                 DifficultyTier tier, @Nullable ServerPlayer player, double baseRolls, DryRunTier rewards,
                                 List<RewardModifier> modifiers, int completions, List<Component> lines,
                                 RunRewardContext run) {
        Vec3 origin = player != null ? player.position() : Vec3.atCenterOf(host.asBlockEntity().getBlockPos());
        List<Tally> tallies = new ArrayList<>();
        int tableRolls = 0;
        int done = 0;
        boolean capped = false;
        for (int i = 0; i < completions; i++) {
            // A fresh compute per completion: fractional rolls round differently each time, as they do live.
            int rolls = lootTable.isEmpty() ? 0
                : RewardPayout.compute(baseRolls, rewards.currency(), rewards.xp(), modifiers, true, world.random).rolls();
            if (tableRolls + rolls > MAX_TABLE_ROLLS) {
                capped = true;
                break;
            }
            // The reward table's pools, rolled the way a real completion rolls them.
            CompletionPayout.TablePayout pools = table == null ? CompletionPayout.TablePayout.NONE
                : CompletionPayout.payPools(world, table, tier, modifiers, player, origin, run);
            tableRolls += rolls + pools.draws();
            done++;
            List<ItemStack> rolled = new ArrayList<>(pools.items());
            if (rolls > 0) {
                rolled.addAll(RewardDelivery.rollLoot(world, lootTable, player, origin, rolls, run));
            }
            for (ItemStack stack : rolled) {
                Tally tally = null;
                for (Tally t : tallies) {
                    if (ItemStack.isSameItemSameComponents(t.stack, stack)) {
                        tally = t;
                        break;
                    }
                }
                if (tally == null) {
                    tally = new Tally(stack);
                    tallies.add(tally);
                }
                tally.count += stack.getCount();
                if (tally.lastCompletion != i) {
                    tally.lastCompletion = i;
                    tally.completions++;
                }
            }
        }
        if (done == 0) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.capped", MAX_TABLE_ROLLS)
                .withStyle(ChatFormatting.YELLOW));
            return;
        }
        lines.add(Component.translatable("message.arenas_ld.admin.rewards.simulated", done, tableRolls,
            RewardMath.number((double) tableRolls / done)).withStyle(ChatFormatting.GOLD));
        if (capped) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.capped", MAX_TABLE_ROLLS)
                .withStyle(ChatFormatting.YELLOW));
        }
        if (tallies.isEmpty()) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.nothing"));
            return;
        }
        tallies.sort(Comparator.comparingLong((Tally t) -> t.count).reversed());
        for (int i = 0; i < Math.min(MAX_ITEM_LINES, tallies.size()); i++) {
            Tally t = tallies.get(i);
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.item", t.stack.getDisplayName(), t.count,
                RewardMath.number((double) t.count / done),
                String.format(Locale.ROOT, "%.1f", 100.0 * t.completions / done)).withStyle(ChatFormatting.GRAY));
        }
        if (tallies.size() > MAX_ITEM_LINES) {
            lines.add(Component.translatable("message.arenas_ld.admin.rewards.more", tallies.size() - MAX_ITEM_LINES)
                .withStyle(ChatFormatting.GRAY));
        }
    }

    /** An unknown id resolves to {@link LootTable#EMPTY}, which a completion rolls into nothing. */
    private static boolean tableExists(ServerLevel world, String lootTable) {
        ResourceLocation id = ResourceLocation.tryParse(lootTable);
        return id != null && world.getServer().reloadableRegistries()
            .getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id)) != LootTable.EMPTY;
    }

    private static @Nullable DifficultyTier parseTier(String raw) {
        String name = raw.trim().toUpperCase(Locale.ROOT);
        // Raids call the top tier "legendary" in places; it is the same NIGHTMARE slot (as in activity tier).
        if (name.equals("LEGENDARY")) {
            return DifficultyTier.NIGHTMARE;
        }
        for (DifficultyTier tier : DifficultyTier.values()) {
            if (tier.name().equals(name)) return tier;
        }
        return null;
    }
}
