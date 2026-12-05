package net.ledok.arenas_ld.dungeon.file;

import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * The loaded dungeon files (4.52.0): {@code data/<namespace>/arenas_ld/dungeons/<name>.json} from the datapacks, and
 * copies in {@code config/arenas_ld/dungeons/<namespace>/<name>.json} that win over the datapack file of the same id
 * (the Dungeon Tool edits those; LeDok moves a finished copy into the datapack with git). Loaded on every data load
 * ({@code /reload}); a broken file is kept with its error so {@code /arenasld dungeon check} can show it. Since 4.56.0
 * the loading itself is {@link ActivityFiles}, shared with the raid files.
 */
public final class DungeonFiles {
    public static final ActivityFiles<DungeonFile> FILES = new ActivityFiles<>("Dungeon", "dungeons", DungeonFile.CODEC);
    public static final String DIRECTORY = "arenas_ld/dungeons";

    private DungeonFiles() {
    }

    /** Adds the data-pack listener to the loader glue's list; called once from common init. */
    public static void register() {
        FILES.register();
    }

    /** Every loaded id, sorted, broken ones included. */
    public static Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> all() {
        return FILES.all();
    }

    @Nullable
    public static ActivityFiles.Entry<DungeonFile> get(ResourceLocation id) {
        return FILES.get(id);
    }

    /** The folder of config copies. */
    public static Path configDir() {
        return FILES.configDir();
    }

    /** Parses one file the way the loader does (tests, the check command). */
    public static DataResult<DungeonFile> parse(HolderLookup.Provider registries, JsonElement json) {
        return FILES.parse(registries, json);
    }

    /** Config copies: {@code <config>/arenas_ld/dungeons/<namespace>/<path>.json}. */
    static Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> readConfigCopies(HolderLookup.Provider registries, Path root) {
        return FILES.readConfigCopies(registries, root);
    }

    /**
     * Writes a config copy ({@code <config>/arenas_ld/dungeons/<namespace>/<path>.json}) and loads it at once, without
     * a {@code /reload} (4.54.0: {@code /arenasld dungeon export}). Returns the path written.
     */
    public static Path writeConfigCopy(ResourceLocation id, DungeonFile file, String json) throws IOException {
        return FILES.writeConfigCopy(id, file, json);
    }

    /** Game tests: replaces the loaded set. */
    public static void setForTest(Map<ResourceLocation, ActivityFiles.Entry<DungeonFile>> entries) {
        FILES.setForTest(entries);
    }
}
