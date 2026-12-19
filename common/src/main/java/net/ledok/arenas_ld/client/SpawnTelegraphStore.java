package net.ledok.arenas_ld.client;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Client-side store for the current spawn-telegraph highlight; expires by game time. Audit L21: kept with the
 * dimension the player was in when it arrived, and shown only there (a dimension change mid-telegraph drew the
 * markers at the same coordinates in the new dimension).
 */
public final class SpawnTelegraphStore {
    private static List<BlockPos> positions = List.of();
    private static long expiresAt = 0L;
    private static @Nullable ResourceKey<Level> dimension;

    private SpawnTelegraphStore() {
    }

    public static void set(List<BlockPos> newPositions, int durationTicks, long nowGameTime, ResourceKey<Level> inDimension) {
        positions = List.copyOf(newPositions);
        expiresAt = nowGameTime + durationTicks;
        dimension = inDimension;
    }

    public static List<BlockPos> active(long nowGameTime, ResourceKey<Level> inDimension) {
        return nowGameTime >= expiresAt || !inDimension.equals(dimension) ? List.of() : positions;
    }

    public static void clear() {
        positions = List.of();
        expiresAt = 0L;
        dimension = null;
    }
}
