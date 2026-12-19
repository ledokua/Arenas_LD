package net.ledok.arenas_ld.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.InstanceCheck.Problem;
import net.ledok.arenas_ld.activity.InstanceCheck.Severity;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.rewards.RewardModifier;
import net.ledok.arenas_ld.rewards.RunModifierCatalog;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks {@code arenas_ld.json} after a load: keys Gson doesn't know (a typo there is silently dropped and, since the
 * file is written back, erased), ids that name no item, block, effect or tag, run modifiers that don't exist, and
 * {@code activity_modifiers} / {@code reward_events} entries that point nowhere. All of these otherwise fail quietly,
 * at payout time at the earliest. It only reports; nothing is changed.
 *
 * <p>The unknown-key pass runs while the file is read ({@link #unknownKeys}); the id checks need the registries and
 * the activity index, so they run with a server: on server start (to the log) and on {@code /arenasld reload} and
 * {@code /arenasld config check} (to whoever ran it, and the log). Server thread only.
 */
public final class ConfigCheck {
    /** Problem lines shown in a player's chat; the console gets them all. */
    private static final int MAX_CHAT_PROBLEMS = 25;
    private static final Set<String> ACTIVITY_TYPES = Set.of("dungeon", "raid", "arena");
    private static final Set<String> DAMAGE_FILTERS = Set.of("ALL", "LIVING", "MOB");

    private ConfigCheck() {
    }

    // ── unknown keys (no server needed) ──────────────────────────────────────

    /**
     * The JSON paths in {@code json} that no config field reads, e.g. {@code run_modifierz} or
     * {@code run_modifiers.frozen_ground.efects}. Free-form map keys (modifier ids, activity ids) are not checked,
     * only the objects under them.
     */
    public static List<String> unknownKeys(JsonElement json) {
        List<String> out = new ArrayList<>();
        collectUnknown(json, ArenasLdConfig.class, "", out);
        return out;
    }

    private static void collectUnknown(@Nullable JsonElement json, Type type, String path, List<String> out) {
        if (json == null || json.isJsonNull()) {
            return;
        }
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
            Type[] args = parameterized.getActualTypeArguments();
            if (List.class.isAssignableFrom(raw) && json.isJsonArray()) {
                for (int i = 0; i < json.getAsJsonArray().size(); i++) {
                    collectUnknown(json.getAsJsonArray().get(i), args[0], path + "[" + i + "]", out);
                }
            } else if (Map.class.isAssignableFrom(raw) && json.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject().entrySet()) {
                    collectUnknown(entry.getValue(), args[1], path + "." + entry.getKey(), out);
                }
            }
            return;
        }
        // Only the config's own classes have a fixed set of keys; strings, numbers and the like have none.
        if (!(type instanceof Class<?> cls) || !json.isJsonObject() || !isConfigClass(cls)) {
            return;
        }
        JsonObject object = json.getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String childPath = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
            Field field = field(cls, entry.getKey());
            if (field == null) {
                out.add(childPath);
            } else {
                collectUnknown(entry.getValue(), field.getGenericType(), childPath, out);
            }
        }
    }

    private static boolean isConfigClass(Class<?> cls) {
        return cls == ArenasLdConfig.class || cls.getEnclosingClass() == ArenasLdConfig.class;
    }

    /** The field Gson fills for {@code key}: public, not static or transient (no @SerializedName is used here). */
    private static @Nullable Field field(Class<?> cls, String key) {
        try {
            Field field = cls.getField(key);
            int mods = field.getModifiers();
            return Modifier.isStatic(mods) || Modifier.isTransient(mods) ? null : field;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    // ── the full check ───────────────────────────────────────────────────────

    /** Everything wrong with the config now in effect, unknown keys of the last read first. */
    public static List<Problem> check(MinecraftServer server) {
        ArenasLdConfig config = ArenasLdConfig.getInstance();
        List<Problem> out = new ArrayList<>();
        String backup = ArenasLdConfig.unknownKeysBackupName();
        for (String key : ArenasLdConfig.lastUnknownKeys()) {
            out.add(warning("message.arenas_ld.config_check.unknown_key", key, backup));
        }

        if (config.dungeon_damage_source_filter != null
            && !DAMAGE_FILTERS.contains(config.dungeon_damage_source_filter.toUpperCase(Locale.ROOT))) {
            out.add(warning("message.arenas_ld.config_check.bad_value", "dungeon_damage_source_filter",
                config.dungeon_damage_source_filter, "ALL, LIVING, MOB"));
        }
        checkIds(out, "run_item_blacklist", config.run_item_blacklist, BuiltInRegistries.ITEM, true);
        checkIds(out, "run_effect_blacklist", config.run_effect_blacklist, BuiltInRegistries.MOB_EFFECT, false);
        checkIds(out, "run_breakable_blocks", config.run_breakable_blocks, BuiltInRegistries.BLOCK, true);
        checkIds(out, "run_blocked_use_blocks", config.run_blocked_use_blocks, BuiltInRegistries.BLOCK, true);
        // Audit L22: null-safe (a config object that skipped sanitize, e.g. built by a test).
        (config.rental_spell_max_tier == null ? Map.<String, Integer>of() : config.rental_spell_max_tier).forEach((level, tier) -> {
            try {
                Integer.parseInt(level.trim());
            } catch (NumberFormatException e) {
                out.add(warning("message.arenas_ld.config_check.bad_value", "rental_spell_max_tier", level,
                    "a kit level, e.g. \"15\""));
            }
        });

        Map<String, ArenasLdConfig.RunModifierDef> modifiers = RunModifierCatalog.all();
        checkRunModifiers(out, config, modifiers);
        checkActivityModifiers(out, server, config, modifiers);
        checkRewardEvents(out, config, modifiers);
        return out;
    }

    /** Ids (or {@code #tags} where allowed) of one registry; an unknown id is a warning, it may be a removed mod's. */
    private static <T> void checkIds(List<Problem> out, String key, List<String> entries, Registry<T> registry,
                                     boolean tagsAllowed) {
        for (int i = 0; i < entries.size(); i++) {
            String entry = entries.get(i);
            String path = key + "[" + i + "]";
            if (entry == null || entry.isBlank()) {
                continue;
            }
            boolean tag = entry.startsWith("#");
            ResourceLocation id = ResourceLocation.tryParse((tag ? entry.substring(1) : entry).trim());
            if (id == null || (tag && !tagsAllowed)) {
                out.add(error("message.arenas_ld.config_check.bad_id", path, entry));
            } else if (tag ? registry.getTag(TagKey.create(registry.key(), id)).isEmpty() : !registry.containsKey(id)) {
                out.add(warning("message.arenas_ld.config_check.unknown_id", path, entry));
            }
        }
    }

    private static void checkRunModifiers(List<Problem> out, ArenasLdConfig config,
                                          Map<String, ArenasLdConfig.RunModifierDef> modifiers) {
        config.run_modifiers.forEach((id, def) -> {
            String path = "run_modifiers." + id;
            if (def == null) {
                return;
            }
            if (def.icon != null && !def.icon.isBlank()) {
                ResourceLocation icon = ResourceLocation.tryParse(def.icon.trim());
                if (icon == null || !BuiltInRegistries.ITEM.containsKey(icon)) {
                    out.add(warning("message.arenas_ld.config_check.unknown_id", path + ".icon", def.icon));
                }
            }
            if (def.types != null) {
                for (String type : def.types) {
                    if (type == null || !ACTIVITY_TYPES.contains(type.toLowerCase(Locale.ROOT))) {
                        out.add(warning("message.arenas_ld.config_check.bad_value", path + ".types", String.valueOf(type),
                            "dungeon, raid, arena"));
                    }
                }
            }
            if (def.conflicts != null) {
                for (String other : def.conflicts) {
                    if (other != null && !modifiers.containsKey(other)) {
                        out.add(warning("message.arenas_ld.config_check.unknown_modifier", path + ".conflicts", other));
                    }
                }
            }
            if (def.modifiers != null) {
                for (int i = 0; i < def.modifiers.size(); i++) {
                    ArenasLdConfig.ModifierEntry entry = def.modifiers.get(i);
                    if (entry == null) {
                        continue;
                    }
                    String entryPath = path + ".modifiers[" + i + "]";
                    if (!isEnum(RewardModifier.Stat.class, entry.stat)) {
                        out.add(error("message.arenas_ld.config_check.bad_value", entryPath + ".stat",
                            String.valueOf(entry.stat), "loot, xp, currency"));
                    }
                    if (!isEnum(RewardModifier.Kind.class, entry.kind)) {
                        out.add(error("message.arenas_ld.config_check.bad_value", entryPath + ".kind",
                            String.valueOf(entry.kind), "flat, increased, more, convert"));
                    }
                }
            }
        });
    }

    /** Keys must name an activity (and one of its difficulties after {@code #}); values must be run modifiers. */
    private static void checkActivityModifiers(List<Problem> out, MinecraftServer server, ArenasLdConfig config,
                                               Map<String, ArenasLdConfig.RunModifierDef> modifiers) {
        Map<ResourceLocation, ArenasApi.Activity> activities = new HashMap<>();
        for (ArenasApi.Activity activity : ArenasApi.activities(server)) {
            activities.put(activity.id(), activity);
        }
        config.activity_modifiers.forEach((key, ids) -> {
            String path = "activity_modifiers." + key;
            int hash = key.indexOf('#');
            ResourceLocation id = ResourceLocation.tryParse(hash < 0 ? key : key.substring(0, hash));
            ArenasApi.Activity activity = id == null ? null : activities.get(id);
            if (activity == null) {
                // A warning: the activity may live in a world part that isn't indexed yet, or was removed on purpose.
                out.add(warning("message.arenas_ld.config_check.unknown_activity", path, key));
            } else if (hash >= 0) {
                String difficulty = key.substring(hash + 1);
                if (activity.difficulties().stream().noneMatch(d -> d.id().equals(difficulty))) {
                    String known = String.join(", ", activity.difficulties().stream().map(ArenasApi.Difficulty::id).toList());
                    out.add(warning("message.arenas_ld.config_check.unknown_difficulty", path, difficulty, known));
                }
            }
            if (ids != null) {
                for (String modifier : ids) {
                    if (modifier != null && !modifiers.containsKey(modifier)) {
                        out.add(error("message.arenas_ld.config_check.unknown_modifier", path, modifier));
                    }
                }
            }
        });
    }

    private static void checkRewardEvents(List<Problem> out, ArenasLdConfig config,
                                          Map<String, ArenasLdConfig.RunModifierDef> modifiers) {
        for (int i = 0; i < config.reward_events.size(); i++) {
            ArenasLdConfig.RewardEvent event = config.reward_events.get(i);
            String path = "reward_events[" + i + "]";
            if (event == null) {
                continue;
            }
            if (event.modifier == null || !modifiers.containsKey(event.modifier)) {
                out.add(error("message.arenas_ld.config_check.unknown_modifier", path + ".modifier",
                    String.valueOf(event.modifier)));
            }
            Instant start = time(out, path + ".start", event.start);
            Instant end = time(out, path + ".end", event.end);
            if (start != null && end != null && !end.isAfter(start)) {
                out.add(error("message.arenas_ld.config_check.event_ends_first", path, event.start, event.end));
            }
        }
    }

    /** The parsed time, null when blank (open-ended) or bad; a bad one is reported (the event never runs then). */
    private static @Nullable Instant time(List<Problem> out, String path, @Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(text.trim());
            } catch (DateTimeParseException e2) {
                out.add(error("message.arenas_ld.config_check.bad_time", path, text));
                return null;
            }
        }
    }

    private static <E extends Enum<E>> boolean isEnum(Class<E> type, @Nullable String name) {
        if (name == null) {
            return false;
        }
        try {
            Enum.valueOf(type, name.toUpperCase(Locale.ROOT));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Problem error(String key, Object... args) {
        return new Problem(Severity.ERROR, Component.translatable(key, args));
    }

    private static Problem warning(String key, Object... args) {
        return new Problem(Severity.WARNING, Component.translatable(key, args));
    }

    // ── output ───────────────────────────────────────────────────────────────

    /** On server start: the problems into the log (nothing when there are none). */
    public static void logOnStart(MinecraftServer server) {
        try {
            List<Problem> problems = check(server);
            for (Problem problem : problems) {
                ArenasLdMod.LOGGER.warn("[Arenas] Config check: {}", problem.message().getString());
            }
            if (!problems.isEmpty()) {
                ArenasLdMod.LOGGER.warn("[Arenas] Config check found {} problem(s) in arenas_ld.json; "
                    + "/arenasld config check lists them", problems.size());
            }
        } catch (RuntimeException e) {
            // A check that throws must never stop the server from starting.
            ArenasLdMod.LOGGER.error("[Arenas] Config check failed", e);
        }
    }

    /** Sends the check to {@code source} (a player sees the first lines, the console all) and the log. */
    public static int report(CommandSourceStack source) {
        List<Problem> problems;
        try {
            problems = check(source.getServer());
        } catch (RuntimeException e) {
            ArenasLdMod.LOGGER.error("[Arenas] Config check failed", e);
            source.sendFailure(Component.translatable("message.arenas_ld.config_check.failed"));
            return 0;
        }
        long errors = problems.stream().filter(p -> p.severity() == Severity.ERROR).count();
        long warnings = problems.size() - errors;
        if (problems.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.config_check.ok")
                .withStyle(ChatFormatting.GREEN), false);
            return 1;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.config_check.summary", errors, warnings)
            .withStyle(errors > 0 ? ChatFormatting.RED : ChatFormatting.YELLOW), false);
        boolean player = source.getEntity() instanceof ServerPlayer;
        int shown = player ? Math.min(problems.size(), MAX_CHAT_PROBLEMS) : problems.size();
        for (int i = 0; i < problems.size(); i++) {
            Problem problem = problems.get(i);
            boolean error = problem.severity() == Severity.ERROR;
            if (player) {
                // The console source already prints what it is sent; a player's lines go to the log as well.
                ArenasLdMod.LOGGER.warn("[Arenas] Config check: {}", problem.message().getString());
            }
            if (i < shown) {
                Component line = Component.literal(error ? " ✖ " : " ! ").append(problem.message())
                    .withStyle(error ? ChatFormatting.RED : ChatFormatting.YELLOW);
                source.sendSuccess(() -> line, false);
            }
        }
        if (shown < problems.size()) {
            int more = problems.size() - shown;
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.instance.more_problems", more)
                .withStyle(ChatFormatting.GRAY), false);
        }
        return errors > 0 ? 0 : 1;
    }
}
