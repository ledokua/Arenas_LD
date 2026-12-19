package net.ledok.arenas_ld.rewards;

import net.ledok.arenas_ld.rewards.RewardModifier.Stat;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;

import java.util.ArrayList;
import java.util.List;

/**
 * One player's reward from one payout, after every modifier: how often the loot table rolls, and the
 * currency and skill XP. {@link #breakdown} is what the player is told.
 *
 * @param baseRolls the rolls before modifiers (fractional allowed); {@code expectedRolls} after them
 */
public record RewardPayout(double baseRolls, double expectedRolls, int rolls, long baseCurrency, long currency,
                           int baseXp, int xp, List<RewardModifier> modifiers, boolean lootConverted,
                           boolean currencyConverted) {

    /**
     * @param completion a run's end payout (dungeon or raid completion, arena summary): only these take
     *                   flat bonuses ("+2 loot rolls"); rooms and arena wave rows don't
     */
    public static RewardPayout compute(double baseRolls, long baseCurrency, int baseXp, List<RewardModifier> modifiers,
                                       boolean completion, RandomSource random) {
        List<RewardModifier> effective = new ArrayList<>(modifiers);
        if (!completion) {
            effective.removeIf(m -> m.kind() == RewardModifier.Kind.FLAT);
        }
        double rollsBase = baseRolls > 0 ? Math.max(0, baseRolls + RewardMath.flat(effective, Stat.LOOT)) : 0;
        // Audit L19: in double and clamped, so a huge flat bonus can't wrap around.
        long currencyBase = RewardMath.clampCurrency((double) baseCurrency + RewardMath.flat(effective, Stat.CURRENCY));
        int xpBase = RewardMath.clampXp((double) baseXp + RewardMath.flat(effective, Stat.XP));
        double expected = rollsBase * RewardMath.multiplier(effective, Stat.LOOT);

        // Conversions last: each final loot roll, and the currency, become increased XP.
        boolean lootConverted = false;
        double lootRate = RewardMath.conversion(effective, Stat.LOOT);
        if (lootRate > 0 && expected > 0) {
            effective.add(RewardModifier.increased(Stat.XP, lootRate * expected, "convert:loot", convertName(modifiers, Stat.LOOT)));
            expected = 0;
            lootConverted = true;
        }
        boolean currencyConverted = false;
        double currencyRate = RewardMath.conversion(effective, Stat.CURRENCY);
        if (currencyRate > 0) {
            effective.add(RewardModifier.increased(Stat.XP, currencyRate, "convert:currency", convertName(modifiers, Stat.CURRENCY)));
            currencyConverted = true;
        }
        long currency = currencyConverted ? 0 : Math.min(RewardMath.MAX_CURRENCY,
            RewardMath.scale(currencyBase, RewardMath.multiplier(effective, Stat.CURRENCY)));
        // Normal XP and conversion XP are rounded apart (4.49.1), so the cap and the window can keep the conversion whole.
        // Audit L19: each is at most MAX_XP, and so is the sum (in long, so it can't wrap).
        int xp = (int) Math.min(RewardMath.MAX_XP, (long) RewardMath.scale(xpBase,
            RewardMath.multiplier(effective.stream().filter(m -> !isConversion(m)).toList(), Stat.XP))
            + conversionXp(xpBase, effective));
        return new RewardPayout(rollsBase == 0 ? 0 : baseRolls, expected, lootConverted ? 0 : RewardMath.rolls(expected, random.nextDouble()),
            baseCurrency, currency, baseXp, xp, List.copyOf(effective), lootConverted, currencyConverted);
    }

    /**
     * This payout with its normal XP (base and bonuses) at most {@code cap} (raid XP pacing; 4.49.1). XP from
     * conversions ("items to XP", "currency to XP") is never capped: players pay loot or currency for it, so it is added
     * on top in full. With {@code baseOnly} the cap applies to the base XP before the bonuses, so every bonus counts.
     * The cut shows as a "Raid XP cap" XP modifier, placed before the conversion lines.
     */
    public RewardPayout withXpCap(int cap, boolean baseOnly) {
        int base = xpBase();
        double normalMultiplier = RewardMath.multiplier(normalXpModifiers(), Stat.XP);
        int normal = normalXp();
        int capped = baseOnly ? RewardMath.scale(Math.min(base, Math.max(0, cap)), normalMultiplier)
            : Math.min(normal, Math.max(0, cap));
        if (capped >= normal) {
            return this;
        }
        return scaleNormalXp(normal, capped, "raid_xp_cap", "message.arenas_ld.reward.source.raid_xp_cap");
    }

    /** {@link #withXpCap(int, boolean)} capping base and bonuses together (the default). */
    public RewardPayout withXpCap(int cap) {
        return withXpCap(cap, false);
    }

    /**
     * This payout with its normal XP × {@code share} (the XP level window; 4.49.0). Conversion XP is paid in full (4.49.1,
     * as for the raid cap). The cut shows as an XP modifier named {@code name}; loot and currency stay the same. A share
     * of 1 or more changes nothing.
     */
    public RewardPayout withXpShare(double share, String source, String name) {
        if (share >= 1.0 || xp <= 0) {
            return this;
        }
        int normal = normalXp();
        return scaleNormalXp(normal, (int) Math.floor(normal * Math.max(0, share)), source, name);
    }

    /**
     * This payout with its currency at most {@code cap} (4.53.3, see {@link CurrencyCap}); 0 or less = no cap. Applied
     * after every modifier. The cut shows as "cap N" in the currency line; loot and XP stay the same.
     */
    public RewardPayout withCurrencyCap(long cap) {
        if (cap <= 0 || currency <= cap) {
            return this;
        }
        List<RewardModifier> all = new ArrayList<>(modifiers);
        all.add(RewardModifier.more(Stat.CURRENCY, (double) cap / currency, CURRENCY_CAP, Long.toString(cap)));
        return new RewardPayout(baseRolls, expectedRolls, rolls, baseCurrency, cap, baseXp, xp, List.copyOf(all),
            lootConverted, currencyConverted);
    }

    /** The source of the currency cap's modifier: shown as "cap N" (N in its name), not as a ×factor. */
    public static final String CURRENCY_CAP = "currency_cap";

    /** The XP that comes from conversions (loot or currency turned into XP); 0 without one. */
    public int conversionXp() {
        return Math.max(0, xp - normalXp());
    }

    /** The XP from base and bonuses, without conversions. */
    public int normalXp() {
        if (modifiers.stream().noneMatch(RewardPayout::isConversion)) {
            return xp;
        }
        return Math.max(0, xp - Math.min(xp, conversionXp(xpBase(), modifiers)));
    }

    /** Cuts that limit normal XP only (raid cap, level window): they never scale the conversion XP. */
    private static final java.util.Set<String> NORMAL_ONLY = java.util.Set.of("raid_xp_cap", "xp_level_window");

    /** {@code base × Σ conversion bonuses × the more factors}: what the conversions add, rounded on their own. */
    private static int conversionXp(int base, List<RewardModifier> modifiers) {
        double increased = 0;
        double more = 1;
        for (RewardModifier modifier : modifiers) {
            if (modifier.stat() != Stat.XP) {
                continue;
            }
            if (isConversion(modifier) && modifier.kind() == RewardModifier.Kind.INCREASED) {
                increased += modifier.value();
            } else if (modifier.kind() == RewardModifier.Kind.MORE && !NORMAL_ONLY.contains(modifier.source())) {
                more *= Math.max(0, modifier.value());
            }
        }
        return increased <= 0 ? 0 : RewardMath.scale(base, increased * more);
    }

    private int xpBase() {
        return RewardMath.clampXp((double) baseXp + RewardMath.flat(modifiers, Stat.XP));
    }

    private List<RewardModifier> normalXpModifiers() {
        return modifiers.stream().filter(m -> !isConversion(m)).toList();
    }

    /** An XP modifier a conversion added ("convert:loot", "convert:currency"). */
    private static boolean isConversion(RewardModifier modifier) {
        return modifier.stat() == Stat.XP && modifier.source() != null && modifier.source().startsWith("convert:");
    }

    /** Normal XP from {@code normal} to {@code newNormal}, conversions kept; the marker goes before the conversion lines. */
    private RewardPayout scaleNormalXp(int normal, int newNormal, String source, String name) {
        int conversions = Math.max(0, xp - normal);
        double ratio = normal <= 0 ? 0 : (double) newNormal / normal;
        List<RewardModifier> all = new ArrayList<>(modifiers);
        int at = all.size();
        for (int k = 0; k < all.size(); k++) {
            if (isConversion(all.get(k))) {
                at = k;
                break;
            }
        }
        all.add(at, RewardModifier.more(Stat.XP, Math.max(0, ratio), source, name));
        return new RewardPayout(baseRolls, expectedRolls, rolls, baseCurrency, currency, baseXp,
            Math.max(0, newNormal) + conversions, List.copyOf(all), lootConverted, currencyConverted);
    }

    private static String convertName(List<RewardModifier> modifiers, Stat stat) {
        for (RewardModifier modifier : modifiers) {
            if (modifier.stat() == stat && modifier.kind() == RewardModifier.Kind.CONVERT) {
                return modifier.name();
            }
        }
        return "";
    }

    /**
     * 4.61.0 (audit M15): {@code modifiers} without conversions ("items to XP", "currency to XP") when no XP can be paid
     * to this winner (offline, or Puffish Skills missing): a conversion would take the loot or currency and give
     * nothing back. Unchanged when XP can be paid.
     */
    public static List<RewardModifier> conversionsIfXpPaid(List<RewardModifier> modifiers, boolean xpPaid) {
        if (xpPaid || modifiers.stream().noneMatch(m -> m.kind() == RewardModifier.Kind.CONVERT)) {
            return modifiers;
        }
        return modifiers.stream().filter(m -> m.kind() != RewardModifier.Kind.CONVERT).toList();
    }

    /** Both lists together: the player's own (LuckPerms) and the run's. */
    public static List<RewardModifier> join(List<RewardModifier> player, List<RewardModifier> run) {
        List<RewardModifier> all = new ArrayList<>(player.size() + run.size());
        all.addAll(player);
        all.addAll(run);
        return all;
    }

    /**
     * The breakdown lines of the stats this payout has, e.g. "Loot: base 3 · Prime +50% · Hardcore ×2 → 9
     * (rolled 9)". Nothing when no modifier changes anything.
     */
    public List<Component> breakdown(boolean withLoot) {
        if (modifiers.stream().allMatch(RewardModifier::isNeutral)) {
            return new ArrayList<>();
        }
        return lines(withLoot);
    }

    /** {@link #breakdown}, also when no modifier changes anything ("Loot: base 3 → 3"): the Rewards tab always shows it. */
    public List<Component> lines(boolean withLoot) {
        List<Component> lines = new ArrayList<>();
        if (withLoot && baseRolls > 0) {
            lines.add(RewardMath.breakdown(Stat.LOOT, RewardMath.number(baseRolls), modifiers, lootConverted
                ? Component.translatable("message.arenas_ld.reward.converted")
                : Component.translatable("message.arenas_ld.reward.rolled", RewardMath.number(expectedRolls), rolls)));
        }
        if (baseCurrency > 0) {
            lines.add(RewardMath.breakdown(Stat.CURRENCY, Long.toString(baseCurrency), modifiers, currencyConverted
                ? Component.translatable("message.arenas_ld.reward.converted")
                : Component.literal(Long.toString(currency))));
        }
        if (baseXp > 0) {
            lines.add(RewardMath.breakdown(Stat.XP, Integer.toString(baseXp), modifiers, Component.literal(Integer.toString(xp))));
        }
        return lines;
    }

    /**
     * What the player got, for the run details' Rewards tab: "6 loot rolls · 840 currency · 1,200 XP" (only the
     * stats this payout has; a converted one is left out, its XP is in the XP).
     */
    public Component summary(boolean withLoot) {
        List<Component> parts = new ArrayList<>();
        if (withLoot && baseRolls > 0 && !lootConverted) {
            parts.add(Component.translatable("gui.arenas_ld.run_details.got.loot", rolls));
        }
        if (baseCurrency > 0 && !currencyConverted) {
            parts.add(Component.translatable("gui.arenas_ld.run_details.got.currency", String.format("%,d", currency)));
        }
        if (xp > 0) {
            parts.add(Component.translatable("gui.arenas_ld.run_details.got.xp", String.format("%,d", xp)));
        }
        net.minecraft.network.chat.MutableComponent out = Component.empty();
        for (int i = 0; i < parts.size(); i++) {
            out.append(i == 0 ? Component.empty() : Component.literal(" · ")).append(parts.get(i));
        }
        return out;
    }

    /** Sends {@link #breakdown} in chat, gray. */
    public void tell(ServerPlayer player, boolean withLoot) {
        for (Component line : breakdown(withLoot)) {
            player.sendSystemMessage(line.copy().withStyle(ChatFormatting.GRAY));
        }
    }
}
