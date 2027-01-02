package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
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
 * One kind of activity file (4.56.0, split out of {@link DungeonFiles}): {@code data/<namespace>/arenas_ld/<folder>/<name>.json}
 * from the datapacks, and copies in {@code config/arenas_ld/<folder>/<namespace>/<name>.json} that win over the
 * datapack file of the same id (the Dungeon Tool and the edit commands write those; LeDok moves a finished copy into
 * the datapack with git). Loaded on every data load ({@code /reload}); a broken file is kept with its error so the
 * check command can show it. {@link DungeonFiles} and {@code RaidFiles} are the two kinds.
 *
 * @param <T> the parsed file
 */
public final class ActivityFiles<T> {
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
    public record Entry<T>(ResourceLocation id, Source source, String where, @Nullable T file, @Nullable String error) {
        public boolean ok() {
            return file != null;
        }
    }

    private final String kind;
    private final String folder;
    private final Codec<T> codec;
    private volatile Map<ResourceLocation, Entry<T>> loaded = Map.of();

    /**
     * @param kind   for log lines ("dungeon", "raid")
     * @param folder the folder name under {@code arenas_ld/} in a datapack and in the config ("dungeons", "raids")
     */
    public ActivityFiles(String kind, String folder, Codec<T> codec) {
        this.kind = kind;
        this.folder = folder;
        this.codec = codec;
    }

    /** {@code arenas_ld/<folder>}, the datapack directory. */
    public String directory() {
        return ArenasLdMod.MOD_ID + "/" + folder;
    }

