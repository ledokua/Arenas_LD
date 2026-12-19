package net.ledok.arenas_ld.dungeon.file;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.61.0 (audit M1): config copies are written only for safe ids, and only inside the config folder. */
class ActivityFilesPathTest {
    private static ResourceLocation id(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }

    @Test
    void safeIdsResolveInsideTheRoot() throws IOException {
        Path root = Path.of("/srv/config/arenas_ld/dungeons");
        assertTrue(ActivityFiles.safeFileId(id("falleneden", "crypt")));
        assertTrue(ActivityFiles.safeFileId(id("falleneden", "tier_2/crypt-b")));
        assertEquals(root.resolve("falleneden/tier_2/crypt-b.json"),
            ActivityFiles.resolveInside(root, id("falleneden", "tier_2/crypt-b")));
    }

    @Test
    void dotsAndTraversalAreRefused() {
        Path root = Path.of("/srv/config/arenas_ld/dungeons");
        String[][] bad = {
            {"minecraft", "../../../ops"},
            {"minecraft", "a/../../b"},
            {"minecraft", "./crypt"},
            {"minecraft", "crypt.old"},
            {"..", "ops"},
            {"falleneden.x", "crypt"},
            {"minecraft", "a//b"},
            {"minecraft", "a/"},
        };
        for (String[] parts : bad) {
            ResourceLocation rl = ResourceLocation.tryBuild(parts[0], parts[1]);
            if (rl == null) {
                continue; // not even a valid id
            }
            assertFalse(ActivityFiles.safeFileId(rl), rl.toString());
            assertThrows(IOException.class, () -> ActivityFiles.resolveInside(root, rl), rl.toString());
        }
    }
}
