package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.InstanceKey;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The one place to ask "which run is this player in?" for every mode. The per-hit and per-event
 * hooks (damage scaling, lethal hits, item and block rules, disconnect and reconnect) used to each
 * carry their own lookup: dungeon through its manager's map, raid through a weak set of loaded
 * spawner blocks (empty after a restart until the raid's first tick, and blind once a spawner's
 * chunk unloaded), arena by walking every arena controller's runs on every lethal hit. A new run
 * rule had to know all three, and could forget one.
 *
 * <p>Dungeon runs keep their own player map in {@code DungeonManager} (it already holds the live run
 * objects and is rebuilt on load); this class only routes to it. Raid and arena players are indexed
 * here: player → (mode, instance, controller hint). An entry is a <em>hint</em>, never trusted alone:
 * every lookup re-checks that a loaded controller has a run in that instance and that the player is
 * in it, the same test the old scans made. A stale entry (run over, controller gone) is dropped on
 * read, so it can never make a player unkillable or scale their damage.
 *
 * <p>The danger the other way is a missing entry (a player in a run the index doesn't know). Entries
 * are written where players enter a run ({@link #index}) and whenever a controller loads its saved
 * runs ({@link #indexRuns(RaidControllerBlockEntity)}), and {@link #tick} re-derives the whole index from the controllers now
 * and then, repairing (and logging as a warning) anything that was missed. With {@code debug_logging}
 * on it checks every second, so a missed write shows up in the log at once.
 */
public final class RunIndex {
    private RunIndex() {
    }

    public enum Mode { RAID, ARENA }

    /** Where a raid or arena player's run lives. {@code controllerDim}/{@code controllerPos} are a hint and may be null. */
    private record Entry(Mode mode, InstanceKey instance, @Nullable ResourceKey<Level> controllerDim,
                         @Nullable BlockPos controllerPos) {
        boolean sameRun(Entry other) {
            return mode == other.mode && instance.equals(other.instance);
        }
    }

    /** Concurrent: a few API callers (other mods' queries) may not be on the server thread. */
    private static final Map<UUID, Entry> BY_PLAYER = new ConcurrentHashMap<>();

    /** Ticks between full re-derivations; with debug logging on, every second. */
    private static final int RECONCILE_PERIOD = 200;
    private static final int DEBUG_RECONCILE_PERIOD = 20;

    // ── Results ──────────────────────────────────────────────────────────────

    /** A run a player is in, in whichever mode. Switch over it so a new mode cannot be forgotten. */
    public sealed interface RunRef permits DungeonRef, RaidRef, ArenaRef {
    }

    public record DungeonRef(DungeonRun run) implements RunRef {
    }

    /** {@code runLevel} is the run's spawner (instance) level, the one the raid lifecycle expects. */
    public record RaidRef(ServerLevel runLevel, RaidControllerBlockEntity controller, RaidRun run) implements RunRef {
    }

    /** {@code runLevel} is the run's spawner level, or the controller's when that dimension is gone. */
    public record ArenaRef(ServerLevel runLevel, ArenaControllerBlockEntity controller, ArenaRun run) implements RunRef {
    }

    // ── Writes ───────────────────────────────────────────────────────────────

    /**
     * {@code player} entered the run in {@code instance}, owned by {@code controller}. Overwrites any
     * earlier entry: a player is in one run at a time, and an older one they left stays only as REMOVED.
     */
    public static void index(Mode mode, @Nullable BlockEntity controller, InstanceKey instance, UUID player) {
        if (instance == null || player == null) {
            return;
        }
        BY_PLAYER.put(player, entry(mode, controller, instance));
    }

    /**
     * A raid controller holds these runs now (its saved runs loaded, or a copy handed them back):
     * index their players. See {@link #indexRun}.
     */
    public static void indexRuns(RaidControllerBlockEntity controller) {
        for (Map.Entry<InstanceKey, RaidRun> run : controller.getActiveRuns().entrySet()) {
            indexRun(Mode.RAID, controller, run.getKey(), run.getValue().participants());
        }
    }

    /** The arena counterpart of {@link #indexRuns(RaidControllerBlockEntity)}. */
    public static void indexRuns(ArenaControllerBlockEntity controller) {
        for (Map.Entry<InstanceKey, ArenaRun> run : controller.getActiveRuns().entrySet()) {
            indexRun(Mode.ARENA, controller, run.getKey(), run.getValue().participants());
        }
    }

    /**
     * Someone still taking part wins over an entry elsewhere; someone who already left (REMOVED, kept
     * so a reconnect can send them home) only fills a gap, so a run they left never hides the run they
     * joined since.
     */
    private static void indexRun(Mode mode, BlockEntity controller, InstanceKey instance,
                                 Map<UUID, RunParticipant> participants) {
        Level level = controller.getLevel();
        if (level == null || level.isClientSide) {
            // Client copies load the same saves (sync packets) and share this JVM-wide map on the
            // integrated server; with no level yet (world boot), the later setLevel indexes them.
            return;
        }
        Entry entry = entry(mode, controller, instance);
        for (RunParticipant participant : participants.values()) {
            if (participant.status() != ParticipantStatus.REMOVED) {
                BY_PLAYER.put(participant.playerUuid(), entry);
            } else {
                BY_PLAYER.putIfAbsent(participant.playerUuid(), entry);
            }
        }
    }

    /** The run in {@code instance} ended: forget its players (an entry pointing elsewhere stays). */
    public static void forgetRun(Mode mode, InstanceKey instance, Iterable<UUID> players) {
        for (UUID player : players) {
            BY_PLAYER.computeIfPresent(player, (uuid, entry) ->
                entry.mode() == mode && entry.instance().equals(instance) ? null : entry);
        }
    }

    public static void clear() {
        BY_PLAYER.clear();
    }

    private static Entry entry(Mode mode, @Nullable BlockEntity controller, InstanceKey instance) {
        Level level = controller == null ? null : controller.getLevel();
        return new Entry(mode, instance, level == null ? null : level.dimension(),
            controller == null ? null : controller.getBlockPos());
    }

    // ── Reads ────────────────────────────────────────────────────────────────

    /**
     * The run the player is still taking part in (not REMOVED), in any mode; null if none. Damage,
     * death, item and block rules all ask this.
     */
    public static @Nullable RunRef active(MinecraftServer server, UUID player) {
        DungeonRun dungeon = ArenasLdMod.DUNGEON_MANAGER.getRunForPlayer(player);
        if (dungeon != null) {
            return new DungeonRef(dungeon);
        }
        Entry entry = BY_PLAYER.get(player);
        if (entry == null) {
            return null;
        }
        return entry.mode() == Mode.RAID ? raid(server, player, false) : arena(server, player, false);
    }

    /**
     * The raid the player is in. With {@code includeRemoved}, also one they already left while it still
     * runs (reconnect handling sends those home); otherwise only while they still take part in it.
     */
    public static @Nullable RaidRef raid(MinecraftServer server, UUID player, boolean includeRemoved) {
        Entry entry = BY_PLAYER.get(player);
        if (entry == null || entry.mode() != Mode.RAID) {
            return null;
        }
        RaidControllerBlockEntity controller = raidOwner(server, entry);
        if (controller == null) {
            drop(server, player, entry);
            return null;
        }
        RaidRun run = controller.getActiveRuns().get(entry.instance());
        if (!listed(run.participants(), player, includeRemoved)) {
            return null;
        }
        ServerLevel runLevel = run.spawnerDimension() == null ? null : server.getLevel(run.spawnerDimension());
        // As before: a raid whose instance level is gone had no spawner to route through.
        return runLevel == null ? null : new RaidRef(runLevel, controller, run);
    }

    /** The arena run the player is in; {@code includeRemoved} as for {@link #raid}. */
    public static @Nullable ArenaRef arena(MinecraftServer server, UUID player, boolean includeRemoved) {
        Entry entry = BY_PLAYER.get(player);
        if (entry == null || entry.mode() != Mode.ARENA) {
            return null;
        }
        ArenaControllerBlockEntity controller = arenaOwner(server, entry);
        if (controller == null) {
            drop(server, player, entry);
            return null;
        }
        ArenaRun run = controller.getActiveRuns().get(entry.instance());
        if (!listed(run.participants(), player, includeRemoved)) {
            return null;
        }
        ServerLevel runLevel = server.getLevel(run.spawnerDimension());
        if (runLevel == null) {
            runLevel = (ServerLevel) controller.getLevel();
        }
        return new ArenaRef(runLevel, controller, run);
    }

    private static boolean listed(Map<UUID, RunParticipant> participants, UUID player, boolean includeRemoved) {
        RunParticipant participant = participants.get(player);
        return participant != null && (includeRemoved || participant.status() != ParticipantStatus.REMOVED);
    }

    /**
     * Drops {@code entry} unless something replaced it meanwhile. Audit L22: only on the server thread: elsewhere
     * {@code getBlockEntity} answers null for every controller, so a live entry would look stale and be lost.
     */
    private static void drop(MinecraftServer server, UUID player, Entry entry) {
        if (server.isSameThread() && BY_PLAYER.remove(player, entry)) {
            DebugLog.log("run index: dropped stale {} entry of {} ({})", entry.mode(), player, entry.instance());
        }
    }

    /**
     * The loaded raid controller with a run in the entry's instance: the hinted one if it still owns
     * it, else whichever registered controller does (a copied controller hands its runs back to the
     * original, so the hint can point at the copy). Null when none does: the entry is stale.
     *
     * <p>A pasted copy that hasn't had its first tick yet still holds the original's saved runs, under the same
     * instance keys; it never counts as the owner, or a hit landing before that tick would go to its stale run
     * object and the live run would never see the down ({@link ActivityRegistry#isUnclaimedCopy}).
     */
    private static @Nullable RaidControllerBlockEntity raidOwner(MinecraftServer server, Entry entry) {
        if (entry.controllerDim() != null && entry.controllerPos() != null
            && loadedAt(server, entry.controllerDim(), entry.controllerPos()) instanceof RaidControllerBlockEntity controller
            && controller.getActiveRuns().containsKey(entry.instance()) && !ActivityRegistry.isUnclaimedCopy(controller)) {
            return controller;
        }
        for (RaidControllerBlockEntity.ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            if (loadedAt(server, key.dimension(), key.pos()) instanceof RaidControllerBlockEntity controller
                && controller.getActiveRuns().containsKey(entry.instance()) && !ActivityRegistry.isUnclaimedCopy(controller)) {
                return controller;
            }
        }
        return null;
    }

    private static @Nullable ArenaControllerBlockEntity arenaOwner(MinecraftServer server, Entry entry) {
        if (entry.controllerDim() != null && entry.controllerPos() != null
            && loadedAt(server, entry.controllerDim(), entry.controllerPos()) instanceof ArenaControllerBlockEntity controller
            && controller.getActiveRuns().containsKey(entry.instance()) && !ActivityRegistry.isUnclaimedCopy(controller)) {
            return controller;
        }
        for (ArenaControllerBlockEntity.ControllerKey key : ArenaControllerBlockEntity.getControllers()) {
            if (loadedAt(server, key.dimension(), key.pos()) instanceof ArenaControllerBlockEntity controller
                && controller.getActiveRuns().containsKey(entry.instance()) && !ActivityRegistry.isUnclaimedCopy(controller)) {
                return controller;
            }
        }
        return null;
    }

    /** The block entity there if its chunk is loaded: a hint must never load a chunk on a hit. */
    private static @Nullable BlockEntity loadedAt(MinecraftServer server, ResourceKey<Level> dim, BlockPos pos) {
        ServerLevel level = server.getLevel(dim);
        return level == null || !level.isLoaded(pos) ? null : level.getBlockEntity(pos);
    }

    // ── Consistency ──────────────────────────────────────────────────────────

    /** Re-derives the raid and arena entries from the controllers now and then (see the class comment). */
    public static void tick(MinecraftServer server) {
        int period = DebugLog.enabled() ? DEBUG_RECONCILE_PERIOD : RECONCILE_PERIOD;
        if (server.getTickCount() % period == 0) {
            reconcile(server);
        }
    }

    /**
     * Builds the index the controllers imply (players still taking part win over runs they left) and
     * makes the stored one match it.
     *
     * @return how many entries were missing or pointed at the wrong run (each one a missed write)
     */
    public static int reconcile(MinecraftServer server) {
        Map<UUID, Entry> truth = new HashMap<>();
        Map<UUID, Boolean> truthActive = new HashMap<>();
        for (RaidControllerBlockEntity.ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            if (loadedAt(server, key.dimension(), key.pos()) instanceof RaidControllerBlockEntity controller
                && !ActivityRegistry.isUnclaimedCopy(controller)) {
                for (Map.Entry<InstanceKey, RaidRun> run : controller.getActiveRuns().entrySet()) {
                    collect(truth, truthActive, entry(Mode.RAID, controller, run.getKey()), run.getValue().participants());
                }
            }
        }
        for (ArenaControllerBlockEntity.ControllerKey key : ArenaControllerBlockEntity.getControllers()) {
            if (loadedAt(server, key.dimension(), key.pos()) instanceof ArenaControllerBlockEntity controller
                && !ActivityRegistry.isUnclaimedCopy(controller)) {
                for (Map.Entry<InstanceKey, ArenaRun> run : controller.getActiveRuns().entrySet()) {
                    collect(truth, truthActive, entry(Mode.ARENA, controller, run.getKey()), run.getValue().participants());
                }
            }
        }

        int repaired = 0;
        for (Map.Entry<UUID, Entry> want : truth.entrySet()) {
            Entry have = BY_PLAYER.get(want.getKey());
            if (have == null || !have.sameRun(want.getValue())) {
                // Only a player still in the run makes a missing entry matter for combat rules.
                if (Boolean.TRUE.equals(truthActive.get(want.getKey()))) {
                    repaired++;
                    ArenasLdMod.LOGGER.warn("Run index: {} is in the {} run at {} but was indexed as {}; repaired",
                        want.getKey(), want.getValue().mode(), want.getValue().instance(),
                        have == null ? "not in a run" : have.mode() + " " + have.instance());
                }
                BY_PLAYER.put(want.getKey(), want.getValue());
            } else if (!have.equals(want.getValue())) {
                // The right run, but the hint points at another controller (a copy that held it before its
                // first tick, or a moved run): point it at the owner. Lookups fall back anyway, so no warning.
                BY_PLAYER.put(want.getKey(), want.getValue());
            }
        }
        // Entries for runs that are over: normal when a run ended without forgetRun (a failed start,
        // a removed instance), harmless since every read checks, but they'd pile up.
        BY_PLAYER.entrySet().removeIf(stored -> {
            boolean stale = !truth.containsKey(stored.getKey());
            if (stale) {
                DebugLog.log("run index: {} no longer in the {} run at {}", stored.getKey(),
                    stored.getValue().mode(), stored.getValue().instance());
            }
            return stale;
        });
        return repaired;
    }

    private static void collect(Map<UUID, Entry> truth, Map<UUID, Boolean> truthActive, Entry entry,
                                Map<UUID, RunParticipant> participants) {
        for (RunParticipant participant : participants.values()) {
            boolean active = participant.status() != ParticipantStatus.REMOVED;
            UUID uuid = participant.playerUuid();
            if (active || !truth.containsKey(uuid)) {
                truth.put(uuid, entry);
                truthActive.put(uuid, active);
            }
        }
    }

    /** How many players are indexed (raid and arena), for status output. */
    public static int size() {
        return BY_PLAYER.size();
    }
}
