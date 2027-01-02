package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.packet.LootRewardPayload;
import net.ledok.arenas_ld.rewards.RunLootCondition;
import net.ledok.arenas_ld.rewards.RunRewardContext;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.ledok.arenas_ld.platform.ArenasNetwork;

/**
 * Rolls run-reward loot tables and delivers the results with one policy everywhere:
 * items go straight into the player's inventory; whatever does not fit goes to the
 * Economy_LD inbox when that mod is present, and is dropped at the player's feet otherwise.
 * Offline players get their whole reward via the inbox (or nothing without economy —
 * logged so an admin can see it happened). Currency lands directly in the wallet for
 * online players and in the inbox for offline ones.
 *
 * <p>Each helper returns/accepts {@link LootRewardPayload.Entry} rows so callers can
 * follow up with {@link #notify} to drive the client's loot-reveal popup.
 */
public final class RewardDelivery {
    private RewardDelivery() {
    }

    /**
     * Rolls {@code lootTableId} once with GIFT parameters and, for an online player, their luck
     * attribute (so luck-scaled entries and quality work as they do for fishing or chests). An
     * unparseable or unknown id yields an empty list (unknown tables resolve to {@code LootTable.EMPTY}).
     *
     * <p>An offline player ({@code player} null, rewarded through the inbox) is rolled with CHEST
     * parameters: GIFT requires {@code this_entity}, and building it without one threw out of the
     * controller tick and crashed the server (4.16.0). A roll that fails anyway (a broken loot
     * table, a mod's condition) is logged and yields nothing, never an exception.
     */
    public static List<ItemStack> rollLoot(ServerLevel world, String lootTableId,
                                           @Nullable ServerPlayer player, Vec3 origin) {
        return rollLoot(world, lootTableId, player, origin, (RunRewardContext) null);
    }

    /**
     * As {@link #rollLoot(ServerLevel, String, ServerPlayer, Vec3)}, with {@code run} as the run the
     * {@code arenas_ld:run} loot condition checks during the roll (4.47.0). A null {@code run} keeps whatever
     * run an outer payout set ({@link RunLootCondition#with}), or none.
     */
    public static List<ItemStack> rollLoot(ServerLevel world, String lootTableId,
                                           @Nullable ServerPlayer player, Vec3 origin, @Nullable RunRewardContext run) {
        if (lootTableId == null || lootTableId.isEmpty()) {
            return List.of();
        }
        ResourceLocation id = ResourceLocation.tryParse(lootTableId);
        if (id == null) {
            ArenasLdMod.LOGGER.warn("Invalid reward loot table id: {}", lootTableId);
            return List.of();
        }
        try {
            LootTable table = world.getServer().reloadableRegistries()
                .getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
            LootParams.Builder builder = new LootParams.Builder(world)
                .withParameter(LootContextParams.ORIGIN, origin);
            LootParams params;
            if (player != null) {
                builder.withParameter(LootContextParams.THIS_ENTITY, player);
                builder.withLuck(player.getLuck());
                params = builder.create(LootContextParamSets.GIFT);
            } else {
                params = builder.create(LootContextParamSets.CHEST);
            }
            List<ItemStack> rolled = new ArrayList<>();
            // Set around the roll itself (try/finally inside with), so the condition sees this run and nothing leaks
            // into the next table rolled on the server thread.
            for (ItemStack stack : RunLootCondition.with(run, () -> table.getRandomItems(params))) {
                if (!stack.isEmpty()) {
                    rolled.add(stack);
                }
            }
            return rolled;
        } catch (RuntimeException | LinkageError e) {
            ArenasLdMod.LOGGER.error("Rolling reward loot table {} for {} failed; they get nothing from it",
                lootTableId, player != null ? player.getGameProfile().getName() : "an offline player", e);
            return List.of();
        }
    }

    /** Rolls {@code lootTableId} {@code rolls} times (at least once) and returns all the results together. */
    public static List<ItemStack> rollLoot(ServerLevel world, String lootTableId,
                                           @Nullable ServerPlayer player, Vec3 origin, int rolls) {
        return rollLoot(world, lootTableId, player, origin, rolls, null);
    }

    /** As {@link #rollLoot(ServerLevel, String, ServerPlayer, Vec3, int)}, rolled for {@code run} (the run condition). */
    public static List<ItemStack> rollLoot(ServerLevel world, String lootTableId, @Nullable ServerPlayer player,
                                           Vec3 origin, int rolls, @Nullable RunRewardContext run) {
        List<ItemStack> all = new ArrayList<>();
        for (int i = 0; i < Math.max(1, rolls); i++) {
            all.addAll(rollLoot(world, lootTableId, player, origin, run));
        }
        return all;
    }

    /**
     * Delivers stacks to an online player: inventory first, overflow to the economy inbox,
     * ground as the last resort. Returns one entry per input stack recording where it (or
     * its overflow) ended up, for the loot popup.
     */
    public static List<LootRewardPayload.Entry> giveStacks(ServerPlayer player, List<ItemStack> stacks, String reason) {
        return giveStacks(null, player, stacks, reason);
    }

