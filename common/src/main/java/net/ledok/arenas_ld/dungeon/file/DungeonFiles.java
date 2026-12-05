package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The loaded dungeon files (4.52.0): {@code data/<namespace>/arenas_ld/dungeons/<name>.json} from the datapacks, and
 * copies in {@code config/arenas_ld/dungeons/<namespace>/<name>.json} that win over the datapack file of the same id
 * (the Dungeon Tool edits those; LeDok moves a finished copy into the datapack with git). Loaded on every data load
 * ({@code /reload}); a broken file is kept with its error so {@code /arenasld dungeon check} can show it.
 */
public final class DungeonFiles {
    public static final String DIRECTORY = "arenas_ld/dungeons";
    public static final ResourceLocation LISTENER_ID = ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "dungeons");
    private static final Gson GSON = new GsonBuilder().create();
    /** Own logger: unit tests read config copies without the mod (and its platform services) loaded. */
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(ArenasLdMod.MOD_ID);

    /** Where a file came from. */
    public enum Source { DATAPACK, CONFIG }

    /**
     * One loaded id: the parsed file, or the parse error (then {@code file} is null).
     *
     * @param where the datapack resource id or the config file path, for messages
     */
    public record Entry(ResourceLocation id, Source source, String where, @Nullable DungeonFile file, @Nullable String error) {
        public boolean ok() {
            return file != null;
        }
    }

    private static volatile Map<ResourceLocation, Entry> loaded = Map.of();

    private DungeonFiles() {
    }

    /** Adds the data-pack listener to the loader glue's list; called once from common init. */
    public static void register() {
        ArenasEvents.SERVER_DATA_RELOAD.add(new ArenasEvents.DataReloadListener(LISTENER_ID, Listener::new));
    }

    /** Every loaded id, sorted, broken ones included. */
    public static Map<ResourceLocation, Entry> all() {
        return loaded;
    }

    @Nullable
    public static Entry get(ResourceLocation id) {
        return loaded.get(id);
    }

    /** The folder of config copies. */
    public static Path configDir() {
        return ArenasPlatform.INSTANCE.configDir().resolve(ArenasLdMod.MOD_ID).resolve("dungeons");
    }

    /** Parses one file the way the loader does (tests, the check command). */
    public static DataResult<DungeonFile> parse(HolderLookup.Provider registries, JsonElement json) {
        // Registry ops: equipment item stacks may carry enchantments and other data-driven components.
        return DungeonFile.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json);
    }

    static Entry entry(HolderLookup.Provider registries, ResourceLocation id, Source source, String where, JsonElement json) {
        DataResult<DungeonFile> result = parse(registries, json);
        if (result.error().isPresent()) {
            return new Entry(id, source, where, null, result.error().get().message());
        }
        return new Entry(id, source, where, result.result().orElseThrow(), null);
    }

    /** Config copies: {@code <config>/arenas_ld/dungeons/<namespace>/<path>.json}. */
    static Map<ResourceLocation, Entry> readConfigCopies(HolderLookup.Provider registries, Path root) {
        Map<ResourceLocation, Entry> copies = new TreeMap<>();
        if (!Files.isDirectory(root)) {
            return copies;
        }
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                Path relative = root.relativize(file);
                if (relative.getNameCount() < 2) {
                    LOGGER.warn("[Arenas] Dungeon file copy {} is not in a <namespace>/ folder; skipped", file);
                    continue;
                }
                String namespace = relative.getName(0).toString();
                String path = relative.subpath(1, relative.getNameCount()).toString().replace('\\', '/');
                path = path.substring(0, path.length() - ".json".length());
                ResourceLocation id = ResourceLocation.tryBuild(namespace, path);
                if (id == null) {
                    LOGGER.warn("[Arenas] Dungeon file copy {} has no valid id; skipped", file);
                    continue;
                }
                String where = "config/" + ArenasLdMod.MOD_ID + "/dungeons/" + namespace + "/" + path + ".json";
                try {
                    JsonElement json = JsonParser.parseString(Files.readString(file));
                    copies.put(id, entry(registries, id, Source.CONFIG, where, json));
                } catch (Exception e) {
                    copies.put(id, new Entry(id, Source.CONFIG, where, null, "Not valid JSON: " + e.getMessage()));
                }
            }
        } catch (IOException e) {
            LOGGER.error("[Arenas] Could not read the dungeon file copies in {}: {}", root, e.getMessage());
        }
        return copies;
    }

    /** Game tests: replaces the loaded set. */
    public static void setForTest(Map<ResourceLocation, Entry> entries) {
        loaded = Map.copyOf(new TreeMap<>(entries));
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
            Map<ResourceLocation, Entry> result = new LinkedHashMap<>();
            for (Map.Entry<ResourceLocation, JsonElement> file : new TreeMap<>(files).entrySet()) {
                ResourceLocation id = file.getKey();
                String where = "data/" + id.getNamespace() + "/" + DIRECTORY + "/" + id.getPath() + ".json";
                result.put(id, entry(registries, id, Source.DATAPACK, where, file.getValue()));
            }
            for (Entry copy : readConfigCopies(registries, configDir()).values()) {
                if (result.containsKey(copy.id())) {
                    LOGGER.info("[Arenas] Dungeon file {}: the config copy is used instead of the datapack file",
                        copy.id());
                }
                result.put(copy.id(), copy);
            }
            loaded = Map.copyOf(new TreeMap<>(result));
            long broken = result.values().stream().filter(e -> !e.ok()).count();
            for (Entry entry : result.values()) {
                if (!entry.ok()) {
                    LOGGER.error("[Arenas] Dungeon file {} ({}) is broken: {}", entry.id(), entry.where(), entry.error());
                }
            }
            if (!result.isEmpty()) {
                LOGGER.info("[Arenas] Loaded {} dungeon files ({} broken)", result.size() - broken, broken);
            }
        }

        @Override
        public String getName() {
            return LISTENER_ID.toString();
        }
    }
}
