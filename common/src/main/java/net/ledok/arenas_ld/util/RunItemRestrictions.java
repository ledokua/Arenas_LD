package net.ledok.arenas_ld.util;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.ledok.arenas_ld.platform.ArenasEvents;

/**
 * Blocks the use of blacklisted items ({@link RunItemBlacklist}) while a player is inside an active
 * raid, dungeon, or arena run. Covers all three use paths: air use (throwing/eating), using an item
 * on a block (e.g. an ender pearl or glow ink sac), and using an item on an entity.
 */
public final class RunItemRestrictions {
    private RunItemRestrictions() {}

    public static void register() {
        // One check for all three right-click paths (item in the air, on a block, on an entity);
        // the loader glue cancels the interaction with FAIL when it returns true.
        ArenasEvents.USE_BLOCKED.add((player, hand) ->
            player instanceof ServerPlayer serverPlayer && blockBlacklisted(serverPlayer, hand));
        ArenasEvents.BLOCK_USE_BLOCKED.add((player, hand, pos) ->
            player instanceof ServerPlayer serverPlayer && blockUseBlocked(serverPlayer, pos));
    }

    /** True (and notifies the player) for a right-click on a {@code run_blocked_use_blocks} block while in a run. */
    static boolean blockUseBlocked(ServerPlayer player, net.minecraft.core.BlockPos pos) {
        java.util.List<String> blocked = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().run_blocked_use_blocks;
        if (blocked.isEmpty()) {
            return false;
        }
        net.minecraft.world.level.block.state.BlockState state = player.level().getBlockState(pos);
        if (!matches(state, blocked) || !isPlayerInRun(player)) {
            return false;
        }
        player.displayClientMessage(
            Component.translatableWithFallback("message.arenas_ld.run.block_use_blocked", "That can't be used during a run.").withStyle(ChatFormatting.RED), true);
        return true;
    }

    private static boolean matches(net.minecraft.world.level.block.state.BlockState state, java.util.List<String> entries) {
        for (String entry : entries) {
            if (entry.startsWith("#")) {
                net.minecraft.resources.ResourceLocation tag = net.minecraft.resources.ResourceLocation.tryParse(entry.substring(1));
                if (tag != null && state.is(net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, tag))) {
                    return true;
                }
            } else if (entry.equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())) {
                return true;
            }
        }
        return false;
    }

    /** True (and notifies the player) if a blacklisted item is being used while in a run. */
    private static boolean blockBlacklisted(ServerPlayer player, InteractionHand hand) {
        // Cheap blacklist test first; only then the (slightly heavier) "is in a run" lookup.
        if (!RunItemBlacklist.isBlacklisted(player.getItemInHand(hand)) || !isPlayerInRun(player)) {
            return false;
        }
        player.displayClientMessage(
            Component.translatable("message.arenas_ld.run.item_blocked").withStyle(ChatFormatting.RED), true);
        return true;
    }

    /** True while the player is a live participant in any raid, dungeon, or arena run. */
    public static boolean isPlayerInRun(ServerPlayer player) {
        return RunIndex.active(player.server, player.getUUID()) != null;
    }
}
