package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Completion items other mods add to a won dungeon or raid (4.47.0). Each registered {@link Source} is asked once
 * per loot-eligible winner inside {@link CompletionPayout#payWinners}, before delivery, and its stacks join that
 * winner's loot list. So they reach the inventory or, for offline winners, the economy inbox, the loot popup and the
 * run's loot list exactly like Arenas' own loot, without the other mod writing any delivery code.
 *
 * <p>The stacks are taken as they are: reward modifiers (LuckPerms, hardcore, events, a loot conversion) never
 * scale or remove them, because the source already decides what this player gets. Practice runs and arena runs
 * don't ask the sources, and neither does the reward dry run (a source may depend on live player state).
 */
public final class CompletionRewards {
    /** Gives one winner extra completion items; an empty list gives nothing. Runs on the server thread at payout. */
    @FunctionalInterface
    public interface Source {
        List<ItemStack> rewards(Context context);
    }

    /**
     * One winner of one payout, as a {@link Source} sees it.
     *
     * @param world  the run's level
     * @param player the winner's UUID
     * @param online the winner when online, else null (the items then go to the economy inbox)
     * @param tier   the difficulty tier that was won
     * @param run    the run's activity, difficulty id, mode, hardcore flag, picked run modifiers and party size
     */
    public record Context(ServerLevel world, UUID player, @Nullable ServerPlayer online, DifficultyTier tier,
                          RunRewardContext run) {
    }

    /** What the sources gave one winner: the stacks and one Rewards-tab line per source that gave anything. */
    public record Result(List<ItemStack> items, List<Component> lines) {
        public static final Result NONE = new Result(List.of(), List.of());
    }

    private record Registered(String name, Source source) {
    }

    private static final List<Registered> SOURCES = new CopyOnWriteArrayList<>();

    private CompletionRewards() {
    }

    /**
     * Adds a source. {@code name} is what players read in the Rewards tab ("Season tokens: 2 items"): a translation
     * key or literal text, like a reward modifier's name.
     */
    public static void register(String name, Source source) {
        SOURCES.add(new Registered(name == null ? "" : name, Objects.requireNonNull(source, "source")));
    }

    /** Asks every source for {@code context}'s winner; one that throws is logged and skipped. */
    public static Result collect(Context context) {
        if (SOURCES.isEmpty()) {
            return Result.NONE;
        }
        List<ItemStack> items = new ArrayList<>();
        List<Component> lines = new ArrayList<>();
        for (Registered registered : SOURCES) {
            List<ItemStack> given;
            try {
                given = registered.source().rewards(context);
            } catch (Throwable t) {
                ArenasLdMod.LOGGER.error("Completion reward source {} failed", registered.name(), t);
                continue;
            }
            if (given == null || given.isEmpty()) {
                continue;
            }
            int count = 0;
            for (ItemStack stack : given) {
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                // Copied, so a source may hand out the same template stack to every winner.
                items.add(stack.copy());
                count += stack.getCount();
            }
            if (count > 0) {
                lines.add(Component.translatable("message.arenas_ld.reward.extra",
                    RewardMath.sourceName(registered.name()), count));
            }
        }
        return items.isEmpty() ? Result.NONE : new Result(List.copyOf(items), List.copyOf(lines));
    }
}
