package net.ledok.arenas_ld.activity;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.rewards.RewardClaims;
import net.ledok.arenas_ld.rewards.RewardTable;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld activity rewards claims|reset} (op level 2, under the reward dry run's node): what a player has
 * claimed from the gated reward-table pools ({@link RewardClaims}: first clears, this week's count, pity misses), and
 * taking claims back so a pool pays again (a wrongly granted first clear, a test character, a new season).
 */
final class RewardClaimCommands {
    private RewardClaimCommands() {
    }

    /** {@code claims <player>}: offline players too (by their known profile). */
    static LiteralArgumentBuilder<CommandSourceStack> claimsNode() {
        return literal("claims")
            .then(argument("player", GameProfileArgument.gameProfile())
                .executes(RewardClaimCommands::list));
    }

    /**
     * {@code reset <player> [<activity> [<pool>]]} removes at once (one player's claims are a small, deliberate
     * change); {@code reset everyone [confirm]} previews first, like the season resets, so a typo wipes nothing.
     */
    static LiteralArgumentBuilder<CommandSourceStack> resetNode() {
        return literal("reset")
            // A literal, so brigadier tries it before the profile argument.
            .then(literal("everyone")
                .executes(ctx -> resetEveryone(ctx.getSource(), false))
                .then(literal("confirm").executes(ctx -> resetEveryone(ctx.getSource(), true))))
            .then(argument("player", GameProfileArgument.gameProfile())
                .executes(ctx -> reset(ctx, null, null))
                .then(argument("activity", ResourceLocationArgument.id())
                    .executes(ctx -> reset(ctx, ResourceLocationArgument.getId(ctx, "activity"), null))
                    .then(argument("pool", StringArgumentType.string())
                        .executes(ctx -> reset(ctx, ResourceLocationArgument.getId(ctx, "activity"),
                            StringArgumentType.getString(ctx, "pool"))))));
    }

    /** "first clear · 3 per week · pity after 10", for the dry run's pool line. */
    static Component gates(RewardTable.Pool pool) {
        List<Component> parts = new ArrayList<>();
        if (pool.firstClear()) {
            parts.add(Component.translatable("message.arenas_ld.admin.rewards.gate.first_clear"));
        }
        if (pool.weeklyLimit() > 0) {
            parts.add(Component.translatable("message.arenas_ld.admin.rewards.gate.weekly", pool.weeklyLimit()));
        }
        if (pool.pity() > 0) {
            parts.add(Component.translatable("message.arenas_ld.admin.rewards.gate.pity", pool.pity()));
        }
        return join(parts);
    }

    private static int list(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        RewardClaims store = RewardClaims.get(source.getServer());
        long week = RewardClaims.currentWeek();
        int shown = 0;
        for (GameProfile profile : GameProfileArgument.getGameProfiles(ctx, "player")) {
            Map<String, RewardClaims.Claim> claims = store.claims(profile.getId());
            if (claims.isEmpty()) {
                source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.claims.none", profile.getName()), false);
                continue;
            }
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.claims.header", profile.getName(),
                claims.size(), LocalDate.ofEpochDay(week).toString()).withStyle(ChatFormatting.GOLD), false);
            for (Map.Entry<String, RewardClaims.Claim> entry : claims.entrySet()) {
                RewardClaims.Claim claim = entry.getValue();
                List<Component> parts = new ArrayList<>();
                if (!claim.firstClears().isEmpty()) {
                    StringBuilder tiers = new StringBuilder();
                    for (DifficultyTier tier : DifficultyTier.values()) {
                        if (claim.firstClears().contains(tier)) {
                            tiers.append(tiers.isEmpty() ? "" : ", ").append(ActivityHost.difficultyId(tier));
                        }
                    }
                    parts.add(Component.translatable("message.arenas_ld.admin.claims.first_clears", tiers.toString()));
                }
                if (claim.countIn(week) > 0) {
                    parts.add(Component.translatable("message.arenas_ld.admin.claims.week", claim.countIn(week)));
                }
                if (claim.misses() > 0) {
                    parts.add(Component.translatable("message.arenas_ld.admin.claims.misses", claim.misses()));
                }
                if (parts.isEmpty()) {
                    // Only last week's count is left; it no longer limits anything.
                    continue;
                }
                Component line = Component.translatable("message.arenas_ld.admin.claims.entry", entry.getKey(), join(parts))
                    .withStyle(ChatFormatting.GRAY);
                source.sendSuccess(() -> line, false);
            }
            shown++;
        }
        return shown;
    }

    private static int reset(CommandContext<CommandSourceStack> ctx, @Nullable ResourceLocation activity,
                             @Nullable String pool) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        RewardClaims store = RewardClaims.get(source.getServer());
        String scope = activity == null ? "*" : pool == null ? activity.toString() : RewardClaims.key(activity, pool);
        int total = 0;
        for (GameProfile profile : GameProfileArgument.getGameProfiles(ctx, "player")) {
            int removed = store.reset(profile.getId(), activity, pool);
            total += removed;
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.claims.reset", removed,
                profile.getName(), scope), true);
            if (removed > 0) {
                AdminLog.action(source.getServer(), source.getTextName(), activity, "reward_claims_reset", removed,
                    profile.getName(), scope);
            }
        }
        return total;
    }

    private static int resetEveryone(CommandSourceStack source, boolean confirm) {
        RewardClaims store = RewardClaims.get(source.getServer());
        int players = store.playerCount();
        if (!confirm) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.claims.reset_everyone_preview",
                players), false);
            return players;
        }
        store.reset(null, null, null);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.claims.reset_everyone_done", players), true);
        AdminLog.action(source.getServer(), source.getTextName(), null, "reward_claims_reset_all", players);
        return players;
    }

    private static Component join(List<Component> parts) {
        MutableComponent out = Component.empty();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                out.append(Component.literal(" · "));
            }
            out.append(parts.get(i));
        }
        return out;
    }
}
