package net.ledok.arenas_ld.dungeon.run;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Where a winner's time landed on a time leaderboard (lower is better), so the win line can say
 * "New best! #2 on Hard" (4.47.0). Entries stay keyed by player name, as the saved boards are.
 *
 * @param rank         1-based place of the player's entry after the insert, or -1 when they are off the top list
 * @param previousTime the player's time on the board before this win, or -1 when they had no entry
 * @param time         this win's time in seconds
 */
public record LeaderboardPlacement(int rank, int previousTime, int time) {

    public static final LeaderboardPlacement NONE = new LeaderboardPlacement(-1, -1, 0);

    /**
     * Records {@code entry} on {@code list}, keeping only each player's best time and the top {@code max}, and
     * returns where it landed. The list is changed in place.
     */
    public static LeaderboardPlacement record(List<LeaderboardEntry> list, LeaderboardEntry entry, int max) {
        String name = entry.playerName();
        int previous = list.stream().filter(e -> e.playerName().equals(name))
            .mapToInt(LeaderboardEntry::timeSeconds).min().orElse(-1);
        list.removeIf(e -> e.playerName().equals(name) && e.timeSeconds() >= entry.timeSeconds());
        boolean alreadyBetter = list.stream().anyMatch(e -> e.playerName().equals(name));
        if (!alreadyBetter) {
            list.add(entry);
        }
        list.sort(Comparator.comparingInt(LeaderboardEntry::timeSeconds));
        if (list.size() > max) {
            list.subList(max, list.size()).clear();
        }
        return new LeaderboardPlacement(rankOf(list, name), previous, entry.timeSeconds());
    }

    /** 1-based place of {@code name} on a sorted board, or -1 when they are not on it. */
    public static int rankOf(List<LeaderboardEntry> list, String name) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).playerName().equals(name)) {
                return i + 1;
            }
        }
        return -1;
    }

    /**
     * This placement with the rank read again from the final board: a teammate recorded after this player in the
     * same win can push them down or off the top list.
     */
    public LeaderboardPlacement rankedOn(List<LeaderboardEntry> list, String name) {
        return new LeaderboardPlacement(rankOf(list, name), previousTime, time);
    }

    /** True when this win beat the player's earlier time on the board. */
    public boolean improved() {
        return rank > 0 && previousTime >= 0 && time < previousTime;
    }

    /**
     * The gold part for the win line, or {@code null} when the player is off the board: "New best! #2 on Hard"
     * for a faster time, "#2 on Hard" for a first entry, "Your best: #2 on Hard" when the old time still stands.
     */
    public MutableComponent describe(DifficultyTier tier) {
        if (rank <= 0) return null;
        Component tierName = Component.translatable("gui.arenas_ld.lobby.tier." + tier.name().toLowerCase(Locale.ROOT));
        String key = improved() ? "message.arenas_ld.leaderboard.new_best"
            : previousTime < 0 ? "message.arenas_ld.leaderboard.placed"
            : "message.arenas_ld.leaderboard.held";
        return Component.translatable(key, rank, tierName).withStyle(ChatFormatting.GOLD);
    }
}
