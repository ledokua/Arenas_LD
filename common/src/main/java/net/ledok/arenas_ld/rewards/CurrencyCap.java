package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.config.ArenasLdConfig;

/**
 * The currency cap of one player's payout (4.53.3): {@code currency_cap_per_level} × the tier's run level, or
 * {@code currency_cap_unleveled} when no run level is known. See {@link RewardPayout#withCurrencyCap}.
 */
public final class CurrencyCap {
    private CurrencyCap() {
    }

    /** The cap for a tier of this run level (≤ 0 = unknown); 0 = no cap. */
    public static long forLevel(int runLevel) {
        ArenasLdConfig config = ArenasLdConfig.getInstance();
        return of(runLevel, config.currency_cap_per_level, config.currency_cap_unleveled);
    }

    /** The rule itself (unit tests). */
    static long of(int runLevel, int perLevel, long unleveled) {
        if (runLevel > 0 && perLevel > 0) {
            return (long) perLevel * runLevel;
        }
        return Math.max(0L, unleveled);
    }
}
