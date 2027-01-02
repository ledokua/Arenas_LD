package net.ledok.arenas_ld.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.ledok.arenas_ld.ArenasLdMod;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.ledok.arenas_ld.platform.ArenasPlatform;

/**
 * The mod's JSON config. Always read it through {@link #getInstance()} — {@link #reload()} replaces
 * the instance, so a reference kept elsewhere goes stale after {@code /arenasld reload}.
 */
public class ArenasLdConfig {
    private static final Path CONFIG_PATH = ArenasPlatform.INSTANCE.configDir().resolve(ArenasLdMod.MOD_ID + ".json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path UNKNOWN_BACKUP_PATH = CONFIG_PATH.resolveSibling(CONFIG_PATH.getFileName() + ".unknown");
    private static volatile ArenasLdConfig instance;
    private static volatile List<String> lastUnknownKeys = List.of();

    // Config fields with default values
    public String puffish_skills_tree_id = "puffish_skills:combat";
    /**
     * Raid XP pacing (4.49.0, first shipped as the live 4.48.0-raid-xp.1 hotfix): a raid win pays at most what takes a
     * level-matched player this many wins to level up, from their current class level. 0 (or 1) = off. Live: 10.
     */
    public int raid_xp_min_wins_per_level = 0;
    /**
     * What the raid XP cap limits (4.49.1): "base_and_bonuses" (default: base XP with every bonus) or "base" (the base XP
     * only; bonuses always count). XP from conversions ("items to XP", "currency to XP") is never capped.
     */
    public String raid_xp_cap_applies_to = "base_and_bonuses";
    /**
     * XP level window (4.49.0, LeDok 2026-12-04): a winner whose class level is above the tier's run level gets a share
     * of the XP (loot and currency unchanged). Applied after every modifier and the raid pacing cap.
     */
    public XpLevelWindowConfig xp_level_window = new XpLevelWindowConfig();
    /**
     * Currency cap (4.53.3, LeDok 2026-12-11: "1500 LC maximum for a level 60 boss, scale by level"): one player's
     * currency from one payout (a raid or dungeon completion, a dungeon room, an arena summary) is at most this × the
     * tier's run level, after every bonus (hardcore, rank, modifiers, party size). 25: Lv 60 = 1500, Lv 40 = 1000,
     * Lv 20 = 500. 0 = no cap. Shows as "cap 1000" in the reward breakdown.
     */
    public int currency_cap_per_level = 25;
    /** The cap where no run level is known (arenas; tiers without one): a flat amount. 0 = no cap. */
    public long currency_cap_unleveled = 0;
    public String dungeon_damage_source_filter = "ALL";
    // Items that may not be used while a player is in a raid/dungeon/arena run. Entries are item ids
    // (e.g. "minecraft:ender_pearl") or item tags prefixed with '#' (e.g. "#minecraft:beds").
    public java.util.List<String> run_item_blacklist = new java.util.ArrayList<>(java.util.List.of(
        "minecraft:ender_pearl",
        "minecraft:chorus_fruit"
    ));
    // Potion/mob effects stripped from players during a run (e.g. "minecraft:speed",
    // "galosphere:astral"). Removed every tick, so they can't be applied mid-run either.
    public java.util.List<String> run_effect_blacklist = new java.util.ArrayList<>();
    // Blocks dungeon/raid players may break (Adventure mode), as block ids or "#tags". Only in difficulties
    // with "allowBlockBreaking" on; a controller can add to this list or replace it. No drops, nothing restored.
    public java.util.List<String> run_breakable_blocks = new java.util.ArrayList<>(java.util.List.of(
        "bosses_of_mass_destruction:void_blossom",
        "bosses_of_mass_destruction:vine_wall"
    ));
    // Seconds between "start" and the teleport of a dungeon, raid or arena run, to load the arena first (a countdown
    // title for the party; the run starts earlier once everything is loaded). 0: start at once, as before 4.29.0.
    public int run_prepare_seconds = 10;
    // During that wait: chunks loaded around the entrance (a square of this radius, besides the run area itself).
    // Match it to the run dimension's view distance. Max 16.
    public int run_prepare_radius_chunks = 8;
    // Blocks run players (raid, dungeon, arena) can't right-click, as block ids or "#tags", e.g. the respawn anchor
    // (it would set their spawn or explode inside the run).
    public java.util.List<String> run_blocked_use_blocks = new java.util.ArrayList<>(java.util.List.of(
        "minecraft:respawn_anchor"
    ));
    // Verbose "[debug]" logging of run lifecycle events: teleports (with full player state),
    // reconnect/disconnect decisions, and chunk force-loading. For diagnosing stuck players.
    public boolean debug_logging = false;
    // How far (blocks) a downed run player may fly from where they went down while they have no
    // living teammate to watch; farther away, or in another dimension, they are put back on the spot.
    // 0 or less pins them to it.
    public int downed_spectator_radius = 16;
    // Respawn delays (ticks; 20 = 1 s). A dungeon respawns after its controller's respawn time, but at
    // least this long (live controllers keep their own, often 40 = 2 s); a protect room adds 50% on top.
    public int dungeon_respawn_min_ticks = 200;
    // Each earlier death of the same player in the same dungeon or raid run adds this much, up to the cap.
    public int respawn_per_death_ticks = 100;
    public int respawn_per_death_max_ticks = 1200;
    // After a dungeon or raid respawn the player can't be hurt for this long (20 = 1 s; 0 = off). It ends early on
    // their first swing or the first damage they deal. Void and /kill still hurt.
    public int respawn_invulnerable_ticks = 20;
    // A player's first this-many dungeon, raid and arena runs (each type counted on its own) start with a gray chat
    // line on how runs work: the run details key, /exit forfeits, the death penalty, hardcore. 0 = off.
    public int run_briefing_runs = 3;
    // Raids: downed players come back together at the next mark, every respawn interval counted from the raid's
    // start. The interval is each raid controller's ("Respawn interval" in its admin screen); raid_respawn_wave_ticks
    // is only the fallback for a controller set to 0.
    // false = each player on their own timer (the controller's interval plus the per-death extra).
    public boolean raid_respawn_together = true;
    // With raid_respawn_together: whether earlier deaths (respawn_per_death_*) delay a downed raid player past the
    // shared mark. false (default): everyone downed comes back together at the next mark.
    public boolean raid_per_death_extra = false;
    public int raid_respawn_wave_ticks = 1200;
    // Raids with a START button: how long the party may wait before pressing it. Then the raid is lost and the instance
    // is free again (LeDok 2026-12-24: 5 minutes). 0 = no limit.
    public int raid_start_wait_seconds = 300;
    // Prisms_LD's relic charges (helping a player up costs one) come back when the party reaches a dungeon's boss room,
    // once per run (LeDok 2026-12-24). false = only at the start and the end of a run. Does nothing without Prisms_LD.
    public boolean relic_refill_boss_room = true;
    // Reward modifiers (see the README's "Reward modifiers"). How often a dungeon or raid completion rolls the
    // tier's per-player loot table before modifiers (LuckPerms +50% makes 4.5 on average, hardcore doubles it).
    public double completion_loot_rolls = 3;
    // Rental builds: a skill-tree class (the falleneden:classes branch with most unlocked nodes) → the preset class its
    // kits use, where the names differ ("earth": "terra"). Unlisted classes use their own name. Those presets show
    // first in the rental preview, marked "Recommended".
    public java.util.Map<String, String> rental_class_presets = new java.util.LinkedHashMap<>();
    // Rental spell books: the highest spell tier each kit level folder may pick ("0": 1, "15": 2, …; the highest folder
    // at or below the kit's level counts). Empty = the book's whole pool.
    public java.util.Map<String, Integer> rental_spell_max_tier = new java.util.LinkedHashMap<>();
    // Rental spell books: the spell tiers the picker offers, one spell each (LeDok 2026-11-18: "3 pairs" per class).
    // Pool spells of other tiers are hidden and can't be picked. Empty = free choice of the pool, up to the book's size.
    public java.util.List<Integer> rental_spell_tiers = new java.util.ArrayList<>(java.util.List.of(2, 3, 4));
    // Arena per-player wave rows roll this many times their own rolls (communal rows don't). Live keeps 3, what the
    // old LuckPerms arena_loot_rolls 3 gave every player.
    public double arena_player_row_rolls = 1;
    // Live per-player combat stats of dungeon and raid runs (the run details screen); false turns all counting off.
    public RunStatsConfig run_stats = new RunStatsConfig();
    // Named run modifiers: id -> name, description and the modifiers it brings.
    public java.util.Map<String, RunModifierDef> run_modifiers = new java.util.LinkedHashMap<>();
    // Which run modifiers every run of an activity gets: "arenas_ld:crypt" (all difficulties) or
    // "arenas_ld:crypt#hard" (one difficulty) -> run modifier ids.
    public java.util.Map<String, java.util.List<String>> activity_modifiers = new java.util.LinkedHashMap<>();
    // Server-wide reward events: a run modifier id active from start to end (ISO times, e.g. 2026-11-07T00:00:00+02:00).
    public java.util.List<RewardEvent> reward_events = new java.util.ArrayList<>();
    // Party-size reward factors (4.47.0): party size ("1", "2", or "4+" for 4 and more) -> loot, xp and currency
    // factors (more modifiers, 1 = unchanged). Empty = off. Each stat takes the lower factor of the starting size and
    // the size still in at payout, so leavers can neither create a solo bonus nor keep a big party's. An oversized
    // solo bonus discourages grouping.
    public java.util.Map<String, PartySizeReward> party_size_rewards = new java.util.LinkedHashMap<>();

    /**
     * A named run modifier. The built-in ones (hardcore_run, frozen_ground, glass_cannon, …) are written into the
     * file on load when missing; an entry with the same id replaces one, and "enabled": false hides it.
     */
    public static class RunModifierDef {
        public boolean enabled = true;
        // Shown to players: a translation key or literal text.
        public String name = "";
        public String description = "";
        // An item id for the lobby toggle, e.g. "minecraft:ice".
        public String icon = "";
        // Whether lobby owners can switch it on in the lobby.
        public boolean selectable = false;
        // Activity types it may be picked for: "dungeon", "raid", "arena"; empty = all.
        public java.util.List<String> types = new java.util.ArrayList<>();
        // Picking one modifier switches off the others of the same group (empty = no group).
        public String group = "";
        // Modifier ids it can't be picked with (either side listing the other is enough). Left out: the built-in's.
        public java.util.List<String> conflicts = null;
        public java.util.List<ModifierEntry> modifiers = new java.util.ArrayList<>();
        // Left out: none, or the built-in's when the entry replaces one (so tuning hardcore_run's rewards keeps its one life).
        public Effects effects = null;
    }

    /** What a run modifier does in the run (factors add their bonuses between modifiers: ×4 and ×2 make ×5). */
    public static class Effects {
        // Damage run players take / deal (to anything but other players).
        public double damage_taken = 1;
        public double damage_dealt = 1;
        // Run mobs' max health and movement speed, on top of the run's own scaling.
        public double mob_health = 1;
        public double mob_speed = 1;
        // Run players' movement speed.
        public double player_speed = 1;
        // Run players slide as on ice wherever they walk.
        public boolean frozen_ground = false;
        // Hardcore: one life per player, the hardcore death and eject rules (the built-in hardcore_run).
        public boolean one_life = false;
    }

    /** One stat change of a run modifier: stat loot|xp|currency, kind increased|more, value (0.15 = +15%, 2 = ×2). */
    public static class ModifierEntry {
        public String stat = "loot";
        public String kind = "increased";
        public double value = 0;
    }

    /** The factors of one party_size_rewards entry: 1.2 = ×1.2, 0.9 = ×0.9; left out = 1 (unchanged). */
    /** {@link #xp_level_window}. */
    public static class XpLevelWindowConfig {
        public boolean enabled = true;
        /** Each step: from {@code above} levels over the run level on, the XP is × {@code share}. The highest match wins. */
        public List<XpLevelWindowStep> steps = new ArrayList<>(List.of(new XpLevelWindowStep(5, 0.25), new XpLevelWindowStep(10, 0.0)));
        /** "raid", "dungeon" (arenas have no run level). */
        public List<String> applies_to = new ArrayList<>(List.of("raid", "dungeon"));
    }

    public static class XpLevelWindowStep {
        public int above;
        public double share;

        public XpLevelWindowStep() {
        }

        public XpLevelWindowStep(int above, double share) {
            this.above = above;
            this.share = share;
        }
    }

    public static class PartySizeReward {
        public double loot = 1;
        public double xp = 1;
        public double currency = 1;
    }

    public static class RunStatsConfig {
        public boolean enabled = true;
    }

    /** A run modifier that applies to every payout between start and end. */
    public static class RewardEvent {
        public String modifier = "";
        public String start = "";
        public String end = "";
    }

    public static ArenasLdConfig getInstance() {
        ArenasLdConfig current = instance;
        if (current == null) {
            synchronized (ArenasLdConfig.class) {
                if (instance == null) {
                    read();
                }
                current = instance;
            }
        }
        return current;
    }

    /** Loads (or reloads) the config and returns the instance now in effect. */
    public static ArenasLdConfig load() {
        read();
        return instance;
    }

    /**
     * Re-reads the config file. Returns false when the file could not be read or parsed; the
     * config then in effect stays as it was (defaults on first load), and the file is left
     * untouched so the admin's edits are not overwritten.
     */
    public static synchronized boolean reload() {
        return read();
    }

    private static synchronized boolean read() {
        ArenasLdConfig loaded;
        List<String> unknown = List.of();
        if (Files.notExists(CONFIG_PATH)) {
            loaded = new ArenasLdConfig();
        } else {
            try (Reader reader = Files.newBufferedReader(CONFIG_PATH, StandardCharsets.UTF_8)) {
                // Parsed to a tree first: the keys Gson would silently skip are listed before the file is rewritten.
                JsonElement json = JsonParser.parseReader(reader);
                unknown = ConfigCheck.unknownKeys(json);
                loaded = GSON.fromJson(json, ArenasLdConfig.class);
            } catch (IOException | JsonParseException | IllegalStateException e) {
                ArenasLdMod.LOGGER.error("Failed to read Arenas LD config {} — keeping the {} settings; "
                        + "fix the file and run /arenasld reload", CONFIG_PATH,
                    instance == null ? "default" : "previous", e);
                if (instance == null) {
                    instance = new ArenasLdConfig();
                }
                return false;
            }
            if (loaded == null) { // empty file
                loaded = new ArenasLdConfig();
            }
        }
        lastUnknownKeys = List.copyOf(unknown);
        if (!unknown.isEmpty()) {
            backUpUnknownKeys(unknown);
        }
        loaded.sanitize();
        // Every built-in run modifier is written out with its values, so editing the numbers is enough.
        net.ledok.arenas_ld.rewards.RunModifierCatalog.addMissingBuiltIns(loaded.run_modifiers);
        instance = loaded;
        // Writes back so keys added by a newer mod version appear in the file.
        save();
        return true;
    }

    /** The keys of the last successful read that no field takes (they are gone from the rewritten file). */
    public static List<String> lastUnknownKeys() {
        return lastUnknownKeys;
    }

    /** The file the config is copied to, as written, before a rewrite drops unknown keys. */
    public static String unknownKeysBackupName() {
        return UNKNOWN_BACKUP_PATH.getFileName().toString();
    }

    /**
     * Copies the file as the admin wrote it next to the config before {@link #save()} rewrites it without the unknown
     * keys, so a typo'd setting (and its value) can be recovered. Replaces an older copy: it is only written when a
     * read finds unknown keys, and the rewrite removes them, so the next one only comes with a new mistake.
     */
    private static void backUpUnknownKeys(List<String> unknown) {
        ArenasLdMod.LOGGER.warn("[Arenas] {} has {} unknown key(s), ignored and dropped on rewrite: {} (the file as "
            + "written is kept as {})", CONFIG_PATH.getFileName(), unknown.size(), String.join(", ", unknown),
            UNKNOWN_BACKUP_PATH.getFileName());
        try {
            Files.copy(CONFIG_PATH, UNKNOWN_BACKUP_PATH, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            ArenasLdMod.LOGGER.error("Failed to back up Arenas LD config to {}", UNKNOWN_BACKUP_PATH, e);
        }
    }

    /** Explicit JSON nulls would otherwise reach callers that iterate these lists. */
    private void sanitize() {
        raid_xp_min_wins_per_level = Math.clamp(raid_xp_min_wins_per_level, 0, 1000);
        if (!"base".equals(raid_xp_cap_applies_to)) {
            raid_xp_cap_applies_to = "base_and_bonuses";
        }
        if (xp_level_window == null) {
            xp_level_window = new XpLevelWindowConfig();
        }
        if (xp_level_window.steps == null) {
            xp_level_window.steps = new ArrayList<>();
        }
        xp_level_window.steps.removeIf(step -> step == null || step.above < 1);
        xp_level_window.steps.forEach(step -> step.share = Double.isFinite(step.share) ? Math.clamp(step.share, 0.0, 1.0) : 1.0);
        if (xp_level_window.applies_to == null) {
            xp_level_window.applies_to = new ArrayList<>();
        }
        if (run_item_blacklist == null) {
            run_item_blacklist = new ArrayList<>();
        }
        if (run_effect_blacklist == null) {
            run_effect_blacklist = new ArrayList<>();
        }
        if (run_breakable_blocks == null) {
            run_breakable_blocks = new ArrayList<>();
        }
        if (run_blocked_use_blocks == null) {
            run_blocked_use_blocks = new ArrayList<>();
        }
        if (dungeon_damage_source_filter == null) {
            dungeon_damage_source_filter = "ALL";
        }
        if (run_stats == null) {
            run_stats = new RunStatsConfig();
        }
        if (run_modifiers == null) {
            run_modifiers = new java.util.LinkedHashMap<>();
        }
        if (activity_modifiers == null) {
            activity_modifiers = new java.util.LinkedHashMap<>();
        }
        if (reward_events == null) {
            reward_events = new ArrayList<>();
        }
        // A null in a list (a comma too many: ["a", ]) threw where the list is read: in payouts, or on every right-click.
        dropNulls("run_item_blacklist", run_item_blacklist);
        dropNulls("run_effect_blacklist", run_effect_blacklist);
        dropNulls("run_breakable_blocks", run_breakable_blocks);
        dropNulls("run_blocked_use_blocks", run_blocked_use_blocks);
        dropNulls("reward_events", reward_events);
        activity_modifiers.values().removeIf(java.util.Objects::isNull);
        activity_modifiers.forEach((activity, ids) -> dropNulls("activity_modifiers." + activity, ids));
        run_modifiers.values().removeIf(java.util.Objects::isNull);
        run_modifiers.forEach((id, def) -> dropNulls("run_modifiers." + id + ".modifiers", def.modifiers));
        if (party_size_rewards == null) {
            party_size_rewards = new java.util.LinkedHashMap<>();
        }
        // A null entry or a key that is neither "N" nor "N+" never matches; warn instead of silently ignoring it
        // (kept in the file, so the admin's typo isn't lost on rewrite).
        party_size_rewards.forEach((key, value) -> {
            if (value == null || key == null || !key.matches("[1-9][0-9]*\\+?")) {
                ArenasLdMod.LOGGER.warn("[Arenas] party_size_rewards key '{}' is not a party size (\"2\" or \"4+\") "
                    + "or has no factors; ignored", key);
            }
        });
        if (puffish_skills_tree_id == null) {
            puffish_skills_tree_id = "puffish_skills:combat";
        }
        // Audit L22: a null here broke the startup config check. An explicit null means "none" (as empty does).
        if (rental_class_presets == null) {
            rental_class_presets = new java.util.LinkedHashMap<>();
        }
        if (rental_spell_max_tier == null) {
            rental_spell_max_tier = new java.util.LinkedHashMap<>();
        }
        if (rental_spell_tiers == null) {
            rental_spell_tiers = new ArrayList<>();
        }
    }

    private static void dropNulls(String key, List<?> list) {
        if (list != null && list.removeIf(java.util.Objects::isNull)) {
            ArenasLdMod.LOGGER.warn("[Arenas] {} in the config has an empty entry (a comma too many?); ignored", key);
        }
    }

    /** Writes the current config through a temp file, so a crash mid-write cannot truncate it. */
    public static synchronized void save() {
        if (instance == null) {
            return;
        }
        Path tmp = CONFIG_PATH.resolveSibling(CONFIG_PATH.getFileName() + ".tmp");
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(instance, writer);
            }
            try {
                Files.move(tmp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            ArenasLdMod.LOGGER.error("Failed to save Arenas LD config", e);
        }
    }
}
