package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.compat.PuffishSkillsCompat;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.packet.LootRewardPayload;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.ledok.arenas_ld.stats.RunStats;
import net.ledok.arenas_ld.util.EndRewardPerks;
import net.ledok.arenas_ld.util.PlayerStatsStore;
import net.ledok.arenas_ld.util.RewardCommands;
import net.ledok.arenas_ld.util.RewardDelivery;
import net.ledok.arenas_ld.util.RunRentals;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The completion payout of a won dungeon or raid, in one place: each winner's win is counted, their
 * modifiers stack ({@link RewardModifiers#forRun} for the run, LuckPerms perks and the rental cut per
 * player, all through {@link RewardPayout#compute}), the tier's table is rolled, items, currency and
 * skill XP are delivered (offline winners through the economy inbox), the loot popup is sent and the
 * breakdown goes to the run's Rewards tab. {@link #runCommands} then runs the tier's reward commands.
 *
 * <p>The activity's data-driven {@link RewardTable} (4.47.0, snapshotted at run start) joins the same delivery: its
 * pools' stacks are added to the winner's loot before it is delivered, so they reach the inbox, the popup and the
 * run's loot list like the tier's own; with {@code replace_tier_loot} the tier's table is not rolled on its tiers.
 *
 * <p>Pools may opt in to a contribution floor or to paying only the top damage dealer ({@link Contribution}, 4.47.0);
 * the shares are read once per payout and only when such a pool pays on the tier.
 *
 * <p>Other mods' {@link CompletionRewards} sources (4.47.0) are asked per winner right after the table and join
 * the same delivery; reward modifiers don't scale their stacks.
 *
 * <p>Until 4.47.0 {@code DungeonRunLifecycle.handleWin} and {@code RaidRunLifecycle.handleWin} each
 * carried their own copy of this loop, so a reward change had to be made twice and the two could drift.
 * What still differs between the modes stays with the caller: the dungeon's leaderboard (the
 * {@code onlineWinner} hook, before delivery) and its effect wipe before the commands.
 */
public final class CompletionPayout {
    private CompletionPayout() {
    }

    /**
     * Which kind of completion pays: picks the stats counter, the modifier and perk mode, the popup
     * and the inbox reasons.
     */
    public enum Mode {
        DUNGEON(RewardModifiers.Mode.DUNGEON, EndRewardPerks.Mode.DUNGEON, PlayerStatsStore.Mode.DUNGEON,
            LootRewardPayload.Source.DUNGEON_WIN, "DUNGEON_LOOT", "DUNGEON_REWARD"),
        RAID(RewardModifiers.Mode.RAID, EndRewardPerks.Mode.RAID, PlayerStatsStore.Mode.RAID,
            LootRewardPayload.Source.RAID_WIN, "RAID_LOOT", "RAID_REWARD");

        final RewardModifiers.Mode modifiers;
        final EndRewardPerks.Mode perks;
        final PlayerStatsStore.Mode stats;
        final LootRewardPayload.Source popup;
        /** The economy inbox reasons, unchanged from before 4.47.0 (Economy_LD logs and filters by them). */
        final String lootReason;
        final String currencyReason;

        Mode(RewardModifiers.Mode modifiers, EndRewardPerks.Mode perks, PlayerStatsStore.Mode stats,
             LootRewardPayload.Source popup, String lootReason, String currencyReason) {
            this.modifiers = modifiers;
            this.perks = perks;
            this.stats = stats;
            this.popup = popup;
            this.lootReason = lootReason;
            this.currencyReason = currencyReason;
        }
    }

    /**
     * One won run, as the payout needs it.
     *
     * @param activity      the controller's activity id (activity modifiers, events)
     * @param hardcore      the run was hardcore (the hardcore modifier)
     * @param runModifiers  the run modifiers picked in the lobby
     * @param baseRolls     the controller's base rolls ({@code RunSettings.lootRolls})
     * @param rewards       the tier's rewards, from the run's snapshot of the tier
     * @param perkSnapshots LuckPerms perks captured while each player was online in the run; a mutable map (the
     *                      payout refreshes online winners' entries), null for none
     * @param stats         the run's stats, or null when the run keeps none (then the breakdown goes to chat)
     * @param origin        where offline winners' loot is rolled and position-less commands run
     * @param practice      a staff practice run: pays nothing (a safety net; practice wins end before the payout)
     * @param table         the activity's data-driven reward table as the run snapshotted it, or null (tier only)
     * @param partySize     how many players started the run (the party-size factor), 0 when unknown
     * @param finishPartySize how many of them are still in the run at payout (see {@link RunRewardContext})
     */
    public record Win(ServerLevel world, Mode mode, @Nullable ResourceLocation activity, DifficultyTier tier,
                      boolean hardcore, List<String> runModifiers, double baseRolls, TierRewards rewards,
                      Map<UUID, EndRewardPerks> perkSnapshots, @Nullable RunStats stats, Vec3 origin,
                      boolean practice, @Nullable RewardTable table, int partySize, int finishPartySize) {
        /** A win where nobody left the run (or it isn't known who did). */
        public Win(ServerLevel world, Mode mode, @Nullable ResourceLocation activity, DifficultyTier tier,
                   boolean hardcore, List<String> runModifiers, double baseRolls, TierRewards rewards,
                   Map<UUID, EndRewardPerks> perkSnapshots, @Nullable RunStats stats, Vec3 origin, boolean practice,
                   @Nullable RewardTable table, int partySize) {
            this(world, mode, activity, tier, hardcore, runModifiers, baseRolls, rewards, perkSnapshots, stats, origin,
                practice, table, partySize, partySize);
        }

        /** A win without a known party size (no party-size factor). */
        public Win(ServerLevel world, Mode mode, @Nullable ResourceLocation activity, DifficultyTier tier,
                   boolean hardcore, List<String> runModifiers, double baseRolls, TierRewards rewards,
                   Map<UUID, EndRewardPerks> perkSnapshots, @Nullable RunStats stats, Vec3 origin, boolean practice,
                   @Nullable RewardTable table) {
            this(world, mode, activity, tier, hardcore, runModifiers, baseRolls, rewards, perkSnapshots, stats, origin,
                practice, table, 0);
        }

        /** A win paid by its tier alone (no reward table). */
        public Win(ServerLevel world, Mode mode, @Nullable ResourceLocation activity, DifficultyTier tier,
                   boolean hardcore, List<String> runModifiers, double baseRolls, TierRewards rewards,
                   Map<UUID, EndRewardPerks> perkSnapshots, @Nullable RunStats stats, Vec3 origin, boolean practice) {
            this(world, mode, activity, tier, hardcore, runModifiers, baseRolls, rewards, perkSnapshots, stats, origin,
                practice, null);
        }

        public Win {
            runModifiers = runModifiers == null ? List.of() : List.copyOf(runModifiers);
            rewards = rewards == null ? TierRewards.NONE : rewards;
            // Mutable: the payout refreshes an online winner's snapshot in it (EndRewardPerks.resolve), so an
            // immutable empty map here would throw on the first online winner.
            perkSnapshots = perkSnapshots == null ? new java.util.HashMap<>() : perkSnapshots;
        }
    }

    /**
     * Pays every winner of {@code win}: counts the win, rolls, delivers, shows the popup and records the
     * breakdown. Reward commands are not run here (see {@link #runCommands}).
     *
     * @param winners      the loot-eligible players
     * @param onlineWinner called for each online winner before their delivery (the dungeon leaderboard), or null
     */
    public static void payWinners(Win win, Collection<UUID> winners, @Nullable Consumer<ServerPlayer> onlineWinner) {
        if (win.practice()) {
            return;
        }
        ServerLevel world = win.world();
        Mode mode = win.mode();
        TierRewards rewards = win.rewards();
        @Nullable RewardTable table = win.table();
        // A table with replace_tier_loot takes over the loot on the tiers it has pools for; currency, XP and
        // commands still come from the tier.
        String tierLoot = table != null && table.replacesTierLoot(win.tier()) ? "" : rewards.lootTable();
        boolean withLoot = !tierLoot.isEmpty();
        // Every modifier (hardcore ×2, run modifiers, events, the party-size factor) stacks through one formula, with each
        // player's LuckPerms bonuses added in below.
        RunRewardContext runContext = RunRewardContext.of(win.activity(), ActivityHost.difficultyId(win.tier()),
            mode.modifiers, win.hardcore(), win.runModifiers(), win.partySize(), win.finishPartySize());
        List<RewardModifier> runModifiers = RewardModifiers.forRun(runContext);
        boolean puffishLoaded = ArenasPlatform.INSTANCE.isModLoaded("puffish_skills");
        PlayerStatsStore statsStore = PlayerStatsStore.get(world.getServer());
        // Only a table with first_clear / weekly_limit / pity pools touches the claims file.
        @Nullable RewardClaims claims = table != null && win.activity() != null && table.pools().stream()
            .anyMatch(RewardTable.Pool::gated) ? RewardClaims.get(world.getServer()) : null;
        boolean firstClearTaken = false;
        // An online first clear lands in the inventory, which only the next autosave writes (see the end).
        boolean firstClearOnline = false;
        // 4.53.3: every currency payout leaves an Economy_LD transaction row naming what paid.
        String currencyNote = RewardDelivery.rewardNote(win.activity(), ActivityHost.difficultyId(win.tier()),
            rewards.runLevel(), null);
        // Read once per payout and only for a table that asks for it (a contribution floor or a top-damage pool).
        @Nullable Contribution contribution = table != null && table.pools().stream().anyMatch(pool ->
            pool.appliesTo(win.tier()) && (pool.requiresContribution().isPresent()
                || pool.distribution() == RewardTable.Distribution.TOP_DAMAGE))
            ? Contribution.of(world.getServer(), win.stats(), winners, world.random) : null;

        for (UUID uuid : winners) {
            try {
                statsStore.recordWin(uuid, mode.stats);

                ServerPlayer player = world.getServer().getPlayerList().getPlayer(uuid);
                // LuckPerms perks (extra rolls, currency/XP multipliers): live when online, else the
                // run-start snapshot.
                EndRewardPerks perks = EndRewardPerks.resolve(win.perkSnapshots(), uuid, player != null, mode.perks);
                List<RewardModifier> modifiers = RewardPayout.join(
                    RewardPayout.join(perks.modifiers(), RunRentals.rewardModifiers(win.stats(), uuid)), runModifiers);
                String windowMode = mode == Mode.RAID ? "raid" : "dungeon";
                int classLevel = player != null && puffishLoaded ? RaidExperiencePacing.classLevel(player) : -1;
                // 4.49.2: a winner who gets no XP (10+ levels above) keeps their loot and currency: no conversions.
                modifiers = XpLevelWindow.conversionsFor(modifiers, windowMode, classLevel, rewards.runLevel());
                // 4.61.0 (audit M15): an offline winner (or no Puffish Skills) gets no XP, so keep their loot and currency.
                modifiers = RewardPayout.conversionsIfXpPaid(modifiers, player != null && puffishLoaded);
                RewardPayout payout = RewardPayout.compute(win.baseRolls(), rewards.currency(), rewards.skillXp(),
                    modifiers, true, world.random);
                // 4.53.3: the currency cap, after every modifier (hardcore, rank, run modifiers, party size).
                payout = payout.withCurrencyCap(CurrencyCap.forLevel(rewards.runLevel()));
                // XP last, after every modifier and Prime: the raid pacing cap, then the level window (4.49.0). Both read the
                // winner's class level, so they apply to online winners (offline winners get no XP anyway).
                if (player != null && puffishLoaded) {
                    if (mode == Mode.RAID) {
                        payout = RaidExperiencePacing.limit(payout, player, -1);
                    }
                    payout = XpLevelWindow.apply(payout, windowMode, classLevel, rewards.runLevel());
                }
                Vec3 rollAt = player != null ? player.position() : win.origin();
                List<ItemStack> loot = new java.util.ArrayList<>(payout.rolls() <= 0 || !withLoot ? List.of()
                    : RewardDelivery.rollLoot(world, tierLoot, player, rollAt, payout.rolls(), runContext));
                // The table's pools join the same delivery, so they reach the inventory/inbox, the popup and the
                // run's loot list exactly like the tier's own loot.
                Claimant claimant = claims == null ? null : new Claimant(claims, uuid, win.activity());
                TablePayout pools = table == null ? TablePayout.NONE
                    : payPools(world, table, win.tier(), modifiers, player, rollAt, runContext, claimant,
                        contribution == null ? null : new Contribution.View(contribution, uuid));
                boolean tookFirstClear = claimant != null && claimant.firstClearTaken;
                firstClearTaken |= tookFirstClear;
                firstClearOnline |= tookFirstClear && player != null;
                // Other mods' completion items (ArenasApi.registerCompletionRewardSource) ride the same delivery and
                // count as bonus items; modifiers never touch them.
                // A source that rolls a loot table through RewardDelivery sees this run in the arenas_ld:run condition.
                CompletionRewards.Context sourceContext = new CompletionRewards.Context(world, uuid, player, win.tier(), runContext);
                pools = pools.with(RunLootCondition.with(runContext, () -> CompletionRewards.collect(sourceContext)));
                loot.addAll(pools.items());
                // Counted before delivery: Inventory.add empties the stacks it takes, and pools.items() holds the same
                // stack objects, so counting after giveStacks would always show "0 bonus items".
                int bonusItems = itemCount(pools.items());
                long currency = payout.currency();

                if (player == null) {
                    // Offline but loot-eligible: the reward still lands via the economy inbox.
                    RewardDelivery.giveStacksOffline(win.stats(), uuid, loot, mode.lootReason);
                    RewardDelivery.giveCurrency(world.getServer(), uuid, currency, mode.currencyReason, currencyNote);
                    continue;
                }

                if (onlineWinner != null) {
                    net.ledok.arenas_ld.util.Payouts.player(world.getServer(), "The leaderboard entry", uuid,
                        () -> onlineWinner.accept(player));
                }

                List<LootRewardPayload.Entry> delivered = RewardDelivery.giveStacks(win.stats(), player, loot, mode.lootReason);
                RewardDelivery.giveCurrency(world.getServer(), uuid, currency, mode.currencyReason, currencyNote);

                int grantedXp = 0;
                int scaledXp = payout.xp();
                if (scaledXp > 0 && puffishLoaded && PuffishSkillsCompat.addExperience(player, scaledXp)) {
                    grantedXp = scaledXp;
                }

                RewardDelivery.notify(player, mode.popup, delivered, RewardDelivery.displayableCurrency(currency), grantedXp);
                // The breakdown goes to the run details' Rewards tab (D5); chat only when the run keeps no stats.
                if (RunStats.recordRewards(win.stats(), uuid, summary(payout.summary(withLoot), bonusItems),
                        payout.lines(withLoot))) {
                    RunStats.appendRewards(win.stats(), uuid, pools.lines());
                } else {
                    payout.tell(player, withLoot);
                    for (Component line : pools.lines()) {
                        player.sendSystemMessage(line.copy().withStyle(net.minecraft.ChatFormatting.GRAY));
                    }
                }
            } catch (OutOfMemoryError e) {
                throw e;
            } catch (Throwable t) {
                net.ledok.arenas_ld.util.Payouts.failed(world.getServer(), "The completion reward", uuid, t);
            }
        }
        if (firstClearTaken) {
            // A crash before the next world save must not hand the showcase item out a second time. The claim and the
            // item must survive together: an offline winner's item sits in the Economy inbox (saved outside the
            // world), but an online winner's is in the inventory, so their player files are written at the same
            // moment; else a crash would keep the claim and roll the item back, and the pool would skip them forever.
            // First clears are rare, so writing every online player's file here costs nothing that matters.
            if (firstClearOnline) {
                world.getServer().getPlayerList().saveAll();
            }
            claims.saveNow(world.getServer());
        }
    }

    /**
     * One winner's claims on a table's gated pools, for {@link #payPools}: the store, the player and the activity the
     * claims are keyed by. Null where nothing may be claimed (the dry run, game tests): gated pools then roll as if
     * nothing had been claimed yet, and nothing is written.
     */
    public static final class Claimant {
        final RewardClaims store;
        final UUID player;
        final ResourceLocation activity;
        /** Set when a first-clear pool paid, so the payout writes the file at once. */
        boolean firstClearTaken;

        public Claimant(RewardClaims store, UUID player, ResourceLocation activity) {
            this.store = store;
            this.player = player;
            this.activity = activity;
        }
    }

    /**
     * What a reward table's pools paid one winner: the stacks, one Rewards-tab line per pool that paid, and how
     * many draws were made in all (the dry run's roll cap counts them).
     */
    public record TablePayout(List<ItemStack> items, List<Component> lines, int draws) {
        public static final TablePayout NONE = new TablePayout(List.of(), List.of(), 0);

        /** These pools plus other mods' completion items (their stacks and lines; they make no draws). */
        TablePayout with(CompletionRewards.Result extra) {
            if (extra.items().isEmpty()) {
                return this;
            }
            List<ItemStack> allItems = new java.util.ArrayList<>(items);
            allItems.addAll(extra.items());
            List<Component> allLines = new java.util.ArrayList<>(lines);
            allLines.addAll(extra.lines());
            return new TablePayout(List.copyOf(allItems), List.copyOf(allLines), draws);
        }
    }

    /**
     * Rolls {@code table}'s pools for one winner on {@code tier}. Unscaled pools ignore every modifier (a guaranteed
     * item stays one item); scaled ones take the loot multiplier of {@code modifiers}, never flat bonuses or
     * conversions. Each pool's line names it and says how many draws and items it gave.
     */
    public static TablePayout payPools(ServerLevel world, RewardTable table, DifficultyTier tier, List<RewardModifier> modifiers,
                                @Nullable ServerPlayer player, Vec3 origin) {
        return payPools(world, table, tier, modifiers, player, origin, null);
    }

    /** As above, with the pools' loot tables rolled for {@code run} (the {@code arenas_ld:run} loot condition). */
    public static TablePayout payPools(ServerLevel world, RewardTable table, DifficultyTier tier, List<RewardModifier> modifiers,
                                @Nullable ServerPlayer player, Vec3 origin, @Nullable RunRewardContext run) {
        return payPools(world, table, tier, modifiers, player, origin, run, null);
    }

    /**
     * As above, with {@code claimant}'s claims checked and recorded for the gated pools: a {@code first_clear} pool
     * already paid on this tier and a {@code weekly_limit} pool used up this week are skipped with a Rewards-tab line
     * saying why; a {@code pity} pool that paid nothing that many completions in a row skips its chance and pays at
     * least one draw. Skips are not misses, so a capped week does not build up pity.
     */
    public static TablePayout payPools(ServerLevel world, RewardTable table, DifficultyTier tier, List<RewardModifier> modifiers,
                                @Nullable ServerPlayer player, Vec3 origin, @Nullable RunRewardContext run,
                                @Nullable Claimant claimant) {
        return payPools(world, table, tier, modifiers, player, origin, run, claimant, null);
    }

    /**
     * As above, with {@code contribution} deciding the pools that opt in to it: a {@code top_damage} pool pays only the
     * top damage dealer (the others get a line naming them; their claims are not touched), and a pool with a
     * {@code requires_contribution} floor the winner is below pays {@code below_factor} of its draws (0: skipped with a
     * line, not counted as a pity miss) and never forces a pity draw. Null (the dry run, game tests): those pools pay
     * as for a winner who passes and is the top damage dealer.
     */
    public static TablePayout payPools(ServerLevel world, RewardTable table, DifficultyTier tier, List<RewardModifier> modifiers,
                                @Nullable ServerPlayer player, Vec3 origin, @Nullable RunRewardContext run,
                                @Nullable Claimant claimant, @Nullable Contribution.View contribution) {
        List<ItemStack> items = new java.util.ArrayList<>();
        List<Component> lines = new java.util.ArrayList<>();
        double lootMultiplier = RewardMath.multiplier(modifiers, RewardModifier.Stat.LOOT);
        List<RewardTable.Pool> pools = table.pools();
        int allDraws = 0;
        for (int i = 0; i < pools.size(); i++) {
            RewardTable.Pool pool = pools.get(i);
            if (!pool.appliesTo(tier)) {
                continue;
            }
            if (contribution != null && pool.distribution() == RewardTable.Distribution.TOP_DAMAGE
                    && !contribution.isTopDamage()) {
                lines.add(Component.translatable("message.arenas_ld.reward.pool.skip.top_damage", pool.displayName(i),
                    contribution.contribution().topName()).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                continue;
            }
            // Below the floor: a soft cut of the draws (below_factor), or a skip when the factor is 0.
            boolean below = contribution != null && pool.requiresContribution().isPresent()
                && !pool.requiresContribution().get().passes(contribution.shares());
            double floorFactor = below ? pool.requiresContribution().get().belowFactor() : 1;
            if (below && floorFactor <= 0) {
                lines.add(Component.translatable("message.arenas_ld.reward.pool.skip.contribution", pool.displayName(i))
                    .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                continue;
            }
            boolean claims = claimant != null && pool.gated();
            String key = claims ? RewardClaims.key(claimant.activity, pool.id()) : "";
            RewardClaims.Claim claim = claims ? claimant.store.claim(claimant.player, key) : RewardClaims.Claim.EMPTY;
            if (claims && pool.firstClear() && claim.firstClears().contains(tier)) {
                lines.add(Component.translatable("message.arenas_ld.reward.pool.skip.first_clear", pool.displayName(i))
                    .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                continue;
            }
            if (claims && pool.weeklyLimit() > 0 && claim.countIn(RewardClaims.currentWeek()) >= pool.weeklyLimit()) {
                lines.add(Component.translatable("message.arenas_ld.reward.pool.skip.weekly", pool.displayName(i),
                    pool.weeklyLimit(), RewardClaims.nextReset().toString()).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                continue;
            }
            // Pity is a guarantee for players who take part: below the floor it waits (the misses still count up).
            boolean pityDue = claims && !below && pool.pity() > 0 && claim.misses() >= pool.pity();
            if (!pityDue && pool.chance() < 1 && world.random.nextDouble() >= pool.chance()) {
                if (claims) {
                    claimant.store.missed(claimant.player, key);
                }
                continue;
            }
            double expected = pool.rolls() * (pool.scaled() ? lootMultiplier : 1) * floorFactor;
            int draws = RewardMath.rolls(expected, world.random.nextDouble());
            if (pityDue && draws == 0 && expected > 0) {
                // The guarantee is "something", so a fractional pool that rounded to no draw still pays one.
                draws = 1;
            }
            allDraws += draws;
            int before = items.size();
            for (int d = 0; d < draws; d++) {
                pool.lootTable().ifPresent(id -> items.addAll(RewardDelivery.rollLoot(world, id.toString(), player, origin, run)));
                items.addAll(pool.itemCopies());
            }
            int count = 0;
            for (int k = before; k < items.size(); k++) {
                count += items.get(k).getCount();
            }
            if (claims) {
                // Only when something came out: a loot table that is gone or fails doesn't use up a first clear or the week.
                if (count > 0) {
                    claimant.store.paid(claimant.player, key, tier, pool.firstClear());
                    claimant.firstClearTaken |= pool.firstClear();
                } else {
                    claimant.store.missed(claimant.player, key);
                }
            }
            if (draws > 0) {
                lines.add(Component.translatable(pool.scaled() ? "message.arenas_ld.reward.pool.scaled"
                        : "message.arenas_ld.reward.pool", pool.displayName(i), draws, count));
                if (pityDue) {
                    lines.add(Component.translatable("message.arenas_ld.reward.pool.pity", pool.displayName(i), claim.misses())
                        .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                } else if (claims && pool.firstClear()) {
                    lines.add(Component.translatable("message.arenas_ld.reward.pool.first_clear", pool.displayName(i))
                        .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
                }
            }
            if (below) {
                // Also when the cut rounded the draws to none, so the player sees why the pool paid nothing.
                lines.add(Component.translatable("message.arenas_ld.reward.pool.below_contribution", pool.displayName(i),
                    Math.round(floorFactor * 100)).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
            }
        }
        return new TablePayout(List.copyOf(items), List.copyOf(lines), allDraws);
    }

    private static int itemCount(List<ItemStack> stacks) {
        int count = 0;
        for (ItemStack stack : stacks) {
            count += stack.getCount();
        }
        return count;
    }

    /** The Rewards tab's first line, with the table's items added ("3 loot rolls · 2 bonus items"). */
    private static Component summary(Component tierSummary, int count) {
        if (count == 0) {
            return tierSummary;
        }
        Component bonus = Component.translatable("gui.arenas_ld.run_details.got.bonus", count);
        return tierSummary.getString().isEmpty() ? bonus
            : Component.empty().append(tierSummary).append(Component.literal(" · ")).append(bonus);
    }

    /**
     * Runs the tier's reward commands for the winners at {@code win.origin()}. Offline winners get
     * their per-player commands on their next join. A practice run runs none.
     */
    public static void runCommands(Win win, Collection<UUID> winners) {
        if (win.practice()) {
            return;
        }
        RewardCommands.run(win.world(), win.origin(), winners, win.rewards().commands(), true);
    }
}
