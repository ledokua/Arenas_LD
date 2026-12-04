package net.ledok.arenas_ld.rewards;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The loaded {@link RewardTable} files, by the activity id they pay for. Loaded with the server's data packs
 * ({@code data/<ns>/arenas_ld/reward_tables/*.json}) and again on {@code /reload}.
 *
 * <p>A file that fails to parse is skipped with an error in the log, so that activity simply pays its tier
 * config as before; the other files still load. Two files bound to the same activity: the first by file id
 * wins and the clash is logged. Runs snapshot their table when they start ({@code DungeonRun.rewardTable}),
 * so a {@code /reload} mid-run changes only the next run.
 */
public final class RewardTables {
    /** The data folder, under each namespace. */
    public static final String DIRECTORY = "arenas_ld/reward_tables";
    public static final ResourceLocation LISTENER_ID = ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "reward_tables");
    private static final Gson GSON = new GsonBuilder().create();

    /** A loaded table and the file it came from (for logs and the admin list). */
    public record Bound(ResourceLocation file, RewardTable table) {
    }

    private static volatile Map<ResourceLocation, Bound> byActivity = Map.of();
    /**
     * A run's table, taken when the run starts so a {@code /reload} mid-run pays the old table (as the tier config
     * is snapshotted too). Not saved: a run restored after a restart reads the table loaded now.
     */
    public static final class Snapshot {
        private boolean taken;
        private @Nullable RewardTable table;

        public void take(@Nullable ResourceLocation activity) {
            table = forActivity(activity);
            taken = true;
        }

        /** The snapshotted table, or the current one for {@code activity} when none was taken. */
        public @Nullable RewardTable get(@Nullable ResourceLocation activity) {
            return taken ? table : forActivity(activity);
        }
    }

    /** Game-test tables, looked up before the loaded ones; empty on a real server. */
    private static final Map<ResourceLocation, Bound> TEST_TABLES = new ConcurrentHashMap<>();

    private RewardTables() {
    }

    /** Adds the data-pack listener to the loader glue's list; called once from common init. */
    public static void register() {
        ArenasEvents.SERVER_DATA_RELOAD.add(new ArenasEvents.DataReloadListener(LISTENER_ID, Listener::new));
    }

    /** The table that pays for {@code activity}, or null (then the tier config alone pays, as before 4.47.0). */
    public static @Nullable RewardTable forActivity(@Nullable ResourceLocation activity) {
        Bound bound = bound(activity);
        return bound == null ? null : bound.table();
    }

    public static @Nullable Bound bound(@Nullable ResourceLocation activity) {
        if (activity == null) {
            return null;
        }
        Bound test = TEST_TABLES.isEmpty() ? null : TEST_TABLES.get(activity);
        return test != null ? test : byActivity.get(activity);
    }

    /** Every loaded binding, activity id order (the admin list). */
    public static Map<ResourceLocation, Bound> all() {
        return Collections.unmodifiableMap(new TreeMap<>(byActivity));
    }

    /** Game tests only: binds {@code table} to {@code activity} until {@link #clearTest}. */
    public static void putTest(ResourceLocation activity, RewardTable table) {
        TEST_TABLES.put(activity, new Bound(activity, table));
    }

    public static void clearTest(ResourceLocation activity) {
        TEST_TABLES.remove(activity);
    }

    /** Parses one file the way the loader does (game tests, error messages). */
    public static DataResult<RewardTable> parse(HolderLookup.Provider registries, JsonElement json) {
        // Registry ops: item stacks may carry enchantments and other data-driven components.
        return RewardTable.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json);
    }

    /** The reload listener; a new one per data load, holding that load's registries. */
    static final class Listener extends SimpleJsonResourceReloadListener {
        private final HolderLookup.Provider registries;

        Listener(HolderLookup.Provider registries) {
            super(GSON, DIRECTORY);
            this.registries = registries;
        }

        @Override
        protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
            Map<ResourceLocation, Bound> loaded = new LinkedHashMap<>();
            int failed = 0;
            // Sorted, so which of two clashing files wins does not depend on pack scan order.
            for (Map.Entry<ResourceLocation, JsonElement> file : new TreeMap<>(files).entrySet()) {
                DataResult<RewardTable> result = parse(registries, file.getValue());
                if (result.error().isPresent()) {
                    failed++;
                    // Loud on purpose: the activity silently falling back to its tier config would hide the typo.
                    ArenasLdMod.LOGGER.error("[Arenas] Reward table {} is broken and was skipped (its activities pay "
                        + "their tier config only): {}", file.getKey(), result.error().get().message());
                    continue;
                }
                RewardTable table = result.result().orElseThrow();
                var activities = table.activities().isEmpty() ? java.util.List.of(file.getKey()) : table.activities();
                for (ResourceLocation activity : activities) {
                    Bound previous = loaded.putIfAbsent(activity, new Bound(file.getKey(), table));
                    if (previous != null) {
                        ArenasLdMod.LOGGER.error("[Arenas] Reward tables {} and {} both pay for {}; {} is used",
                            previous.file(), file.getKey(), activity, previous.file());
                    }
                }
            }
            byActivity = Map.copyOf(loaded);
            if (!loaded.isEmpty() || failed > 0) {
                ArenasLdMod.LOGGER.info("[Arenas] Loaded reward tables for {} activities ({} broken files skipped)",
                    loaded.size(), failed);
            }
        }

        @Override
        public String getName() {
            return LISTENER_ID.toString();
        }
    }
}
