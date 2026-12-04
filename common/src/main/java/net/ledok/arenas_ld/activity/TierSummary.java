package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * What one difficulty tier means, for the lobby's difficulty card (4.47.0): only the facts a player can act on, not the
 * tier's reward setup (that card line waits for the reward rework, so it is not built twice).
 *
 * @param healthMultiplier mob max-health scale; 0 = hidden (the controller turned the line off with
 *                         {@code showTierHealth}, because its spawners have no {@code max_health} row to scale)
 * @param damageMultiplier the scale on damage players take in the run
 * @param timeSeconds      the run's time limit; 0 = unknown
 * @param runLevel         the number in the tier's loot table id ({@code level_40} → 40), or -1 for none
 * @param hpPerPlayer      extra HP share for each player after the first (raid boss: per tier; dungeon mobs: the
 *                         controller's General-tab setting); 0 = none
 */
public record TierSummary(double healthMultiplier, double damageMultiplier, int timeSeconds, int runLevel,
                          double hpPerPlayer) {

    public static final StreamCodec<RegistryFriendlyByteBuf, TierSummary> STREAM_CODEC = StreamCodec.of(
        (buf, s) -> {
            buf.writeDouble(s.healthMultiplier());
            buf.writeDouble(s.damageMultiplier());
            buf.writeVarInt(s.timeSeconds());
            buf.writeVarInt(s.runLevel());
            buf.writeDouble(s.hpPerPlayer());
        },
        buf -> new TierSummary(buf.readDouble(), buf.readDouble(), buf.readVarInt(), buf.readVarInt(), buf.readDouble()));

    /** @param hpPerPlayer the dungeon controller's mob HP per extra player (a General-tab setting, not per tier) */
    public static TierSummary of(TierConfig config, double hpPerPlayer) {
        return new TierSummary(config.healthMultiplier(), config.damageMultiplier(), config.dungeonTimeSeconds(),
            config.effectiveRunLevel(), Math.max(0, hpPerPlayer));
    }

    public static TierSummary of(RaidTierConfig config) {
        return new TierSummary(config.healthMultiplier(), config.damageMultiplier(), config.raidTimeSeconds(),
            config.effectiveRunLevel(), config.hpScalePerPlayer());
    }

    /** This summary with the mob-health line hidden (and the per-player HP, which is part of it). */
    public TierSummary withoutHealth() {
        return new TierSummary(0, damageMultiplier, timeSeconds, runLevel, 0);
    }

    public boolean showsHealth() {
        return healthMultiplier > 0;
    }
}
