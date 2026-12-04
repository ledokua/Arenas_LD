package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.stats.PlayerCounters;
import net.ledok.arenas_ld.stats.RunStats;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * How much each winner of one completion took part, read from the run's {@link RunStats} counters once per payout
 * (4.47.0), for the reward-table pools that opt in to a contribution floor ({@code requires_contribution}) or pay only
 * the top damage dealer ({@code distribution: "top_damage"}).
 *
 * <p>Every share is relative to the other winners, never to an absolute number: a restored run whose saved totals
 * were lost starts everyone's counters over at the same moment, so the shares stay fair, and no threshold has to be
 * retuned per dungeon or gear level. A measure nobody in the party has (no healer: nobody healed others) has no data
 * and is ignored, so it can neither pass nor fail anyone.
 *
 * <p>Without stats (run stats switched off, a run without them, or a winner the stats never saw) nobody is gated: the
 * feature must never take loot away because data is missing.
 */
public final class Contribution {
    /** No stats at all: every gate passes and {@code top_damage} goes to a random winner. */
    private static final Shares UNKNOWN = new Shares(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);

    /**
     * One winner's shares, each 0 to 1, or NaN when the party has no data for it.
     *
     * @param damage   their damage on run mobs / the winners' total
     * @param healing  their healing of other players / the winners' total
     * @param tanked   damage they took from enemies plus damage they blocked / the winners' total (tanks)
     * @param alive    their time alive / the longest any winner was alive (players downed early, AFK in a corner is
     *                 still alive: pair it with another measure)
     * @param bossTime seconds they hit a boss / the most seconds any winner hit one
     */
    public record Shares(double damage, double healing, double tanked, double alive, double bossTime) {
    }

    private final Map<UUID, Shares> shares;
    private final @Nullable UUID topDamage;
    private final String topName;

    private Contribution(Map<UUID, Shares> shares, @Nullable UUID topDamage, String topName) {
        this.shares = shares;
        this.topDamage = topDamage;
        this.topName = topName;
    }

    /**
     * The shares of {@code winners} in {@code stats} (null or switched off: none known). The top damage dealer is the
     * winner with the most damage; ties and a run without any damage data go to a random winner, so the showcase item
     * is still handed out.
     */
    public static Contribution of(MinecraftServer server, @Nullable RunStats stats, Collection<UUID> winners,
                                  RandomSource random) {
        Map<UUID, PlayerCounters> counters = new HashMap<>();
        if (stats != null && RunStats.enabled() && !stats.pvp) {
            for (UUID uuid : winners) {
                PlayerCounters c = stats.players().get(uuid);
                if (c != null) {
                    counters.put(uuid, c);
                }
            }
        }
        double dealt = 0, healed = 0, tanked = 0, maxAlive = 0, maxBoss = 0;
        for (PlayerCounters c : counters.values()) {
            dealt += Math.max(0, c.dealt);
            healed += Math.max(0, c.healedOthers);
            tanked += tanked(c);
            maxAlive = Math.max(maxAlive, c.aliveTicks);
            maxBoss = Math.max(maxBoss, c.bossActiveSeconds);
        }
        Map<UUID, Shares> shares = new HashMap<>();
        for (Map.Entry<UUID, PlayerCounters> entry : counters.entrySet()) {
            PlayerCounters c = entry.getValue();
            shares.put(entry.getKey(), new Shares(share(Math.max(0, c.dealt), dealt),
                share(Math.max(0, c.healedOthers), healed), share(tanked(c), tanked),
                share(c.aliveTicks, maxAlive), share(c.bossActiveSeconds, maxBoss)));
        }

        // The most damage wins; equal damage (or none recorded) is a coin flip between the tied winners.
        List<UUID> best = new ArrayList<>();
        float bestDealt = -1;
        for (UUID uuid : winners) {
            PlayerCounters c = counters.get(uuid);
            float value = c == null ? 0 : Math.max(0, c.dealt);
            if (value > bestDealt) {
                best.clear();
                bestDealt = value;
            }
            if (value == bestDealt) {
                best.add(uuid);
            }
        }
        UUID top = best.isEmpty() ? null : best.get(random.nextInt(best.size()));
        String name = "?";
        if (top != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(top);
            PlayerCounters c = counters.get(top);
            name = online != null ? online.getGameProfile().getName() : c != null && c.name != null ? c.name : top.toString();
        }
        return new Contribution(Map.copyOf(shares), top, name);
    }

    /** Game tests only: fixed shares and top damage dealer. */
    public static Contribution ofShares(Map<UUID, Shares> shares, @Nullable UUID topDamage, String topName) {
        return new Contribution(Map.copyOf(shares), topDamage, topName);
    }

    private static double tanked(PlayerCounters c) {
        return Math.max(0, c.takenEnemies) + Math.max(0, c.blocked());
    }

    private static double share(double value, double total) {
        return total > 0 ? Math.min(1, value / total) : Double.NaN;
    }

    /** The winner's shares; all unknown for a winner the stats never saw. */
    public Shares shares(UUID player) {
        return shares.getOrDefault(player, UNKNOWN);
    }

    /** Who a {@code top_damage} pool pays, or null when there were no winners. */
    public @Nullable UUID topDamage() {
        return topDamage;
    }

    /** The top damage dealer's name, for the other winners' Rewards-tab line. */
    public String topName() {
        return topName;
    }

    /** One winner's view, for {@link CompletionPayout#payPools}. */
    public record View(Contribution contribution, UUID player) {
        public Shares shares() {
            return contribution.shares(player);
        }

        public boolean isTopDamage() {
            return player.equals(contribution.topDamage());
        }
    }
}
