package net.ledok.arenas_ld.raid.file;

import net.ledok.arenas_ld.dungeon.file.ActivityFiles;

/**
 * The loaded raid files (4.56.0): {@code data/<namespace>/arenas_ld/raids/<name>.json} from the datapacks, and copies
 * in {@code config/arenas_ld/raids/<namespace>/<name>.json} that win over them. Same loader as the dungeon files.
 */
public final class RaidFiles {
    public static final ActivityFiles<RaidFile> FILES = new ActivityFiles<>("Raid", "raids", RaidFile.CODEC);

    private RaidFiles() {
    }
}
