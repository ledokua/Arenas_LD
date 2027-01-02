package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidTierConfig;
import net.ledok.arenas_ld.util.RewardCommands;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * {@code /arenasld activity show|set|tier} (op level 2): reads and changes a controller's general
 * settings and its tiers from the console, so nobody has to {@code data modify block} a live
 * controller (a bad edit there can drop part of its saved State without a word).
 *
 * <p>Every field is typed and range-checked here, then goes through the controller's own setter
 * (tiers: {@code setTierConfig}, with the reward commands through {@link RewardCommands#sanitize}
 * as the admin screen's packet does), open screens are refreshed, and the change is logged with
 * the old and the new value. The field names below are an ops contract (MCP eden scripts them):
 * add fields, don't rename them. Times are in seconds, stored as ticks.
 */
public final class SettingsCommands {
    /** How a field's value is typed in and shown. */
    enum Kind { NUMBER, INTEGER, SECONDS, BOOL, LOOT_TABLE }

    /**
     * One general setting of one controller type.
     *
     * @param min,max inclusive range for numbers (seconds for {@link Kind#SECONDS})
     * @param set     applies the parsed value; false when the controller refused it
     */
    record GeneralField<C>(String name, Kind kind, double min, double max, Function<C, Object> get,
                           BiPredicate<C, Object> set) {
    }

    /** One field of a tier record ({@link TierConfig}, {@link RaidTierConfig}): {@code with} returns the changed tier. */
    record TierField<T>(String name, Kind kind, double min, double max, Function<T, Object> get,
                        BiFunction<T, Object, T> with) {
    }

    // As far as the setters go: they only refuse negatives, and the screens send any value (a weekly
    // raid cooldown is real). Ticks (seconds x 20) must still fit an int.
    private static final double MAX_SECONDS = Integer.MAX_VALUE / 20;
    private static final double MAX_MULTIPLIER = 1000.0;

    // ── field tables ─────────────────────────────────────────────────────────

    private static final List<GeneralField<DungeonControllerBlockEntity>> DUNGEON_FIELDS = List.of(
        seconds("cooldown_seconds", DungeonControllerBlockEntity::getCooldownTicks,
            (c, t) -> c.setCooldownTicks(t), 0),
        new GeneralField<>("close_timer_seconds", Kind.INTEGER, 1, MAX_SECONDS, c -> c.getCloseTimerSeconds(),
            (c, v) -> c.setCloseTimerSeconds((Integer) v)),
        seconds("respawn_seconds", DungeonControllerBlockEntity::getRespawnTimeTicks,
            (c, t) -> c.setRespawnTimeTicks(t), 0),
        seconds("death_penalty_seconds", DungeonControllerBlockEntity::getDeathTimePenaltyTicks,
            (c, t) -> c.setDeathTimePenaltyTicks(t), 0),
        new GeneralField<>("max_party_size", Kind.INTEGER, 1, 16, c -> c.getMaxPartySize(),
            (c, v) -> c.setMaxPartySize((Integer) v)),
        seconds("invite_expiry_seconds", DungeonControllerBlockEntity::getInviteExpiryTicks,
            (c, t) -> c.setInviteExpiryTicks(t), 0.05),
        seconds("disconnect_grace_seconds", DungeonControllerBlockEntity::getDisconnectGraceTicks,
            (c, t) -> c.setDisconnectGraceTicks(t), 0),
        seconds("lobby_offline_timeout_seconds", DungeonControllerBlockEntity::getLobbyOfflineTimeoutTicks,
            (c, t) -> c.setLobbyOfflineTimeoutTicks(t), 0),
        new GeneralField<>("hp_scale_per_player", Kind.NUMBER, 0, 100, c -> c.getHpScalePerPlayer(),
            (c, v) -> c.setHpScalePerPlayer((Double) v))
    );

    private static final List<GeneralField<RaidControllerBlockEntity>> RAID_FIELDS = List.of(
        seconds("cooldown_seconds", RaidControllerBlockEntity::getCooldownTicks,
            (c, t) -> c.setCooldownTicks(t), 0),
        new GeneralField<>("close_timer_seconds", Kind.INTEGER, 1, MAX_SECONDS, c -> c.getCloseTimerSeconds(),
            (c, v) -> c.setCloseTimerSeconds((Integer) v)),
        seconds("respawn_seconds", RaidControllerBlockEntity::getRespawnTimeTicks,
            (c, t) -> { c.setRespawnTimeTicks(t); return true; }, 0),
        seconds("death_penalty_seconds", RaidControllerBlockEntity::getDeathTimePenaltyTicks,
            (c, t) -> c.setDeathTimePenaltyTicks(t), 0),
        // The raid setter clamps to 1-20 instead of refusing: the range here makes a typo an error.
        new GeneralField<>("max_party_size", Kind.INTEGER, 1, 20, c -> c.getMaxPartySize(),
            (c, v) -> { c.setMaxPartySize((Integer) v); return true; }),
        seconds("invite_expiry_seconds", RaidControllerBlockEntity::getInviteExpiryTicks,
            (c, t) -> c.setInviteExpiryTicks(t), 0.05),
        seconds("disconnect_grace_seconds", RaidControllerBlockEntity::getDisconnectGraceTicks,
            (c, t) -> c.setDisconnectGraceTicks(t), 0),
        seconds("lobby_offline_timeout_seconds", RaidControllerBlockEntity::getLobbyOfflineTimeoutTicks,
            (c, t) -> c.setLobbyOfflineTimeoutTicks(t), 0)
    );

    private static final List<GeneralField<ArenaControllerBlockEntity>> ARENA_FIELDS = List.of(
        seconds("cooldown_seconds", ArenaControllerBlockEntity::getCooldownTicks,
            (c, t) -> c.setCooldownTicks(t), 0),
        new GeneralField<>("close_timer_seconds", Kind.INTEGER, 1, MAX_SECONDS, c -> c.getCloseTimerSeconds(),
            (c, v) -> c.setCloseTimerSeconds((Integer) v)),
        seconds("respawn_seconds", ArenaControllerBlockEntity::getRespawnTimeTicks,
            (c, t) -> { c.setRespawnTimeTicks(t); return true; }, 0),
        seconds("death_penalty_seconds", ArenaControllerBlockEntity::getDeathTimePenaltyTicks,
            (c, t) -> c.setDeathTimePenaltyTicks(t), 0),
        new GeneralField<>("max_party_size", Kind.INTEGER, 1, 20, c -> c.getMaxPartySize(),
            (c, v) -> { c.setMaxPartySize((Integer) v); return true; }),
        seconds("invite_expiry_seconds", ArenaControllerBlockEntity::getInviteExpiryTicks,
            (c, t) -> c.setInviteExpiryTicks(t), 0.05),
        seconds("disconnect_grace_seconds", ArenaControllerBlockEntity::getDisconnectGraceTicks,
            (c, t) -> c.setDisconnectGraceTicks(t), 0),
        seconds("lobby_offline_timeout_seconds", ArenaControllerBlockEntity::getLobbyOfflineTimeoutTicks,
            (c, t) -> c.setLobbyOfflineTimeoutTicks(t), 0),
        new GeneralField<>("hp_scale_per_player", Kind.NUMBER, 0, 100, c -> c.getHpScalePerPlayer(),
            (c, v) -> c.setHpScalePerPlayer((Double) v)),
        new GeneralField<>("hp_scale_per_wave", Kind.NUMBER, 0, 100, c -> c.getHpScalePerWave(),
            (c, v) -> c.setHpScalePerWave((Double) v)),
        // -1 = endless, as in the admin screen.
        new GeneralField<>("max_wave", Kind.INTEGER, -1, 100_000, c -> c.getMaxWave(),
            (c, v) -> { c.setMaxWave((Integer) v); return true; }),
        // The arena's reward curve (its stand-in for tiers): base × Σ wave^exp.
        new GeneralField<>("reward_currency_base", Kind.NUMBER, 0, 1_000_000, c -> c.getRewardCurrencyBase(),
            (c, v) -> { c.setRewardCurve((Double) v, c.getRewardCurrencyExp(), c.getRewardXpBase(), c.getRewardXpExp()); return true; }),
        new GeneralField<>("reward_currency_exp", Kind.NUMBER, 0, 10, c -> c.getRewardCurrencyExp(),
            (c, v) -> { c.setRewardCurve(c.getRewardCurrencyBase(), (Double) v, c.getRewardXpBase(), c.getRewardXpExp()); return true; }),
        new GeneralField<>("reward_xp_base", Kind.NUMBER, 0, 1_000_000, c -> c.getRewardXpBase(),
            (c, v) -> { c.setRewardCurve(c.getRewardCurrencyBase(), c.getRewardCurrencyExp(), (Double) v, c.getRewardXpExp()); return true; }),
        new GeneralField<>("reward_xp_exp", Kind.NUMBER, 0, 10, c -> c.getRewardXpExp(),
            (c, v) -> { c.setRewardCurve(c.getRewardCurrencyBase(), c.getRewardCurrencyExp(), c.getRewardXpBase(), (Double) v); return true; })
    );

    private static final List<TierField<TierConfig>> DUNGEON_TIER_FIELDS = List.of(
        new TierField<>("enabled", Kind.BOOL, 0, 0, TierConfig::enabled, (t, v) -> new TierConfig(t.healthMultiplier(),
            t.damageMultiplier(), t.perPlayerLootTable(), t.dungeonTimeSeconds(), (Boolean) v, t.rewardCurrency(),
            t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("health_multiplier", Kind.NUMBER, 0.01, MAX_MULTIPLIER, TierConfig::healthMultiplier, (t, v) ->
            new TierConfig((Double) v, t.damageMultiplier(), t.perPlayerLootTable(), t.dungeonTimeSeconds(), t.enabled(),
                t.rewardCurrency(), t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("damage_multiplier", Kind.NUMBER, 0.01, MAX_MULTIPLIER, TierConfig::damageMultiplier, (t, v) ->
            new TierConfig(t.healthMultiplier(), (Double) v, t.perPlayerLootTable(), t.dungeonTimeSeconds(), t.enabled(),
                t.rewardCurrency(), t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("loot_table", Kind.LOOT_TABLE, 0, 0, TierConfig::perPlayerLootTable, (t, v) ->
            new TierConfig(t.healthMultiplier(), t.damageMultiplier(), (String) v, t.dungeonTimeSeconds(), t.enabled(),
                t.rewardCurrency(), t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("time_seconds", Kind.INTEGER, 1, MAX_SECONDS, TierConfig::dungeonTimeSeconds, (t, v) ->
            new TierConfig(t.healthMultiplier(), t.damageMultiplier(), t.perPlayerLootTable(), (Integer) v, t.enabled(),
                t.rewardCurrency(), t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("reward_currency", Kind.INTEGER, 0, Integer.MAX_VALUE, TierConfig::rewardCurrency, (t, v) ->
            new TierConfig(t.healthMultiplier(), t.damageMultiplier(), t.perPlayerLootTable(), t.dungeonTimeSeconds(),
                t.enabled(), ((Integer) v).longValue(), t.skillExperiencePerWin(), t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("skill_xp", Kind.INTEGER, 0, Integer.MAX_VALUE, TierConfig::skillExperiencePerWin, (t, v) ->
            new TierConfig(t.healthMultiplier(), t.damageMultiplier(), t.perPlayerLootTable(), t.dungeonTimeSeconds(),
                t.enabled(), t.rewardCurrency(), (Integer) v, t.rewardCommands(), t.allowBlockBreaking(), t.runLevel())),
        new TierField<>("block_breaking", Kind.BOOL, 0, 0, TierConfig::allowBlockBreaking,
            (t, v) -> t.withAllowBlockBreaking((Boolean) v)),
        // 4.47.0: -1 = read the level from the loot table id (level_N), as before.
        new TierField<>("run_level", Kind.INTEGER, -1, TierConfig.MAX_RUN_LEVEL, TierConfig::runLevel,
            (t, v) -> t.withRunLevel((Integer) v))
    );

    private static final List<TierField<RaidTierConfig>> RAID_TIER_FIELDS = List.of(
        new TierField<>("enabled", Kind.BOOL, 0, 0, RaidTierConfig::enabled, (t, v) -> raidTier(t, b -> b.enabled = (Boolean) v)),
        new TierField<>("health_multiplier", Kind.NUMBER, 0.01, MAX_MULTIPLIER, RaidTierConfig::healthMultiplier,
            (t, v) -> raidTier(t, b -> b.health = (Double) v)),
        new TierField<>("damage_multiplier", Kind.NUMBER, 0.01, MAX_MULTIPLIER, RaidTierConfig::damageMultiplier,
            (t, v) -> raidTier(t, b -> b.damage = (Double) v)),
        new TierField<>("loot_table", Kind.LOOT_TABLE, 0, 0, RaidTierConfig::perPlayerLootTable,
            (t, v) -> raidTier(t, b -> b.loot = (String) v)),
        new TierField<>("time_seconds", Kind.INTEGER, 1, MAX_SECONDS, RaidTierConfig::raidTimeSeconds,
            (t, v) -> raidTier(t, b -> b.time = (Integer) v)),
        new TierField<>("reward_currency", Kind.INTEGER, 0, Integer.MAX_VALUE, RaidTierConfig::rewardCurrency,
            (t, v) -> raidTier(t, b -> b.currency = ((Integer) v).longValue())),
        new TierField<>("skill_xp", Kind.INTEGER, 0, Integer.MAX_VALUE, RaidTierConfig::skillExperiencePerWin,
            (t, v) -> raidTier(t, b -> b.xp = (Integer) v)),
        new TierField<>("regen_per_player", Kind.NUMBER, 0, 10_000, RaidTierConfig::regenerationPerPlayer,
            (t, v) -> raidTier(t, b -> b.regen = (Double) v)),
        new TierField<>("hp_scale_per_player", Kind.NUMBER, 0, 100, RaidTierConfig::hpScalePerPlayer,
            (t, v) -> raidTier(t, b -> b.hpScale = (Double) v)),
        new TierField<>("block_breaking", Kind.BOOL, 0, 0, RaidTierConfig::allowBlockBreaking,
            (t, v) -> t.withAllowBlockBreaking((Boolean) v)),
        new TierField<>("run_level", Kind.INTEGER, -1, TierConfig.MAX_RUN_LEVEL, RaidTierConfig::runLevel,
            (t, v) -> t.withRunLevel((Integer) v))
    );

    /** A seconds field over a controller's tick value; {@code minSeconds} keeps the setter's own lower bound. */
    private static <C> GeneralField<C> seconds(String name, Function<C, Integer> ticks, BiPredicate<C, Integer> setTicks,
                                               double minSeconds) {
        return new GeneralField<>(name, Kind.SECONDS, minSeconds, MAX_SECONDS, c -> ticks.apply(c) / 20.0,
            (c, v) -> setTicks.test(c, (int) Math.round((Double) v * 20.0)));
    }

    /** RaidTierConfig has twelve components; a mutable copy keeps each field's lambda to one assignment. */
    private static final class RaidTierBuilder {
        double health, damage, regen, hpScale;
        String loot;
        int time, xp;
        boolean enabled;
        long currency;
    }

    private static RaidTierConfig raidTier(RaidTierConfig t, java.util.function.Consumer<RaidTierBuilder> change) {
        RaidTierBuilder b = new RaidTierBuilder();
        b.health = t.healthMultiplier();
        b.damage = t.damageMultiplier();
        b.loot = t.perPlayerLootTable();
        b.time = t.raidTimeSeconds();
        b.enabled = t.enabled();
        b.currency = t.rewardCurrency();
        b.xp = t.skillExperiencePerWin();
        b.regen = t.regenerationPerPlayer();
        b.hpScale = t.hpScalePerPlayer();
        change.accept(b);
        return new RaidTierConfig(b.health, b.damage, b.loot, b.time, b.enabled, b.currency, b.xp, b.regen, b.hpScale,
            t.rewardCommands(), t.allowBlockBreaking(), t.runLevel());
    }

    private SettingsCommands() {
    }

    // ── command tree ─────────────────────────────────────────────────────────

    private static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private static final SuggestionProvider<CommandSourceStack> TIERS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId), builder);

    /** Field names for the activity's type, read from the index: suggestions never load a chunk. */
    private static SuggestionProvider<CommandSourceStack> fieldNames(boolean tier) {
        return (ctx, builder) -> {
            ArenasApi.ActivityType type = typeOf(ctx);
            return SharedSuggestionProvider.suggest(type == null ? List.of() : fieldNames(type, tier), builder);
        };
    }

    private static final SuggestionProvider<CommandSourceStack> VALUES = (ctx, builder) -> {
        ArenasApi.ActivityType type = typeOf(ctx);
        String field = StringArgumentType.getString(ctx, "field");
        boolean tier = ctx.getNodes().stream().anyMatch(n -> n.getNode().getName().equals("tier"));
        Kind kind = type == null ? null : kindOf(type, tier, field);
        if (kind == Kind.BOOL) {
            return SharedSuggestionProvider.suggest(List.of("true", "false"), builder);
        }
        if (kind == Kind.LOOT_TABLE) {
            List<String> ids = new ArrayList<>(List.of("none"));
            ids.addAll(lootTableIds(ctx.getSource().getServer()));
            return SharedSuggestionProvider.suggest(ids, builder);
        }
        return builder.buildFuture();
    };

    private static @Nullable ArenasApi.ActivityType typeOf(CommandContext<CommandSourceStack> ctx) {
        try {
            ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
            return ArenasApi.activity(ctx.getSource().getServer(), id).map(ArenasApi.Activity::type).orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static RequiredArgumentBuilder<CommandSourceStack, ResourceLocation> idArgument() {
        return argument("id", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS);
    }

    /** {@code show <id> [tier]}. */
    public static LiteralArgumentBuilder<CommandSourceStack> showNode() {
        return literal("show")
            .then(idArgument()
                .executes(ctx -> show(ctx, null))
                .then(argument("tier", StringArgumentType.word()).suggests(TIERS)
                    .executes(ctx -> show(ctx, StringArgumentType.getString(ctx, "tier")))));
    }

    /** {@code set <id> <field> <value>}. */
    public static LiteralArgumentBuilder<CommandSourceStack> setNode() {
        return literal("set")
            .then(idArgument()
                .then(argument("field", StringArgumentType.word()).suggests(fieldNames(false))
                    .then(argument("value", StringArgumentType.greedyString()).suggests(VALUES)
                        .executes(ctx -> report(ctx, setGeneral(ctx.getSource().getServer(),
                            ResourceLocationArgument.getId(ctx, "id"), StringArgumentType.getString(ctx, "field"),
                            StringArgumentType.getString(ctx, "value"), ctx.getSource().getTextName()))))));
    }

    /** {@code tier <id> <tier> <field> <value>}. */
    public static LiteralArgumentBuilder<CommandSourceStack> tierNode() {
        return literal("tier")
            .then(idArgument()
                .then(argument("tier", StringArgumentType.word()).suggests(TIERS)
                    .then(argument("field", StringArgumentType.word()).suggests(fieldNames(true))
                        .then(argument("value", StringArgumentType.greedyString()).suggests(VALUES)
                            .executes(ctx -> report(ctx, setTier(ctx.getSource().getServer(),
                                ResourceLocationArgument.getId(ctx, "id"), StringArgumentType.getString(ctx, "tier"),
                                StringArgumentType.getString(ctx, "field"), StringArgumentType.getString(ctx, "value"),
                                ctx.getSource().getTextName())))))));
    }

    /**
     * {@code settings <id> level <tier> <n|default>} (hung under {@code activity settings <id>}): the tier's explicit run
     * level, the same value as the {@code run_level} tier field. {@code default} goes back to reading {@code level_N}
     * from the loot table id, so a renamed or split table can no longer move the rental cap without the admin noticing.
     */
    public static LiteralArgumentBuilder<CommandSourceStack> runLevelNode() {
        return literal("level")
            .then(argument("tier", StringArgumentType.word()).suggests(TIERS)
                .then(literal("default").executes(ctx -> setRunLevel(ctx, -1)))
                .then(argument("level", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, TierConfig.MAX_RUN_LEVEL))
                    .executes(ctx -> setRunLevel(ctx,
                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "level")))));
    }

    private static int setRunLevel(CommandContext<CommandSourceStack> ctx, int level) {
        return report(ctx, setTier(ctx.getSource().getServer(), ResourceLocationArgument.getId(ctx, "id"),
            StringArgumentType.getString(ctx, "tier"), "run_level", String.valueOf(level), ctx.getSource().getTextName()));
    }

    // ── one keyed table: settings <id> set|get|keys ──────────────────────────

    /*
     * Every knob of a controller under one flat key, so MCP eden (and anyone scripting) needs one
     * command shape instead of four: the general fields as they are ("cooldown_seconds"), the run
     * settings ("rental", "loot_rolls", "tier_health") and the tier fields as "<tier>.<field>"
     * ("hard.reward_currency", "easy.reward_commands"). The keys only route to the typed setters
     * above, so a value gets the same checks and the same refusal text as set/tier/the screens.
     * Keys are an ops contract like the field names: add keys, don't rename them.
     */

    /** Run-settings keys (dungeon and raid only; they live in {@link net.ledok.arenas_ld.util.RunSettings}). */
    static final String KEY_RENTAL = "rental";
    static final String KEY_LOOT_ROLLS = "loot_rolls";
    static final String KEY_TIER_HEALTH = "tier_health";
    private static final List<String> RUN_KEYS = List.of(KEY_RENTAL, KEY_LOOT_ROLLS, KEY_TIER_HEALTH);

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();

    /** Every key of the activity's type, in {@code keys} order: general, run settings, then each tier's fields. */
    public static List<String> keys(ArenasApi.ActivityType type) {
        List<String> out = new ArrayList<>(fieldNames(type, false));
        if (type == ArenasApi.ActivityType.ARENA) {
            return out;
        }
        out.addAll(RUN_KEYS);
        List<String> tierFields = new ArrayList<>(fieldNames(type, true));
        tierFields.add(REWARD_COMMANDS);
        for (DifficultyTier tier : DifficultyTier.values()) {
            String tierId = ActivityHost.difficultyId(tier);
            tierFields.forEach(f -> out.add(tierId + "." + f));
        }
        return out;
    }

    /** {@code set <key> <value>}, {@code get <key>} and {@code keys}, hung under {@code activity settings <id>}. */
    public static List<LiteralArgumentBuilder<CommandSourceStack>> keyedNodes() {
        SuggestionProvider<CommandSourceStack> keyNames = (ctx, builder) -> {
            ArenasApi.ActivityType type = typeOf(ctx);
            return SharedSuggestionProvider.suggest(type == null ? List.of() : keys(type), builder);
        };
        // A key's value suggestions: the typed field's, plus the run settings' choices.
        SuggestionProvider<CommandSourceStack> keyValues = (ctx, builder) -> {
            String key = StringArgumentType.getString(ctx, "key");
            ArenasApi.ActivityType type = typeOf(ctx);
            if (type == null) {
                return builder.buildFuture();
            }
            List<String> choices = switch (key) {
                case KEY_RENTAL -> List.of(net.ledok.arenas_ld.util.RunSettings.OPTIONAL,
                    net.ledok.arenas_ld.util.RunSettings.REQUIRED);
                case KEY_LOOT_ROLLS -> List.of("default");
                case KEY_TIER_HEALTH -> List.of("show", "hide");
                default -> {
                    int dot = key.indexOf('.');
                    if (dot > 0 && key.substring(dot + 1).equals(REWARD_COMMANDS)) {
                        yield List.of("[]");
                    }
                    Kind kind = dot > 0 ? kindOf(type, true, key.substring(dot + 1)) : kindOf(type, false, key);
                    if (kind == Kind.BOOL) {
                        yield List.of("true", "false");
                    }
                    if (kind == Kind.LOOT_TABLE) {
                        List<String> ids = new ArrayList<>(List.of("none"));
                        ids.addAll(lootTableIds(ctx.getSource().getServer()));
                        yield ids;
                    }
                    yield List.of();
                }
            };
            return SharedSuggestionProvider.suggest(choices, builder);
        };
        return List.of(
            literal("set")
                .then(argument("key", StringArgumentType.word()).suggests(keyNames)
                    .then(argument("value", StringArgumentType.greedyString()).suggests(keyValues)
                        .executes(ctx -> report(ctx, setKey(ctx.getSource().getServer(),
                            ResourceLocationArgument.getId(ctx, "id"), StringArgumentType.getString(ctx, "key"),
                            StringArgumentType.getString(ctx, "value"), ctx.getSource().getTextName()))))),
            literal("get")
                .then(argument("key", StringArgumentType.word()).suggests(keyNames)
                    .executes(ctx -> showKeys(ctx, StringArgumentType.getString(ctx, "key")))),
            literal("keys").executes(ctx -> showKeys(ctx, null)));
    }

    /**
     * Sets one key of the activity's controller (see {@link #keys}). Refused, with the same reason as
     * {@code set}/{@code tier}, for an unknown id, key or tier, a value out of range, or a run-settings
     * key on an arena. Logged and broadcast like every other settings change.
     */
    public static Result setKey(MinecraftServer server, ResourceLocation id, String key, String raw, String actor) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
        }
        String name = key.trim().toLowerCase(Locale.ROOT);
        int dot = name.indexOf('.');
        if (dot > 0) {
            String tierName = name.substring(0, dot);
            String field = name.substring(dot + 1);
            if (field.equals(REWARD_COMMANDS)) {
                DifficultyTier tier = parseTier(tierName);
                if (tier == null) {
                    return Result.refused(Component.translatable("message.arenas_ld.admin.settings.unknown_tier", tierName,
                        java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId)
                            .collect(Collectors.joining(", "))));
                }
                List<String> commands = parseCommandList(raw);
                if (commands == null) {
                    return Result.refused(Component.translatable("message.arenas_ld.admin.settings.bad_command_list",
                        raw.trim()));
                }
                return setTierRewardCommands(server, id, tier, commands, actor);
            }
            return setTier(server, id, tierName, field, raw, actor);
        }
        if (RUN_KEYS.contains(name)) {
            return setRunKey(server, host, name, raw, actor);
        }
        if (!fieldNames(host.activityType(), false).contains(name)) {
            return Result.refused(Component.translatable("message.arenas_ld.admin.settings.unknown_key", name,
                id.toString()));
        }
        return setGeneral(server, id, name, raw, actor);
    }

    /** The current value of one key as {@code keys} prints it; empty for an unknown id or key. */
    public static java.util.Optional<String> getKey(MinecraftServer server, ResourceLocation id, String key) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        return host == null ? java.util.Optional.empty()
            : java.util.Optional.ofNullable(keyedValues(host).get(key.trim().toLowerCase(Locale.ROOT)));
    }

    /** Every key's current value, in {@link #keys} order; reward commands as a JSON array. */
    static Map<String, String> keyedValues(ActivityHost host) {
        Map<String, String> out = new LinkedHashMap<>();
        ArenasApi.ActivityType type = host.activityType();
        Map<String, Object> general = generalValues(host);
        for (String name : fieldNames(type, false)) {
            out.put(name, format(kindOf(type, false, name), general.get(name)));
        }
        if (host instanceof net.ledok.arenas_ld.util.RunSettings.Holder holder) {
            var settings = holder.getRunSettings();
            out.put(KEY_RENTAL, settings.rentalMode());
            out.put(KEY_LOOT_ROLLS, settings.hasOwnLootRolls() ? number(settings.baseLootRolls()) : "default");
            out.put(KEY_TIER_HEALTH, settings.showTierHealth() ? "show" : "hide");
        }
        if (type != ArenasApi.ActivityType.ARENA) {
            for (DifficultyTier tier : DifficultyTier.values()) {
                String tierId = ActivityHost.difficultyId(tier);
                tierValues(host, tier).forEach((name, value) ->
                    out.put(tierId + "." + name, format(kindOf(type, true, name), value)));
                out.put(tierId + "." + REWARD_COMMANDS, GSON.toJson(tierRewardCommands(host, tier)));
            }
        }
        return out;
    }

    private static Result setRunKey(MinecraftServer server, ActivityHost host, String key, String raw, String actor) {
        if (!(host instanceof net.ledok.arenas_ld.util.RunSettings.Holder holder)) {
            return Result.refused(Component.translatable("message.arenas_ld.admin.run_settings_not_supported",
                String.valueOf(host.activityId())));
        }
        var old = holder.getRunSettings();
        String text = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        net.ledok.arenas_ld.util.RunSettings next;
        String before;
        String after;
        try {
            switch (key) {
                case KEY_RENTAL -> {
                    if (!text.equals(net.ledok.arenas_ld.util.RunSettings.OPTIONAL)
                        && !text.equals(net.ledok.arenas_ld.util.RunSettings.REQUIRED)) {
                        return Result.refused(Component.translatable("message.arenas_ld.admin.settings.bad_choice", text,
                            net.ledok.arenas_ld.util.RunSettings.OPTIONAL + ", " + net.ledok.arenas_ld.util.RunSettings.REQUIRED));
                    }
                    next = old.withRentalMode(text);
                    before = old.rentalMode();
                    after = next.rentalMode();
                }
                case KEY_LOOT_ROLLS -> {
                    double rolls = text.equals("default") ? -1
                        : (Double) parse(server, Kind.NUMBER, 0, net.ledok.arenas_ld.util.RunSettings.MAX_ROLLS, text, false);
                    next = old.withBaseLootRolls(rolls);
                    before = old.hasOwnLootRolls() ? number(old.baseLootRolls()) : "default";
                    after = next.hasOwnLootRolls() ? number(next.baseLootRolls()) : "default";
                }
                case KEY_TIER_HEALTH -> {
                    // show/hide as the older settings command spells it; true/false/on/off as every other switch.
                    boolean show = switch (text) {
                        case "show" -> true;
                        case "hide" -> false;
                        default -> (Boolean) parse(server, Kind.BOOL, 0, 0, text, false);
                    };
                    next = old.withShowTierHealth(show);
                    before = old.showTierHealth() ? "show" : "hide";
                    after = show ? "show" : "hide";
                }
                default -> throw new IllegalStateException(key);
            }
        } catch (BadValue e) {
            return Result.refused(e.reason);
        }
        // applyRunSettings records the change in the admin log (the before/after snapshot) and the server log.
        Component refusal = ActivityAdmin.applyRunSettings(host, next, actor);
        if (refusal != null) {
            return Result.refused(refusal);
        }
        return new Result(null, Component.translatable("message.arenas_ld.admin.settings.set",
            String.valueOf(host.activityId()), key, before, after));
    }

    /** A JSON array of strings ({@code []} clears); null when it is not one. */
    private static @Nullable List<String> parseCommandList(String raw) {
        try {
            com.google.gson.JsonElement json = com.google.gson.JsonParser.parseString(raw == null ? "" : raw.trim());
            if (!json.isJsonArray()) {
                return null;
            }
            List<String> out = new ArrayList<>();
            for (com.google.gson.JsonElement element : json.getAsJsonArray()) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    return null;
                }
                out.add(element.getAsString());
            }
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@code keys} (every key = value) or {@code get <key>} (one line). */
    private static int showKeys(CommandContext<CommandSourceStack> ctx, @Nullable String key) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        Map<String, String> values = keyedValues(host);
        if (key != null) {
            String value = values.get(key.trim().toLowerCase(Locale.ROOT));
            if (value == null) {
                source.sendFailure(Component.translatable("message.arenas_ld.admin.settings.unknown_key", key.trim(),
                    id.toString()));
                return 0;
            }
            source.sendSuccess(() -> line(key.trim().toLowerCase(Locale.ROOT), value), false);
            return 1;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.settings.keys_header", id.toString(),
            values.size()).withStyle(ChatFormatting.GOLD), false);
        values.forEach((name, value) -> source.sendSuccess(() -> line(name, value), false));
        return values.size();
    }

    private static int report(CommandContext<CommandSourceStack> ctx, Result result) {
        if (result.refusal() != null) {
            ctx.getSource().sendFailure(result.refusal());
            return 0;
        }
        // Broadcast to ops (as /data does): a live tuning change shows up in the other admins' chat and the log.
        ctx.getSource().sendSuccess(result::message, true);
        return 1;
    }

    // ── the API the commands (and gametests) use ─────────────────────────────

    /** A change's outcome: {@code refusal} is null when it was applied, then {@code message} says what changed. */
    public record Result(@Nullable Component refusal, Component message) {
        static Result refused(Component reason) {
            return new Result(reason, Component.empty());
        }
    }

    /** The general field names of one controller type, in the order {@code show} lists them. */
    public static List<String> fieldNames(ArenasApi.ActivityType type, boolean tier) {
        return switch (type) {
            case DUNGEON -> (tier ? DUNGEON_TIER_FIELDS.stream().map(TierField::name)
                : DUNGEON_FIELDS.stream().map(GeneralField::name)).toList();
            case RAID -> (tier ? RAID_TIER_FIELDS.stream().map(TierField::name)
                : RAID_FIELDS.stream().map(GeneralField::name)).toList();
            case ARENA -> tier ? List.of() : ARENA_FIELDS.stream().map(GeneralField::name).toList();
        };
    }

    static @Nullable Kind kindOf(ArenasApi.ActivityType type, boolean tier, String field) {
        List<?> fields = switch (type) {
            case DUNGEON -> tier ? DUNGEON_TIER_FIELDS : DUNGEON_FIELDS;
            case RAID -> tier ? RAID_TIER_FIELDS : RAID_FIELDS;
            case ARENA -> tier ? List.of() : ARENA_FIELDS;
        };
        for (Object f : fields) {
            if (f instanceof GeneralField<?> g && g.name().equals(field)) return g.kind();
            if (f instanceof TierField<?> t && t.name().equals(field)) return t.kind();
        }
        return null;
    }

    /** Sets one general setting of the activity's controller (may load its chunk, like every admin call). */
    public static Result setGeneral(MinecraftServer server, ResourceLocation id, String field, String raw, String actor) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
        }
        return switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> applyGeneral(server, host, c, DUNGEON_FIELDS, field, raw, actor);
            case RaidControllerBlockEntity c -> applyGeneral(server, host, c, RAID_FIELDS, field, raw, actor);
            case ArenaControllerBlockEntity c -> applyGeneral(server, host, c, ARENA_FIELDS, field, raw, actor);
            default -> Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
        };
    }

    /** Sets one field of one tier of a dungeon or raid controller; arenas have no tiers. */
    public static Result setTier(MinecraftServer server, ResourceLocation id, String tierName, String field, String raw,
                                 String actor) {
        return setTier(server, id, tierName, field, raw, actor, false);
    }

    /**
     * {@code keepMissingLoot}: a loot table id that isn't loaded is stored as it is instead of refused,
     * as the admin screen does. Presets, tier copies and restores copy values a controller already held;
     * one stale table (which {@code activity check} reports) must not block the whole copy.
     */
    static Result setTier(MinecraftServer server, ResourceLocation id, String tierName, String field, String raw,
                          String actor, boolean keepMissingLoot) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
        }
        DifficultyTier tier = parseTier(tierName);
        if (tier == null) {
            return Result.refused(Component.translatable("message.arenas_ld.admin.settings.unknown_tier", tierName,
                java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId).collect(Collectors.joining(", "))));
        }
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                TierConfig old = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                return applyTier(server, host, tier, old, DUNGEON_TIER_FIELDS, field, raw, actor, keepMissingLoot,
                    next -> c.setTierConfig(tier, next.withRewardCommands(RewardCommands.sanitize(next.rewardCommands()))));
            }
            case RaidControllerBlockEntity c -> {
                RaidTierConfig old = c.getTierConfig(tier);
                return applyTier(server, host, tier, old, RAID_TIER_FIELDS, field, raw, actor, keepMissingLoot,
                    next -> c.setTierConfig(tier, next.withRewardCommands(RewardCommands.sanitize(next.rewardCommands()))));
            }
            case ArenaControllerBlockEntity ignored -> {
                return Result.refused(Component.translatable("message.arenas_ld.admin.settings.no_tiers", id.toString()));
            }
            default -> {
                return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            }
        }
    }

    /**
     * Replaces one tier's reward commands (run through {@link RewardCommands#sanitize}, as the admin
     * screen's packet does). There is no typed field for them: a preset import or tier copy sets them.
     */
    public static Result setTierRewardCommands(MinecraftServer server, ResourceLocation id, DifficultyTier tier,
                                               List<String> commands, String actor) {
        ActivityHost host = ActivityRegistry.resolve(server, id);
        if (host == null) {
            return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
        }
        List<String> clean = RewardCommands.sanitize(commands);
        List<String> old;
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                TierConfig config = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                old = config.rewardCommands();
                c.setTierConfig(tier, config.withRewardCommands(clean));
            }
            case RaidControllerBlockEntity c -> {
                RaidTierConfig config = c.getTierConfig(tier);
                old = config.rewardCommands();
                c.setTierConfig(tier, config.withRewardCommands(clean));
            }
            case ArenaControllerBlockEntity ignored -> {
                return Result.refused(Component.translatable("message.arenas_ld.admin.settings.no_tiers", id.toString()));
            }
            default -> {
                return Result.refused(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            }
        }
        host.syncViewers();
        String tierId = ActivityHost.difficultyId(tier);
        logChange(server, host, actor, tierId, REWARD_COMMANDS, String.join(" | ", old), String.join(" | ", clean));
        return new Result(null, Component.translatable("message.arenas_ld.admin.settings.tier_set",
            String.valueOf(host.activityId()), tierId, REWARD_COMMANDS, old.size(), clean.size()));
    }

    // ── reads for presets (SettingsPreset) ───────────────────────────────────

    /** The name a preset file uses for a tier's reward commands (not a {@code tier} command field). */
    static final String REWARD_COMMANDS = "reward_commands";

    /** The controller's general values by field name, in table order (seconds as seconds); empty for an unknown block. */
    static Map<String, Object> generalValues(ActivityHost host) {
        Map<String, Object> out = new LinkedHashMap<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> DUNGEON_FIELDS.forEach(f -> out.put(f.name(), f.get().apply(c)));
            case RaidControllerBlockEntity c -> RAID_FIELDS.forEach(f -> out.put(f.name(), f.get().apply(c)));
            case ArenaControllerBlockEntity c -> ARENA_FIELDS.forEach(f -> out.put(f.name(), f.get().apply(c)));
            default -> {
            }
        }
        return out;
    }

    /** One tier's typed values by field name (reward commands not included); empty for an arena. */
    static Map<String, Object> tierValues(ActivityHost host, DifficultyTier tier) {
        Map<String, Object> out = new LinkedHashMap<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                TierConfig config = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                DUNGEON_TIER_FIELDS.forEach(f -> out.put(f.name(), f.get().apply(config)));
            }
            case RaidControllerBlockEntity c -> {
                RaidTierConfig config = c.getTierConfig(tier);
                RAID_TIER_FIELDS.forEach(f -> out.put(f.name(), f.get().apply(config)));
            }
            default -> {
            }
        }
        return out;
    }

    /** One tier's reward commands; empty for an arena. */
    static List<String> tierRewardCommands(ActivityHost host, DifficultyTier tier) {
        return switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier))
                .rewardCommands();
            case RaidControllerBlockEntity c -> c.getTierConfig(tier).rewardCommands();
            default -> List.of();
        };
    }

    /** Server thread only: {@link #restoring(java.util.function.Supplier)} is running. */
    private static boolean restoring;

    /**
     * Runs {@code action} (planning or applying a snapshot restore) with 0 allowed where a typed value starts higher.
     * The admin screens can save a multiplier of 0 or a raid without a time limit, and such a value must not stop the
     * restore of everything else. Typed commands and preset imports keep refusing it: there it is a typo.
     */
    public static <T> T restoring(java.util.function.Supplier<T> action) {
        restoring = true;
        try {
            return action.get();
        } finally {
            restoring = false;
        }
    }

    /** Range-checks {@code raw} for a field exactly as {@code set}/{@code tier} would, without changing anything. */
    static Object parseField(MinecraftServer server, ArenasApi.ActivityType type, boolean tier, String name, String raw,
                             boolean keepMissingLoot) throws BadValue {
        List<?> fields = switch (type) {
            case DUNGEON -> tier ? DUNGEON_TIER_FIELDS : DUNGEON_FIELDS;
            case RAID -> tier ? RAID_TIER_FIELDS : RAID_FIELDS;
            case ARENA -> tier ? List.of() : ARENA_FIELDS;
        };
        for (Object f : fields) {
            if (f instanceof GeneralField<?> g && g.name().equals(name)) {
                return parse(server, g.kind(), g.min(), g.max(), raw, keepMissingLoot);
            }
            if (f instanceof TierField<?> t && t.name().equals(name)) {
                return parse(server, t.kind(), t.min(), t.max(), raw, keepMissingLoot);
            }
        }
        throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.unknown_field", name,
            String.join(", ", fieldNames(type, tier))));
    }

    private static <C> Result applyGeneral(MinecraftServer server, ActivityHost host, C controller,
                                           List<GeneralField<C>> fields, String name, String raw, String actor) {
        GeneralField<C> field = fields.stream().filter(f -> f.name().equals(name)).findFirst().orElse(null);
        if (field == null) {
            return unknownField(name, fields.stream().map(GeneralField::name).toList());
        }
        Object value;
        try {
            value = parse(server, field.kind(), field.min(), field.max(), raw, false);
        } catch (BadValue e) {
            return Result.refused(e.reason);
        }
        Object old = field.get().apply(controller);
        if (!field.set().test(controller, value)) {
            return Result.refused(Component.translatable("message.arenas_ld.admin.settings.refused", name, raw.trim()));
        }
        host.syncViewers();
        Object now = field.get().apply(controller);
        logChange(server, host, actor, null, name, format(field.kind(), old), format(field.kind(), now));
        return new Result(null, Component.translatable("message.arenas_ld.admin.settings.set",
            String.valueOf(host.activityId()), name, format(field.kind(), old), format(field.kind(), now)));
    }

    private static <T> Result applyTier(MinecraftServer server, ActivityHost host, DifficultyTier tier, T old,
                                        List<TierField<T>> fields, String name, String raw, String actor,
                                        boolean keepMissingLoot, java.util.function.Consumer<T> store) {
        TierField<T> field = fields.stream().filter(f -> f.name().equals(name)).findFirst().orElse(null);
        if (field == null) {
            return unknownField(name, fields.stream().map(TierField::name).toList());
        }
        Object value;
        try {
            value = parse(server, field.kind(), field.min(), field.max(), raw, keepMissingLoot);
        } catch (BadValue e) {
            return Result.refused(e.reason);
        }
        T next = field.with().apply(old, value);
        store.accept(next);
        host.syncViewers();
        String tierId = ActivityHost.difficultyId(tier);
        String before = format(field.kind(), field.get().apply(old));
        String after = format(field.kind(), field.get().apply(next));
        logChange(server, host, actor, tierId, name, before, after);
        return new Result(null, Component.translatable("message.arenas_ld.admin.settings.tier_set",
            String.valueOf(host.activityId()), tierId, name, before, after));
    }

    /**
     * Every settings change made here is logged with its old and new value: to the server log and
     * to the persistent admin change log ({@code /arenasld activity log}).
     */
    private static void logChange(MinecraftServer server, ActivityHost host, String actor, @Nullable String tier,
                                  String field, String old, String now) {
        ResourceLocation id = host.activityId();
        ArenasLdMod.LOGGER.info("{} set {} of {}{}: {} -> {}", actor, field, id, tier == null ? "" : " (tier " + tier + ")",
            old, now);
        AdminLog.change(server, actor, id, host.asBlockEntity(), tier == null ? field : "tier " + tier + "." + field,
            old, now);
    }

    private static Result unknownField(String name, List<String> known) {
        return Result.refused(Component.translatable("message.arenas_ld.admin.settings.unknown_field", name,
            String.join(", ", known)));
    }

    static @Nullable DifficultyTier parseTier(String raw) {
        String name = raw.trim().toUpperCase(Locale.ROOT);
        // Raids call the top tier "legendary" in places; it is the same NIGHTMARE slot.
        if (name.equals("LEGENDARY")) {
            return DifficultyTier.NIGHTMARE;
        }
        for (DifficultyTier tier : DifficultyTier.values()) {
            if (tier.name().equals(name)) return tier;
        }
        return null;
    }

    // ── values ───────────────────────────────────────────────────────────────

    static final class BadValue extends Exception {
        final Component reason;

        BadValue(Component reason) {
            super(null, null, false, false);
            this.reason = reason;
        }
    }

    static Object parse(MinecraftServer server, Kind kind, double min, double max, String raw, boolean keepMissingLoot)
        throws BadValue {
        if (restoring) {
            min = Math.min(min, 0);
        }
        String text = raw == null ? "" : raw.trim();
        switch (kind) {
            case BOOL -> {
                return switch (text.toLowerCase(Locale.ROOT)) {
                    case "true", "on", "yes" -> Boolean.TRUE;
                    case "false", "off", "no" -> Boolean.FALSE;
                    default -> throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.bad_bool", text));
                };
            }
            case LOOT_TABLE -> {
                if (text.isEmpty() || text.equals("none") || text.equals("-")) {
                    return "";
                }
                ResourceLocation location = ResourceLocation.tryParse(text);
                if (location == null) {
                    throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.bad_loot_table", text));
                }
                // A missing table comes back as the shared EMPTY instance; a real one that is empty does not.
                LootTable table = server.reloadableRegistries().getLootTable(ResourceKey.create(Registries.LOOT_TABLE, location));
                if (table == LootTable.EMPTY && !keepMissingLoot) {
                    throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.bad_loot_table", text));
                }
                return location.toString();
            }
            case INTEGER -> {
                int value;
                try {
                    value = Integer.parseInt(text);
                } catch (NumberFormatException e) {
                    throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.bad_integer", text));
                }
                if (value < min || value > max) {
                    throw outOfRange(text, min, max);
                }
                return value;
            }
            case NUMBER, SECONDS -> {
                double value;
                try {
                    value = Double.parseDouble(text);
                } catch (NumberFormatException e) {
                    throw new BadValue(Component.translatable("message.arenas_ld.admin.settings.bad_number", text));
                }
                if (!Double.isFinite(value) || value < min || value > max) {
                    throw outOfRange(text, min, max);
                }
                return value;
            }
        }
        throw new IllegalStateException(kind.name());
    }

    /**
     * Whether {@code raw} means the value the controller already holds, read without range or registry
     * checks: an unchanged value is never a problem in a preset or snapshot, even when it lies outside
     * the typed range (the screens accept more) or names a loot table that is gone.
     */
    static boolean sameAsCurrent(MinecraftServer server, Kind kind, String raw, Object current) {
        try {
            Object value = parse(server, kind, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, raw, true);
            if (kind == Kind.SECONDS && value instanceof Double seconds) {
                value = Math.round(seconds * 20.0) / 20.0;
            }
            return format(kind, value).equals(format(kind, current));
        } catch (BadValue e) {
            return false;
        }
    }

    private static BadValue outOfRange(String text, double min, double max) {
        return new BadValue(Component.translatable("message.arenas_ld.admin.settings.out_of_range", text,
            number(min), number(max)));
    }

    static String format(Kind kind, Object value) {
        return switch (value) {
            case null -> "-";
            case String s -> s.isEmpty() ? "none" : s;
            case Double d -> kind == Kind.SECONDS ? number(d) + "s" : number(d);
            default -> String.valueOf(value);
        };
    }

    /** Up to four decimals, trailing zeros dropped (0.125 stays 0.125, unlike the two-decimal reward format). */
    static String number(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        String text = String.format(Locale.ROOT, "%.4f", value).replaceAll("0+$", "");
        return text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
    }

    private static List<String> lootTableIds(MinecraftServer server) {
        List<String> ids = new ArrayList<>();
        try {
            server.reloadableRegistries().lookup().lookup(Registries.LOOT_TABLE).ifPresent(getter -> {
                if (getter instanceof net.minecraft.core.HolderLookup.RegistryLookup<?> reg) {
                    reg.listElementIds().forEach(key -> ids.add(key.location().toString()));
                }
            });
        } catch (RuntimeException ignored) {
            // Suggestions only: no list is fine.
        }
        return ids;
    }

    // ── show ─────────────────────────────────────────────────────────────────

    private static int show(CommandContext<CommandSourceStack> ctx, @Nullable String tierName) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        DifficultyTier only = null;
        if (tierName != null) {
            only = parseTier(tierName);
            if (only == null) {
                source.sendFailure(Component.translatable("message.arenas_ld.admin.settings.unknown_tier", tierName,
                    java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId).collect(Collectors.joining(", "))));
                return 0;
            }
        }
        Map<String, String> general = new LinkedHashMap<>();
        Map<DifficultyTier, Map<String, String>> tiers = new LinkedHashMap<>();
        Map<DifficultyTier, Integer> commands = new LinkedHashMap<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> {
                DUNGEON_FIELDS.forEach(f -> general.put(f.name(), format(f.kind(), f.get().apply(c))));
                for (DifficultyTier tier : DifficultyTier.values()) {
                    TierConfig config = c.getTierConfigs().getOrDefault(tier, TierConfig.defaultFor(tier));
                    Map<String, String> values = new LinkedHashMap<>();
                    DUNGEON_TIER_FIELDS.forEach(f -> values.put(f.name(), format(f.kind(), f.get().apply(config))));
                    tiers.put(tier, values);
                    commands.put(tier, config.rewardCommands().size());
                }
            }
            case RaidControllerBlockEntity c -> {
                RAID_FIELDS.forEach(f -> general.put(f.name(), format(f.kind(), f.get().apply(c))));
                for (DifficultyTier tier : DifficultyTier.values()) {
                    RaidTierConfig config = c.getTierConfig(tier);
                    Map<String, String> values = new LinkedHashMap<>();
                    RAID_TIER_FIELDS.forEach(f -> values.put(f.name(), format(f.kind(), f.get().apply(config))));
                    tiers.put(tier, values);
                    commands.put(tier, config.rewardCommands().size());
                }
            }
            case ArenaControllerBlockEntity c -> ARENA_FIELDS.forEach(f -> general.put(f.name(), format(f.kind(), f.get().apply(c))));
            default -> {
                source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
                return 0;
            }
        }
        String type = host.activityType().name().toLowerCase(Locale.ROOT);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.settings.header", id.toString(), type,
            ActivityRegistry.displayName(host.activityType(), host.activityName())).withStyle(ChatFormatting.GOLD), false);
        if (only == null) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.settings.general")
                .withStyle(ChatFormatting.YELLOW), false);
            general.forEach((name, value) -> source.sendSuccess(() -> line(name, value), false));
        }
        if (tiers.isEmpty() && only != null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.settings.no_tiers", id.toString()));
            return 0;
        }
        for (var entry : tiers.entrySet()) {
            if (only != null && entry.getKey() != only) {
                continue;
            }
            String tierId = ActivityHost.difficultyId(entry.getKey());
            int count = commands.getOrDefault(entry.getKey(), 0);
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.settings.tier_header", tierId, count)
                .withStyle(ChatFormatting.YELLOW), false);
            if (only != null) {
                entry.getValue().forEach((name, value) -> source.sendSuccess(() -> line(name, value), false));
            } else {
                // All tiers at once: one line each, so the whole controller fits on a chat screen.
                String joined = entry.getValue().entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining(", "));
                source.sendSuccess(() -> Component.literal("  " + joined).withStyle(ChatFormatting.GRAY), false);
            }
        }
        return 1;
    }

    private static Component line(String name, String value) {
        return Component.literal("  " + name + " = ").withStyle(ChatFormatting.GRAY)
            .append(Component.literal(value).withStyle(ChatFormatting.WHITE));
    }
}
