package net.ledok.arenas_ld.activity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.ledok.arenas_ld.util.BreakableBlocks;
import net.ledok.arenas_ld.util.RunBlockBreaking;
import net.ledok.arenas_ld.util.RunSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * Controller settings as JSON presets: {@code /arenasld activity preset list|export|import|copy}.
 *
 * <p>A preset is a reviewable file in {@code config/arenas_ld/presets/<name>.json} holding the same
 * typed fields the {@code activity set}/{@code activity tier} commands use (same names, seconds as
 * seconds), plus each tier's reward commands, the run settings and the breakable blocks. Tuned
 * settings move from TEST to live as a file (on the live server the upload goes through MCP eden
 * like every other file), a new activity starts from a tuned template, and one tier can be copied
 * onto another (Normal into Hard, then the multipliers raised).
 *
 * <p>Only settings travel: names, instance links, leaderboards, cooldowns and runs stay with the
 * controller. A preset may be partial: a field it leaves out is not touched. Every value goes
 * through the commands' own checks and setters, so a preset can't set what {@code activity set}
 * would refuse, and each changed field lands in the admin change log with its old and new value.
 * Import and copy always show a preview first; {@code confirm} applies, and nothing is applied while
 * the file has a problem (a bad value, an unknown field, the wrong controller type).
 */
