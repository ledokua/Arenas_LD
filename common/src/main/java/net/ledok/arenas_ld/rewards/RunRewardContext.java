package net.ledok.arenas_ld.rewards;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * What a payout knows about the run it pays for (4.47.0): handed to {@link RewardModifiers#forRun(RunRewardContext)}
 * and to every {@link RewardModifiers.ContextSource}, so run-aware modifiers (the party-size factor, another mod's
 * "small group" bonus) can read more than the activity, difficulty and mode the old {@link RewardModifiers.Source} gets.
 *
 * @param activity     the controller's activity id, or null (then no source is asked)
 * @param difficulty   the difficulty id ({@code easy}, {@code hard} …), or null (arenas, or unknown)
 * @param mode         which run type pays
 * @param hardcore     the run was hardcore (an old run saved before hardcore became the {@code hardcore_run} modifier)
 * @param runModifiers the run modifier ids the lobby picked
 * @param partySize    how many players started the run, or 0 when unknown (no party-size factor)
 * @param finishPartySize how many of them are still in the run at payout (never more than {@code partySize}). The
 *                     party-size factor takes, per stat, the lower of the two sizes' factors, and
 *                     {@code min_party}/{@code max_party} test the size that is harder to meet, so players who leave
 *                     can neither raise a solo bonus (four start, three leave) nor keep a big party's bonus (three
 *                     alts start and /exit at once).
 */
public record RunRewardContext(@Nullable ResourceLocation activity, @Nullable String difficulty, RewardModifiers.Mode mode,
                               boolean hardcore, List<String> runModifiers, int partySize, int finishPartySize) {
    public RunRewardContext {
        runModifiers = runModifiers == null ? List.of() : List.copyOf(runModifiers);
        partySize = Math.max(0, partySize);
        finishPartySize = Math.max(0, Math.min(finishPartySize, partySize));
    }

    /** A context where nobody left (or the payout doesn't know who did): both sizes are {@code partySize}. */
    public static RunRewardContext of(@Nullable ResourceLocation activity, @Nullable String difficulty,
                                      RewardModifiers.Mode mode, boolean hardcore, Collection<String> picked,
                                      int partySize) {
        return of(activity, difficulty, mode, hardcore, picked, partySize, partySize);
    }

    public static RunRewardContext of(@Nullable ResourceLocation activity, @Nullable String difficulty,
                                      RewardModifiers.Mode mode, boolean hardcore, Collection<String> picked,
                                      int partySize, int finishPartySize) {
        return new RunRewardContext(activity, difficulty, mode, hardcore,
            picked == null ? List.of() : List.copyOf(picked), partySize, finishPartySize);
    }
}
