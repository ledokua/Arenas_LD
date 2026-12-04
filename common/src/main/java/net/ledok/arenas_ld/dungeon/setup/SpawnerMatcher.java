package net.ledok.arenas_ld.dungeon.setup;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pairs a source room's spawners with a target room's (4.48.0), within the same kind (mob spawner or boss spawner),
 * in this order: the same offset from the room controller (a pasted copy), then the same builder-given name, then
 * link order among those still unpaired. Extra target spawners are left alone; unpaired source spawners are reported.
 */
public final class SpawnerMatcher {
    private SpawnerMatcher() {
    }

    /** How a pair was found (lang key {@code screen.arenas_ld.setup.match.<id>}). */
    public enum How {
        OFFSET, NAME, ORDER;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Source spawner {@code source} (index) goes onto target spawner {@code target} (index). */
    public record Match(int source, int target, How how) {
    }

    public static List<Match> match(BlockPos sourceRoom, List<SpawnerSnapshot> source, BlockPos targetRoom,
                                    List<SpawnerSnapshot> target) {
        int[] targetFor = new int[source.size()];
        How[] how = new How[source.size()];
        boolean[] taken = new boolean[target.size()];
        java.util.Arrays.fill(targetFor, -1);
        // 1. same offset and kind
        for (int s = 0; s < source.size(); s++) {
            BlockPos offset = source.get(s).pos().subtract(sourceRoom);
            for (int t = 0; t < target.size(); t++) {
                if (!taken[t] && source.get(s).boss() == target.get(t).boss()
                        && target.get(t).pos().subtract(targetRoom).equals(offset)) {
                    pair(s, t, How.OFFSET, targetFor, how, taken);
                    break;
                }
            }
        }
        // 2. same given name and kind
        for (int s = 0; s < source.size(); s++) {
            if (targetFor[s] >= 0 || source.get(s).name().isBlank()) {
                continue;
            }
            for (int t = 0; t < target.size(); t++) {
                if (!taken[t] && source.get(s).boss() == target.get(t).boss()
                        && source.get(s).name().equalsIgnoreCase(target.get(t).name())) {
                    pair(s, t, How.NAME, targetFor, how, taken);
                    break;
                }
            }
        }
        // 3. link order among the rest, same kind
        for (int s = 0; s < source.size(); s++) {
            if (targetFor[s] >= 0) {
                continue;
            }
            for (int t = 0; t < target.size(); t++) {
                if (!taken[t] && source.get(s).boss() == target.get(t).boss()) {
                    pair(s, t, How.ORDER, targetFor, how, taken);
                    break;
                }
            }
        }
        List<Match> out = new ArrayList<>();
        for (int s = 0; s < source.size(); s++) {
            if (targetFor[s] >= 0) {
                out.add(new Match(s, targetFor[s], how[s]));
            }
        }
        return out;
    }

    private static void pair(int s, int t, How h, int[] targetFor, How[] how, boolean[] taken) {
        targetFor[s] = t;
        how[s] = h;
        taken[t] = true;
    }
}