    public ResourceLocation listenerId() {
        return ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, folder);
    }

    /** Adds the data-pack listener to the loader glue's list; called once from common init. */
    public void register() {
        ArenasEvents.SERVER_DATA_RELOAD.add(new ArenasEvents.DataReloadListener(listenerId(), Listener::new));
    }

    /** Every loaded id, sorted, broken ones included. */
    public Map<ResourceLocation, Entry<T>> all() {
        return loaded;
    }

    @Nullable
    public Entry<T> get(ResourceLocation id) {
        return loaded.get(id);
    }

    /** The folder of config copies. */
    public Path configDir() {
        return ArenasPlatform.INSTANCE.configDir().resolve(ArenasLdMod.MOD_ID).resolve(folder);
    }

    /** {@code data/<ns>/arenas_ld/<folder>/<path>.json}, for messages. */
    public String datapackWhere(ResourceLocation id) {
        return "data/" + id.getNamespace() + "/" + directory() + "/" + id.getPath() + ".json";
    }

    /** {@code config/arenas_ld/<folder>/<ns>/<path>.json}, for messages. */
    public String configWhere(ResourceLocation id) {
        return "config/" + ArenasLdMod.MOD_ID + "/" + folder + "/" + id.getNamespace() + "/" + id.getPath() + ".json";
    }

    /** Parses one file the way the loader does (tests, the check command). */
    public DataResult<T> parse(HolderLookup.Provider registries, JsonElement json) {
        // Registry ops: equipment item stacks may carry enchantments and other data-driven components.
        return codec.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json);
    }

    Entry<T> entry(HolderLookup.Provider registries, ResourceLocation id, Source source, String where, JsonElement json) {
        DataResult<T> result = parse(registries, json);
        if (result.error().isPresent()) {
            return new Entry<>(id, source, where, null, result.error().get().message());
        }
        return new Entry<>(id, source, where, result.result().orElseThrow(), null);
    }

    /** Config copies: {@code <root>/<namespace>/<path>.json}. */
    Map<ResourceLocation, Entry<T>> readConfigCopies(HolderLookup.Provider registries, Path root) {
        Map<ResourceLocation, Entry<T>> copies = new TreeMap<>();
        if (!Files.isDirectory(root)) {
            return copies;
        }
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                Path relative = root.relativize(file);
                if (relative.getNameCount() < 2) {
                    LOGGER.warn("[Arenas] {} file copy {} is not in a <namespace>/ folder; skipped", kind, file);
                    continue;
                }
                String namespace = relative.getName(0).toString();
                String path = relative.subpath(1, relative.getNameCount()).toString().replace('\\', '/');
                path = path.substring(0, path.length() - ".json".length());
                ResourceLocation id = ResourceLocation.tryBuild(namespace, path);
                if (id == null) {
                    LOGGER.warn("[Arenas] {} file copy {} has no valid id; skipped", kind, file);
                    continue;
                }
                String where = configWhere(id);
                try {
                    JsonElement json = JsonParser.parseString(Files.readString(file));
                    copies.put(id, entry(registries, id, Source.CONFIG, where, json));
                } catch (Exception e) {
                    copies.put(id, new Entry<>(id, Source.CONFIG, where, null, "Not valid JSON: " + e.getMessage()));
                }
            }
        } catch (IOException e) {
            LOGGER.error("[Arenas] Could not read the {} file copies in {}: {}", kind, root, e.getMessage());
        }
        return copies;
    }

    /**
     * Writes a config copy ({@code <config>/arenas_ld/<folder>/<namespace>/<path>.json}) and loads it at once, without
     * a {@code /reload}. Returns the path written.
     */
    public Path writeConfigCopy(ResourceLocation id, T file, String json) throws IOException {
        // 4.61.0 (audit M1): ids may hold "." and "/" (e.g. "../../ops"); only checked ids inside configDir() are written.
        Path target = configPath(id);
        Files.createDirectories(target.getParent());
        // Next to it first: a crash in the middle of a write leaves the old copy whole.
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, json);
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Map<ResourceLocation, Entry<T>> next = new TreeMap<>(loaded);
        next.put(id, new Entry<>(id, Source.CONFIG, configWhere(id), file, null));
        loaded = Map.copyOf(next);
        return target;
    }

    /**
     * 4.61.0 (audit M1): the config copy of {@code id}, checked: the id must be a {@linkplain #safeFileId safe file id}
     * and the normalized path must stay inside {@link #configDir()}.
     *
     * @throws IOException with a message for the command user when the id is not allowed
     */
    public Path configPath(ResourceLocation id) throws IOException {
        return resolveInside(configDir(), id);
    }

    /** 4.61.0 (audit M1): whether the config copy of {@code id} exists; false for ids that may not be written. */
    public boolean configCopyExists(ResourceLocation id) {
        try {
            return Files.exists(configPath(id));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 4.61.0 (audit M1): whether {@code id} may name a config copy: namespace {@code [a-z0-9_-]+}, path made of
     * {@code [a-z0-9_-]+} parts joined by single {@code /}. No {@code .} at all, so no {@code .}/{@code ..} parts and
     * no extension tricks.
     */
    public static boolean safeFileId(ResourceLocation id) {
        return id.getNamespace().matches("[a-z0-9_-]+") && id.getPath().matches("[a-z0-9_-]+(/[a-z0-9_-]+)*");
    }

    /** 4.61.0 (audit M1): {@code <root>/<namespace>/<path>.json}, refused unless safe and inside {@code root}. */
    static Path resolveInside(Path root, ResourceLocation id) throws IOException {
        if (!safeFileId(id)) {
            throw new IOException("the file id " + id + " is not allowed: use only a-z, 0-9, _ and - in the namespace "
                + "and path, with / between folders (no . or .. parts)");
        }
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(id.getNamespace()).resolve(id.getPath() + ".json").normalize();
        if (!target.startsWith(base) || target.equals(base)) {
            throw new IOException("the file id " + id + " points outside " + base);
        }
        return target;
    }

    /** Game tests: replaces the loaded set. */
    public void setForTest(Map<ResourceLocation, Entry<T>> entries) {
        loaded = Map.copyOf(new TreeMap<>(entries));
    }

    /** The reload listener; a new one per data load, holding that load's registries. */
    final class Listener extends SimpleJsonResourceReloadListener {
        private final HolderLookup.Provider registries;

        Listener(HolderLookup.Provider registries) {
            super(GSON, directory());
            this.registries = registries;
        }

        @Override
        protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
            Map<ResourceLocation, Entry<T>> result = new LinkedHashMap<>();
            for (Map.Entry<ResourceLocation, JsonElement> file : new TreeMap<>(files).entrySet()) {
                ResourceLocation id = file.getKey();
                result.put(id, entry(registries, id, Source.DATAPACK, datapackWhere(id), file.getValue()));
            }
            for (Entry<T> copy : readConfigCopies(registries, configDir()).values()) {
                if (result.containsKey(copy.id())) {
                    LOGGER.info("[Arenas] {} file {}: the config copy is used instead of the datapack file", kind,
                        copy.id());
                }
                result.put(copy.id(), copy);
            }
            loaded = Map.copyOf(new TreeMap<>(result));
            long broken = result.values().stream().filter(e -> !e.ok()).count();
            for (Entry<T> entry : result.values()) {
                if (!entry.ok()) {
                    LOGGER.error("[Arenas] {} file {} ({}) is broken: {}", kind, entry.id(), entry.where(), entry.error());
                }
            }
            if (!result.isEmpty()) {
                LOGGER.info("[Arenas] Loaded {} {} files ({} broken)", result.size() - broken, kind, broken);
            }
        }

        @Override
        public String getName() {
            return listenerId().toString();
        }
    }
}