    public static List<LootRewardPayload.Entry> giveStacks(@Nullable net.ledok.arenas_ld.stats.RunStats stats,
                                                           ServerPlayer player, List<ItemStack> stacks, String reason) {
        net.ledok.arenas_ld.stats.RunStats.onLoot(stats, player.getUUID(), stacks);
        List<LootRewardPayload.Entry> delivered = new ArrayList<>(stacks.size());
        // 4.61.0 (audit M16): the item inbox, not just the currency API; and a failed delivery drops the stack.
        boolean inboxAvailable = EconomyCompat.isItemInboxAvailable();
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack display = stack.copy();
            // Inventory.add consumes what fits and leaves the remainder in the stack.
            LootRewardPayload.Destination destination = LootRewardPayload.Destination.INVENTORY;
            if (!player.getInventory().add(stack) && !stack.isEmpty()) {
                if (inboxAvailable
                    && EconomyCompat.deliverItem(player.getUUID(), stack.copyWithCount(1), stack.getCount(), reason)) {
                    destination = LootRewardPayload.Destination.INBOX;
                } else {
                    player.drop(stack.copy(), false);
                    destination = LootRewardPayload.Destination.GROUND;
                }
            }
            delivered.add(new LootRewardPayload.Entry(display, destination));
        }
        return delivered;
    }

    /**
     * Delivers stacks to an offline player's economy inbox. Without Economy_LD's item inbox (or when a delivery
     * fails) there is nowhere durable to put them, so the loss is logged and the stacks are discarded.
     */
    public static void giveStacksOffline(@Nullable net.ledok.arenas_ld.stats.RunStats stats,
                                          UUID playerUuid, List<ItemStack> stacks, String reason) {
        net.ledok.arenas_ld.stats.RunStats.onLoot(stats, playerUuid, stacks);
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                continue;
            }
            // 4.61.0 (audit M16): a failed delivery is logged as lost too (deliverItem logged why); nothing claims it
            // reached the inbox.
            if (!EconomyCompat.isItemInboxAvailable()
                || !EconomyCompat.deliverItem(playerUuid, stack.copyWithCount(1), stack.getCount(), reason)) {
                ArenasLdMod.LOGGER.warn("Dropping reward {}x {} for offline player {} (no economy inbox to deliver it)",
                    stack.getCount(), stack.getItem(), playerUuid);
            }
        }
    }

    /**
     * Pays currency: straight into the wallet when the player is online, into the claimable
     * inbox when offline. No-op without Economy_LD.
     */
    public static void giveCurrency(MinecraftServer server, UUID playerUuid, long amount, String reason) {
        giveCurrency(server, playerUuid, amount, reason, null);
    }

    /**
     * {@link #giveCurrency(MinecraftServer, UUID, long, String)} with an Economy_LD transaction row (4.53.3): type
     * {@code reason}, and {@code note} naming what paid (see {@link #rewardNote}). A null note logs nothing extra.
     */
    public static void giveCurrency(MinecraftServer server, UUID playerUuid, long amount, String reason,
                                    @org.jetbrains.annotations.Nullable String note) {
        if (amount <= 0L || !EconomyCompat.isAvailable()) {
            return;
        }
        ServerPlayer player = server.getPlayerList().getPlayer(playerUuid);
        if (note == null) {
            if (player != null) {
                EconomyCompat.giveCurrency(playerUuid, player.getGameProfile().getName(), amount, reason);
            } else {
                EconomyCompat.deliverCurrency(playerUuid, amount, reason);
            }
            return;
        }
        if (player != null) {
            EconomyCompat.giveCurrency(playerUuid, player.getGameProfile().getName(), amount, reason, note);
        } else {
            EconomyCompat.deliverCurrency(playerUuid, amount, reason, note);
        }
    }

    /**
     * The transaction note of a payout: "arenas_ld:void_blossom · nightmare · Lv 40" (+ " · " + {@code extra}, e.g. a
     * room). Parts that aren't known are left out.
     */
    public static String rewardNote(@org.jetbrains.annotations.Nullable net.minecraft.resources.ResourceLocation activity,
                                    @org.jetbrains.annotations.Nullable String difficulty, int runLevel,
                                    @org.jetbrains.annotations.Nullable String extra) {
        List<String> parts = new java.util.ArrayList<>();
        parts.add(activity != null ? activity.toString() : "arenas_ld");
        if (difficulty != null && !difficulty.isBlank()) {
            parts.add(difficulty);
        }
        if (runLevel > 0) {
            parts.add("Lv " + runLevel);
        }
        if (extra != null && !extra.isBlank()) {
            parts.add(extra);
        }
        return String.join(" · ", parts);
    }

    /** True when the popup should show a currency line at all (economy present and amount &gt; 0). */
    public static long displayableCurrency(long amount) {
        return EconomyCompat.isAvailable() ? Math.max(0L, amount) : 0L;
    }

    /** Game tests only: the players whose payout fails right after they were paid. */
    public static volatile java.util.function.@org.jetbrains.annotations.Nullable Predicate<ServerPlayer> failForTest;

    /** Sends the loot-reveal popup for what this player just received. Skips fully empty rewards. */
    public static void notify(ServerPlayer player, LootRewardPayload.Source source,
                              List<LootRewardPayload.Entry> items, long currency, int skillXp) {
        notify(player, source, items, List.of(), currency, skillXp);
    }

    /** As {@link #notify(ServerPlayer, LootRewardPayload.Source, List, long, int)}, with granted
     *  status effects shown as their own cards (icon, level, duration) in the popup. */
    public static void notify(ServerPlayer player, LootRewardPayload.Source source,
                              List<LootRewardPayload.Entry> items, List<MobEffectInstance> effects,
                              long currency, int skillXp) {
        java.util.function.Predicate<ServerPlayer> fail = failForTest;
        if (fail != null && fail.test(player)) {
            throw new AbstractMethodError("game test: a payout that fails after it paid");
        }
        if (items.isEmpty() && effects.isEmpty() && currency <= 0L && skillXp <= 0) {
            return;
        }
        ArenasNetwork.sendToPlayer(player,
            new LootRewardPayload(source, LootRewardPayload.mergeStacks(items), effects, currency, skillXp));
    }
}