public final class SettingsPreset {
    /** Bumped only if a field's meaning changes; readers refuse a newer format instead of guessing. */
    public static final int FORMAT = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,64}");
    /** Top-level keys a preset file may carry; the {@code exported_*} ones and {@code note} are only read by people. */
    private static final Set<String> KNOWN_KEYS = Set.of("format", "type", "exported_from", "exported_by",
        "exported_at", "note", "general", "run_settings", "breakable_blocks", "tiers");

    private SettingsPreset() {
    }

    /** {@code config/arenas_ld/presets/}. */
    public static Path directory() {
        return ArenasPlatform.INSTANCE.configDir().resolve(ArenasLdMod.MOD_ID).resolve("presets");
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    // ── export ───────────────────────────────────────────────────────────────

    /** The controller's settings as a preset document (see the class comment for what is in it). */
    public static JsonObject export(ActivityHost host, String actor) {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        root.addProperty("type", typeName(host.activityType()));
        root.addProperty("exported_from", String.valueOf(host.activityId()));
        root.addProperty("exported_by", actor);
        root.addProperty("exported_at", Instant.now().toString());

        JsonObject general = new JsonObject();
        SettingsCommands.generalValues(host).forEach((name, value) -> general.add(name, json(value)));
        root.add("general", general);

        if (host instanceof RunSettings.Holder holder) {
            RunSettings.CODEC.encodeStart(JsonOps.INSTANCE, holder.getRunSettings())
                .ifSuccess(el -> root.add("run_settings", el));
        }
        if (host instanceof BreakableBlocks.Holder holder) {
            BreakableBlocks.CODEC.encodeStart(JsonOps.INSTANCE, holder.getBreakableBlocks())
                .ifSuccess(el -> root.add("breakable_blocks", el));
        }
        if (host.activityType() != ArenasApi.ActivityType.ARENA) {
            JsonObject tiers = new JsonObject();
            for (DifficultyTier tier : DifficultyTier.values()) {
                JsonObject values = new JsonObject();
                SettingsCommands.tierValues(host, tier).forEach((name, value) -> values.add(name, json(value)));
                JsonArray commands = new JsonArray();
                SettingsCommands.tierRewardCommands(host, tier).forEach(commands::add);
                values.add(SettingsCommands.REWARD_COMMANDS, commands);
                tiers.add(ActivityHost.difficultyId(tier), values);
            }
            root.add("tiers", tiers);
        }
        return root;
    }

    /** Whole numbers are written without ".0", so the file reads like the commands are typed. */
    private static JsonElement json(Object value) {
        return switch (value) {
            case null -> new JsonPrimitive("");
            case Boolean b -> new JsonPrimitive(b);
            case Double d when d == Math.rint(d) && Math.abs(d) < 1e15 -> new JsonPrimitive(d.longValue());
            case Number n -> new JsonPrimitive(n);
            default -> new JsonPrimitive(String.valueOf(value));
        };
    }

    // ── plans (preview, then apply) ──────────────────────────────────────────

    /**
     * One change a preset or tier copy would make.
     *
     * @param path   what changes, as the admin log names it ({@code cooldown_seconds}, {@code tier hard.skill_xp})
     * @param apply  makes the change through the settings commands' own path (checked, synced, logged)
     */
    public record Step(String path, String before, String after, Supplier<SettingsCommands.Result> apply) {
    }

    /**
     * What applying would do. {@code problems} non-empty means nothing may be applied.
     */
    public record Plan(ResourceLocation id, List<Step> steps, List<Component> problems) {
        public Plan {
            steps = List.copyOf(steps);
            problems = List.copyOf(problems);
        }
    }

    /** What an apply did: {@code applied} steps went through; {@code refusal} is the step that stopped it, if any. */
    public record Applied(int applied, int total, @Nullable Component refusal) {
    }

    /** The changes {@code preset} would make to {@code host}. Reads only. */
    public static Plan plan(MinecraftServer server, ActivityHost host, JsonObject preset, String actor) {
        ResourceLocation id = host.activityId();
        ArenasApi.ActivityType type = host.activityType();
        List<Step> steps = new ArrayList<>();
        List<Component> problems = new ArrayList<>();

        for (String key : preset.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                problems.add(Component.translatable("message.arenas_ld.admin.preset.unknown_key", key));
            }
        }
        if (preset.has("format") && (!preset.get("format").isJsonPrimitive()
            || !preset.get("format").getAsJsonPrimitive().isNumber() || preset.get("format").getAsInt() > FORMAT)) {
            problems.add(Component.translatable("message.arenas_ld.admin.preset.newer_format",
                preset.get("format").toString(), FORMAT));
        }
        String presetType = preset.has("type") && preset.get("type").isJsonPrimitive()
            ? preset.get("type").getAsString() : "";
        if (!presetType.equals(typeName(type))) {
            // Field sets differ between controller types; a dungeon preset on a raid would half-apply.
            problems.add(Component.translatable("message.arenas_ld.admin.preset.wrong_type",
                presetType.isEmpty() ? "?" : presetType, String.valueOf(id), typeName(type)));
            return new Plan(id, steps, problems);
        }

        JsonObject general = object(preset, "general", problems);
        if (general != null) {
            Map<String, Object> current = SettingsCommands.generalValues(host);
            for (String name : general.keySet()) {
                if (!current.containsKey(name)) {
                    problems.add(Component.translatable("message.arenas_ld.admin.preset.unknown_key", "general." + name));
                }
            }
            for (var entry : current.entrySet()) {
                String name = entry.getKey();
                if (general.has(name)) {
                    addField(server, type, false, null, name, raw(general.get(name)), entry.getValue(), steps, problems,
                        raw -> SettingsCommands.setGeneral(server, id, name, raw, actor));
                }
            }
        }

        if (preset.has("run_settings")) {
            if (!(host instanceof RunSettings.Holder holder)) {
                problems.add(Component.translatable("message.arenas_ld.admin.preset.not_supported", "run_settings",
                    String.valueOf(id)));
            } else {
                RunSettings now = holder.getRunSettings();
                RunSettings.CODEC.parse(JsonOps.INSTANCE, preset.get("run_settings"))
                    .ifError(e -> problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value",
                        "run_settings", e.message())))
                    .ifSuccess(next -> {
                        if (!next.equals(now)) {
                            steps.add(new Step("run_settings", describe(now), describe(next),
                                () -> result(ActivityAdmin.applyRunSettings(host, next, actor))));
                        }
                    });
            }
        }

        if (preset.has("breakable_blocks")) {
            if (!(host instanceof BreakableBlocks.Holder holder)) {
                problems.add(Component.translatable("message.arenas_ld.admin.preset.not_supported", "breakable_blocks",
                    String.valueOf(id)));
            } else {
                BreakableBlocks now = holder.getBreakableBlocks();
                BreakableBlocks.CODEC.parse(JsonOps.INSTANCE, preset.get("breakable_blocks"))
                    .ifError(e -> problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value",
                        "breakable_blocks", e.message())))
                    .ifSuccess(next -> {
                        for (String entry : next.blocks()) {
                            if (!RunBlockBreaking.isValidEntry(entry)) {
                                problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value",
                                    "breakable_blocks", Component.translatable("message.arenas_ld.admin.breakable_bad_entry", entry)));
                                return;
                            }
                        }
                        if (!next.equals(now)) {
                            steps.add(new Step("breakable_blocks", describe(now), describe(next),
                                () -> result(ActivityAdmin.applyBreakableBlocks(host, next, actor))));
                        }
                    });
            }
        }

        JsonObject tiers = object(preset, "tiers", problems);
        if (tiers != null && !tiers.keySet().isEmpty()) {
            if (type == ArenasApi.ActivityType.ARENA) {
                problems.add(Component.translatable("message.arenas_ld.admin.settings.no_tiers", String.valueOf(id)));
            } else {
                List<DifficultyTier> listed = new ArrayList<>();
                for (String key : tiers.keySet()) {
                    DifficultyTier tier = SettingsCommands.parseTier(key);
                    if (tier == null) {
                        problems.add(Component.translatable("message.arenas_ld.admin.preset.unknown_key", "tiers." + key));
                    } else if (!tiers.get(key).isJsonObject()) {
                        problems.add(Component.translatable("message.arenas_ld.admin.preset.not_object", "tiers." + key));
                    } else if (!listed.contains(tier)) {
                        listed.add(tier);
                    }
                }
                for (DifficultyTier tier : DifficultyTier.values()) {
                    if (!listed.contains(tier)) continue;
                    JsonObject values = tierObject(tiers, tier);
                    planTier(server, host, tier, values, steps, problems, actor);
                }
            }
        }
        // Run settings and breakable blocks are logged by an NBT-diff burst (AdminLog.touch) that stays
        // open for a while; applied last, the typed tier and field changes (each logged on its own) are
        // not diffed into it a second time.
        List<Step> ordered = new ArrayList<>(steps.size());
        steps.stream().filter(step -> !burstLogged(step)).forEach(ordered::add);
        steps.stream().filter(SettingsPreset::burstLogged).forEach(ordered::add);
        return new Plan(id, ordered, problems);
    }

    private static boolean burstLogged(Step step) {
        return step.path().equals("run_settings") || step.path().equals("breakable_blocks");
    }

    /** The changes copying tier {@code from} onto tier {@code to} of the same controller would make. Reads only. */
    public static Plan planTierCopy(MinecraftServer server, ActivityHost host, DifficultyTier from, DifficultyTier to,
                                    String actor) {
        List<Step> steps = new ArrayList<>();
        List<Component> problems = new ArrayList<>();
        if (host.activityType() == ArenasApi.ActivityType.ARENA) {
            problems.add(Component.translatable("message.arenas_ld.admin.settings.no_tiers", String.valueOf(host.activityId())));
            return new Plan(host.activityId(), steps, problems);
        }
        // The source tier written out as a preset tier, then planned like an import: one path, same checks.
        JsonObject values = new JsonObject();
        SettingsCommands.tierValues(host, from).forEach((name, value) -> values.add(name, json(value)));
        JsonArray commands = new JsonArray();
        SettingsCommands.tierRewardCommands(host, from).forEach(commands::add);
        values.add(SettingsCommands.REWARD_COMMANDS, commands);
        planTier(server, host, to, values, steps, problems, actor);
        return new Plan(host.activityId(), steps, problems);
    }

    private static void planTier(MinecraftServer server, ActivityHost host, DifficultyTier tier, JsonObject values,
                                 List<Step> steps, List<Component> problems, String actor) {
        ResourceLocation id = host.activityId();
        String tierId = ActivityHost.difficultyId(tier);
        Map<String, Object> current = SettingsCommands.tierValues(host, tier);
        for (String name : values.keySet()) {
            if (!current.containsKey(name) && !name.equals(SettingsCommands.REWARD_COMMANDS)) {
                problems.add(Component.translatable("message.arenas_ld.admin.preset.unknown_key",
                    "tiers." + tierId + "." + name));
            }
        }
        for (var entry : current.entrySet()) {
            String name = entry.getKey();
            if (values.has(name)) {
                addField(server, host.activityType(), true, tierId, name, raw(values.get(name)), entry.getValue(), steps,
                    problems, raw -> SettingsCommands.setTier(server, id, tierId, name, raw, actor, true));
            }
        }
        if (values.has(SettingsCommands.REWARD_COMMANDS)) {
            String path = "tier " + tierId + "." + SettingsCommands.REWARD_COMMANDS;
            JsonElement el = values.get(SettingsCommands.REWARD_COMMANDS);
            List<String> next = new ArrayList<>();
            boolean ok = el.isJsonArray();
            if (ok) {
                for (JsonElement line : el.getAsJsonArray()) {
                    if (!line.isJsonPrimitive() || !line.getAsJsonPrimitive().isString()) {
                        ok = false;
                        break;
                    }
                    next.add(line.getAsString());
                }
            }
            if (!ok) {
                problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value", path,
                    Component.translatable("message.arenas_ld.admin.preset.not_string_list")));
                return;
            }
            List<String> now = SettingsCommands.tierRewardCommands(host, tier);
            List<String> clean = net.ledok.arenas_ld.util.RewardCommands.sanitize(next);
            if (!clean.equals(now)) {
                steps.add(new Step(path, commandsText(now), commandsText(clean),
                    () -> SettingsCommands.setTierRewardCommands(server, id, tier, clean, actor)));
            }
        }
    }

    /** Checks one typed field and adds a step when it differs from the controller's value. */
    private static void addField(MinecraftServer server, ArenasApi.ActivityType type, boolean tier, @Nullable String tierId,
                                 String name, @Nullable String raw, Object current, List<Step> steps,
                                 List<Component> problems, java.util.function.Function<String, SettingsCommands.Result> set) {
        String path = tierId == null ? name : "tier " + tierId + "." + name;
        SettingsCommands.Kind kind = SettingsCommands.kindOf(type, tier, name);
        if (raw == null || kind == null) {
            problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value", path,
                Component.translatable("message.arenas_ld.admin.preset.not_value")));
            return;
        }
        if (SettingsCommands.sameAsCurrent(server, kind, raw, current)) {
            // Unchanged: not checked, so a value the screen allowed (out of the typed range, or a loot
            // table that is gone) never blocks a restore or import that doesn't touch it.
            return;
        }
        Object value;
        try {
            // A loot table that isn't loaded is copied as it is (the admin screen does the same), and
            // only logged: one stale tier must not stop every other setting from being restored.
            value = SettingsCommands.parseField(server, type, tier, name, raw, true);
        } catch (SettingsCommands.BadValue e) {
            problems.add(Component.translatable("message.arenas_ld.admin.preset.bad_value", path, e.reason));
            return;
        }
        if (kind == SettingsCommands.Kind.LOOT_TABLE && value instanceof String table && !table.isEmpty()
            && server.reloadableRegistries().getLootTable(net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.LOOT_TABLE, ResourceLocation.parse(table)))
                == net.minecraft.world.level.storage.loot.LootTable.EMPTY) {
            ArenasLdMod.LOGGER.warn("Settings copy: {} names loot table {} which is not loaded; copied as it is", path, table);
        }
        if (kind == SettingsCommands.Kind.SECONDS && value instanceof Double seconds) {
            // Stored as ticks: compare what would be stored, so 30.01s doesn't show as a change forever.
            value = Math.round(seconds * 20.0) / 20.0;
        }
        String before = SettingsCommands.format(kind, current);
        String after = SettingsCommands.format(kind, value);
        if (!before.equals(after)) {
            steps.add(new Step(path, before, after, () -> set.apply(raw)));
        }
    }

    /**
     * Applies a plan's steps in order, stopping at the first one the controller refuses (the ones
     * before it stay applied: each is a valid setting on its own). Refuses to start with problems.
     */
    public static Applied apply(MinecraftServer server, Plan plan, String actor, String logKey, Object... logArgs) {
        if (!plan.problems().isEmpty()) {
            return new Applied(0, plan.steps().size(), plan.problems().get(0));
        }
        int done = 0;
        Component refusal = null;
        for (Step step : plan.steps()) {
            SettingsCommands.Result result = step.apply().get();
            if (result.refusal() != null) {
                refusal = result.refusal();
                break;
            }
            done++;
        }
        if (done > 0) {
            Object[] args = Stream.concat(Stream.of(logArgs), Stream.of(done)).toArray();
            AdminLog.action(server, actor, plan.id(), logKey, args);
        }
        ArenasLdMod.LOGGER.info("{}: {} {} of {} preset changes to {}{}", actor, logKey, done, plan.steps().size(),
            plan.id(), refusal == null ? "" : " (stopped: " + refusal.getString() + ")");
        return new Applied(done, plan.steps().size(), refusal);
    }

    // ── files ────────────────────────────────────────────────────────────────

    public static Path file(String name) {
        return directory().resolve(name + ".json");
    }

    /** Writes the preset; refuses to replace an existing file unless {@code overwrite}. Null on success. */
    public static @Nullable Component write(String name, JsonObject preset, boolean overwrite) {
        if (!validName(name)) {
            return Component.translatable("message.arenas_ld.admin.preset.bad_name", name);
        }
        Path path = file(name);
        if (Files.exists(path) && !overwrite) {
            return Component.translatable("message.arenas_ld.admin.preset.exists", name, path.toString());
        }
        try {
            Files.createDirectories(path.getParent());
            // Through a temp file: a crash mid-write never leaves half a preset under the real name.
            Path tmp = path.resolveSibling(name + ".json.tmp");
            Files.writeString(tmp, GSON.toJson(preset) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return null;
        } catch (IOException | RuntimeException e) {
            ArenasLdMod.LOGGER.warn("Could not write preset {}", path, e);
            return Component.translatable("message.arenas_ld.admin.preset.write_failed", path.toString(),
                String.valueOf(e.getMessage()));
        }
    }

    /** A read preset, or why it could not be read. */
    public record Read(@Nullable JsonObject preset, @Nullable Component problem) {
    }

    public static Read read(String name) {
        if (!validName(name)) {
            return new Read(null, Component.translatable("message.arenas_ld.admin.preset.bad_name", name));
        }
        Path path = file(name);
        if (!Files.isRegularFile(path)) {
            return new Read(null, Component.translatable("message.arenas_ld.admin.preset.missing", name, path.toString()));
        }
        try {
            JsonElement el = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!el.isJsonObject()) {
                return new Read(null, Component.translatable("message.arenas_ld.admin.preset.read_failed", name,
                    "not a JSON object"));
            }
            return new Read(el.getAsJsonObject(), null);
        } catch (IOException | RuntimeException e) {
            return new Read(null, Component.translatable("message.arenas_ld.admin.preset.read_failed", name,
                String.valueOf(e.getMessage())));
        }
    }

    /** Preset names in the folder, sorted; empty when it does not exist yet. */
    public static List<String> names() {
        Path dir = directory();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                .filter(f -> f.endsWith(".json"))
                .map(f -> f.substring(0, f.length() - ".json".length()))
                .filter(SettingsPreset::validName)
                .sorted()
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static String typeName(ArenasApi.ActivityType type) {
        return type.name().toLowerCase(Locale.ROOT);
    }

    private static @Nullable JsonObject object(JsonObject root, String key, List<Component> problems) {
        if (!root.has(key)) {
            return null;
        }
        if (!root.get(key).isJsonObject()) {
            problems.add(Component.translatable("message.arenas_ld.admin.preset.not_object", key));
            return null;
        }
        return root.getAsJsonObject(key);
    }

    /** The tier's object; "legendary" is accepted for the top tier, as the commands accept it. */
    private static JsonObject tierObject(JsonObject tiers, DifficultyTier tier) {
        for (String key : tiers.keySet()) {
            if (SettingsCommands.parseTier(key) == tier && tiers.get(key).isJsonObject()) {
                return tiers.getAsJsonObject(key);
            }
        }
        return new JsonObject();
    }

    /** A JSON value as the commands would get it typed; null for an array or object. */
    private static @Nullable String raw(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return "none";
        }
        if (!el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isNumber()) {
            // 300.0 for a whole-number field still parses; 1e-5 is written out in full.
            BigDecimal d = p.getAsBigDecimal();
            return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
        }
        String text = p.getAsString();
        return text.isEmpty() ? "none" : text;
    }

    /** A top-level string for the listing; "?" when it is missing or not a plain value (a hand-edited file). */
    private static String text(@Nullable JsonObject preset, String key) {
        return preset != null && preset.has(key) && preset.get(key).isJsonPrimitive() ? preset.get(key).getAsString() : "?";
    }

    private static String describe(RunSettings s) {
        return "rental=" + s.rentalMode() + ", loot_rolls=" + (s.hasOwnLootRolls() ? SettingsCommands.number(s.baseLootRolls())
            : "default") + ", tier_health=" + (s.showTierHealth() ? "shown" : "hidden");
    }

    private static String describe(BreakableBlocks b) {
        return b.mode() + " " + b.blocks();
    }

    private static String commandsText(List<String> commands) {
        return commands.isEmpty() ? "none" : commands.size() + ": " + String.join(" | ", commands);
    }

    private static SettingsCommands.Result result(@Nullable Component refusal) {
        return refusal == null ? new SettingsCommands.Result(null, Component.empty()) : new SettingsCommands.Result(refusal,
            Component.empty());
    }

    // ── commands ─────────────────────────────────────────────────────────────

    private static final SuggestionProvider<CommandSourceStack> ACTIVITY_IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(
            ArenasApi.activities(ctx.getSource().getServer()).stream().map(ArenasApi.Activity::id), builder);

    private static final SuggestionProvider<CommandSourceStack> PRESETS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(names(), builder);

    private static final SuggestionProvider<CommandSourceStack> TIERS = (ctx, builder) ->
        SharedSuggestionProvider.suggest(java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId), builder);

    /** {@code preset list | export <id> <name> [overwrite] | import <id> <name> [confirm] | copy <id> <from> <to> [confirm]}. */
    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return literal("preset")
            .then(literal("list").executes(SettingsPreset::list))
            .then(literal("export")
                .then(argument("id", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS)
                    .then(argument("name", StringArgumentType.word()).suggests(PRESETS)
                        .executes(ctx -> export(ctx, false))
                        .then(literal("overwrite").executes(ctx -> export(ctx, true))))))
            .then(literal("import")
                .then(argument("id", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS)
                    .then(argument("name", StringArgumentType.word()).suggests(PRESETS)
                        .executes(ctx -> importPreset(ctx, false))
                        .then(literal("confirm").executes(ctx -> importPreset(ctx, true))))))
            .then(literal("copy")
                .then(argument("id", ResourceLocationArgument.id()).suggests(ACTIVITY_IDS)
                    .then(argument("from", StringArgumentType.word()).suggests(TIERS)
                        .then(argument("to", StringArgumentType.word()).suggests(TIERS)
                            .executes(ctx -> copy(ctx, false))
                            .then(literal("confirm").executes(ctx -> copy(ctx, true)))))));
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        List<String> names = names();
        String dir = directory().toString();
        if (names.isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.list_empty", dir), false);
            return 0;
        }
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.list_header", dir)
            .withStyle(ChatFormatting.GOLD), false);
        for (String name : names) {
            JsonObject preset = read(name).preset();
            String type = text(preset, "type");
            String from = text(preset, "exported_from");
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.list_entry", name, type, from)
                .withStyle(ChatFormatting.GRAY), false);
        }
        return names.size();
    }

    private static int export(CommandContext<CommandSourceStack> ctx, boolean overwrite) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        String name = StringArgumentType.getString(ctx, "name");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        Component problem = write(name, export(host, source.getTextName()), overwrite);
        if (problem != null) {
            source.sendFailure(problem);
            return 0;
        }
        ArenasLdMod.LOGGER.info("{} exported the settings of {} to preset {}", source.getTextName(), id, name);
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.exported", id.toString(),
            file(name).toString()), true);
        return 1;
    }

    private static int importPreset(CommandContext<CommandSourceStack> ctx, boolean confirm) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        String name = StringArgumentType.getString(ctx, "name");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        Read read = read(name);
        if (read.preset() == null) {
            source.sendFailure(Objects.requireNonNull(read.problem()));
            return 0;
        }
        Plan plan = plan(source.getServer(), host, read.preset(), source.getTextName());
        return previewOrApply(source, plan, confirm,
            Component.translatable("message.arenas_ld.admin.preset.import_header", name, id.toString(), plan.steps().size()),
            "/arenasld activity preset import " + id + " " + name + " confirm",
            "preset_import", name);
    }

    private static int copy(CommandContext<CommandSourceStack> ctx, boolean confirm) {
        CommandSourceStack source = ctx.getSource();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        String fromName = StringArgumentType.getString(ctx, "from");
        String toName = StringArgumentType.getString(ctx, "to");
        DifficultyTier from = SettingsCommands.parseTier(fromName);
        DifficultyTier to = SettingsCommands.parseTier(toName);
        if (from == null || to == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.settings.unknown_tier", from == null ? fromName : toName,
                String.join(", ", java.util.Arrays.stream(DifficultyTier.values()).map(ActivityHost::difficultyId).toList())));
            return 0;
        }
        if (from == to) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.preset.same_tier"));
            return 0;
        }
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        String fromId = ActivityHost.difficultyId(from);
        String toId = ActivityHost.difficultyId(to);
        Plan plan = planTierCopy(source.getServer(), host, from, to, source.getTextName());
        return previewOrApply(source, plan, confirm,
            Component.translatable("message.arenas_ld.admin.preset.copy_header", fromId, toId, id.toString(), plan.steps().size()),
            "/arenasld activity preset copy " + id + " " + fromId + " " + toId + " confirm",
            "tier_copy", fromId, toId);
    }

    private static int previewOrApply(CommandSourceStack source, Plan plan, boolean confirm, Component header,
                                      String confirmCommand, String logKey, Object... logArgs) {
        if (!plan.problems().isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.preset.problems", plan.problems().size()));
            plan.problems().forEach(p -> source.sendFailure(Component.literal("  ").append(p)));
            return 0;
        }
        if (plan.steps().isEmpty()) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.no_changes",
                plan.id().toString()), false);
            return 0;
        }
        if (!confirm) {
            source.sendSuccess(() -> header.copy().withStyle(ChatFormatting.GOLD), false);
            for (Step step : plan.steps()) {
                source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.change", step.path(),
                    step.before(), step.after()).withStyle(ChatFormatting.GRAY), false);
            }
            Component click = Component.literal(confirmCommand).withStyle(style -> style
                .withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, confirmCommand))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(confirmCommand))));
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.confirm_hint", click), false);
            return plan.steps().size();
        }
        Applied applied = apply(source.getServer(), plan, source.getTextName(), logKey, logArgs);
        if (applied.refusal() != null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.preset.partial", applied.applied(),
                applied.total(), plan.id().toString(), applied.refusal()));
            return applied.applied();
        }
        // Broadcast to ops (as /data does): a bulk settings change shows up in the other admins' chat and the log.
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.applied", applied.applied(),
            plan.id().toString()), true);
        return applied.applied();
    }
}
