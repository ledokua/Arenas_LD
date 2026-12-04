package net.ledok.arenas_ld.activity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The persistent admin change log: who changed what on a controller, room or spawner, with old and
 * new values, kept in {@code <world>/arenas_ld/admin_log.jsonl} (one JSON object per line) so it
 * survives restarts. Read with {@code /arenasld activity log}.
 *
 * <p>Edits are diffed generically instead of at every handler: the first time an editor touches a
 * block in a burst ({@link #touch}, called where admin packets and commands find their block), its
 * saved NBT is snapshotted; once the burst has been quiet for {@link #QUIET_TICKS} the NBT is saved
 * again and the changed paths are written. So a slider dragged through forty packets is one line
 * with its first and last value, and every current and future admin field is covered without a
 * diff per payload. Runtime state that changes by itself (runs, lobbies, cooldown timers,
 * leaderboards) is left out of the diff by key name, see {@link #RUNTIME_KEYS}.
 *
 * <p>Files are written on one background thread, so a burst never blocks the server tick; the file
 * rotates at {@link #MAX_BYTES} and keeps {@link #KEEP_OLD} older files (about 4 MB in all).
 */
public final class AdminLog {
    /** A burst ends when its block has not been touched for this long. */
    private static final int QUIET_TICKS = 40;
    /** A burst that keeps going is still written at least this often. */
    private static final int MAX_BURST_TICKS = 600;
    private static final long MAX_BYTES = 1024 * 1024;
    private static final int KEEP_OLD = 3;
    /** Changed paths kept per line; the rest is counted. */
    private static final int MAX_CHANGES = 50;
    /** Values longer than this are cut (an SNBT blob or a long command list). */
    private static final int MAX_VALUE = 160;
    /** Paths flattened per snapshot at most, so an odd huge block entity can't cost much. */
    private static final int MAX_PATHS = 5000;
    public static final int MAX_SHOWN = 50;

    /**
     * Saved keys that hold runtime state, not settings: they change while runs go on, so a diff
     * across a burst would report them as the editor's change. Pruned with their whole subtree.
     */
    private static final Set<String> RUNTIME_KEYS = Set.of(
        "activeRuns", "run", "runs", "status", "leaderboard", "leaderboards", "lobbies", "pendingInvites",
        "pendingJoinRequests", "lobbyOfflineSinceTicks", "queuedLobbyIds", "instanceCooldowns",
        "cooldownTicksRemaining", "activated", "aliveMobs", "cleared", "clearedRooms", "objectiveRuntime",
        "objectiveProgress", "roomProgress", "waveState", "timers", "chunkTickets", "regenerationTickTimer",
        "surviveTicksRemaining", "zoneTicksElapsed", "bossRef", "bossLastPos", "bossPosUnseen", "markedMob",
        "protectTargetUuid", "currentWaveIndex", "currentWaveSize", "waveTicksRemaining",
        "betweenWaveTicksRemaining", "prepareTicksRemaining", "lastClearedWave", "pendingGraceTicks",
        "disconnectedAt", "closeTimerTicks", "runStats", "perkSnapshots", "previousGameMode");

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** One writer thread for every server in this JVM; daemon so it never holds the JVM open. */
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Arenas_LD admin log");
        thread.setDaemon(true);
        return thread;
    });

    /** Open bursts, by block entity (identity: a block entity's equals is identity anyway). */
    private static final Map<BlockEntity, Pending> PENDING = new IdentityHashMap<>();

    private AdminLog() {
    }

    /** One line of the log. Fields are public for Gson; absent ones are left out of the file. */
    public static final class Entry {
        public long time;
        public String kind; // "edit" or "action"
        public String actor;
        public @Nullable String uuid;
        public @Nullable String activity;
        public @Nullable String dim;
        public int[] pos; // may be null
        public @Nullable String block;
        /** What carried the change: packet type ids, or "command". */
        public @Nullable List<String> via;
        public @Nullable List<Change> changes;
        public int more;
        /** True when the block was gone when the burst ended (broken while being edited). */
        public boolean removed;
        /** Action lines: a lang key under message.arenas_ld.admin_log.action and its arguments. */
        public @Nullable String key;
        public @Nullable List<String> args;
    }

    public record Change(String path, @Nullable String old, @Nullable String now) {
    }

    private static final class Pending {
        final String actor;
        final @Nullable String uuid;
        final Map<String, String> before;
        final Set<String> via = new LinkedHashSet<>();
        final long firstTick;
        long lastTick;

        Pending(String actor, @Nullable String uuid, Map<String, String> before, long tick) {
            this.actor = actor;
            this.uuid = uuid;
            this.before = before;
            this.firstTick = tick;
            this.lastTick = tick;
        }
    }

    public static void register() {
        ArenasEvents.SERVER_TICK_END.add(AdminLog::tick);
        // Block entities are still there while stopping: end every burst, then let the writer finish.
        ArenasEvents.SERVER_STOPPING.add(server -> flushAll());
        ArenasEvents.SERVER_STOPPED.add(server -> {
            PENDING.clear();
            try {
                WRITER.submit(() -> { }).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                ArenasLdMod.LOGGER.warn("[Arenas] Admin log: the last lines may not have been written: {}", e.toString());
            }
        });
    }

    // ── recording ────────────────────────────────────────────────────────────

    /**
     * An admin packet from {@code player} is about to change {@code be}: snapshot it if this starts a
     * burst. The packet type is taken from the packet being handled, when there is one.
     */
    public static void touch(ServerPlayer player, @Nullable BlockEntity be) {
        String packet = ArenasNetwork.currentServerPayloadId();
        touch(player.getGameProfile().getName(), player.getUUID().toString(), be, packet);
    }

    /** {@link #touch(ServerPlayer, BlockEntity)} for a command or API call ({@code via} names it). */
    public static void touch(String actor, @Nullable String uuid, @Nullable BlockEntity be, @Nullable String via) {
        if (be == null || !(be.getLevel() instanceof ServerLevel level) || !ours(be)) {
            return;
        }
        long tick = level.getServer().getTickCount();
        Pending pending = PENDING.get(be);
        if (pending != null && !pending.actor.equals(actor)) {
            // Someone else edits the same block: what is there now is the first editor's result.
            flush(be, pending);
            PENDING.remove(be);
            pending = null;
        }
        if (pending == null) {
            Map<String, String> before = snapshot(be);
            if (before == null) {
                return;
            }
            pending = new Pending(actor, uuid, before, tick);
            PENDING.put(be, pending);
        }
        pending.lastTick = tick;
        if (via != null) {
            pending.via.add(via);
        }
    }

    /**
     * A command or API call is about to change {@code be}. Skipped while an admin packet is being
     * handled: its handler found the block through {@link AdminScreens#controller}, which touched it.
     */
    public static void touchFromCommand(String actor, @Nullable BlockEntity be) {
        if (ArenasNetwork.currentServerPayloadId() == null) {
            touch(actor, null, be, "command");
        }
    }

    /** A settings change already diffed by its caller (the typed settings commands). */
    public static void change(MinecraftServer server, String actor, @Nullable ResourceLocation activity,
                              @Nullable BlockEntity be, String path, String old, String now) {
        Entry entry = base("edit", actor, null, activity, be);
        entry.via = List.of("command");
        entry.changes = List.of(new Change(path, cut(old), cut(now)));
        write(server, entry);
        if (be instanceof ActivityHost) {
            SettingsSnapshots.changed(be);
        } else {
            SettingsSnapshots.changed(server, activity);
        }
    }

    /**
     * Something staff did that is not a block edit (ending runs, a cooldown or season reset).
     * {@code key} is the part after {@code message.arenas_ld.admin_log.action.}.
     */
    public static void action(MinecraftServer server, String actor, @Nullable ResourceLocation activity, String key,
                              Object... args) {
        Entry entry = base("action", actor, null, activity, null);
        entry.key = key;
        entry.args = new ArrayList<>();
        for (Object arg : args) {
            entry.args.add(cut(String.valueOf(arg)));
        }
        write(server, entry);
        SettingsSnapshots.changed(server, activity); // a preset import or tier copy; unchanged content writes nothing
    }

    private static boolean ours(BlockEntity be) {
        ResourceLocation type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        return type != null && ArenasLdMod.MOD_ID.equals(type.getNamespace());
    }

    private static void tick(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        Iterator<Map.Entry<BlockEntity, Pending>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockEntity, Pending> e = it.next();
            Pending pending = e.getValue();
            if (now - pending.lastTick >= QUIET_TICKS || now - pending.firstTick >= MAX_BURST_TICKS
                || e.getKey().isRemoved()) {
                flush(e.getKey(), pending);
                it.remove();
            }
        }
    }

    /** Ends {@code be}'s open burst now, if it has one (before changes that log themselves). */
    public static void flush(@Nullable BlockEntity be) {
        Pending pending = be == null ? null : PENDING.remove(be);
        if (pending != null) {
            flush(be, pending);
        }
    }

    /** Ends every open burst now (before reading the log, and when the server stops). */
    public static void flushAll() {
        for (Map.Entry<BlockEntity, Pending> e : new ArrayList<>(PENDING.entrySet())) {
            flush(e.getKey(), e.getValue());
        }
        PENDING.clear();
    }

    private static void flush(BlockEntity be, Pending pending) {
        if (!(be.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Entry entry = base("edit", pending.actor, pending.uuid, null, be);
        entry.via = pending.via.isEmpty() ? null : List.copyOf(pending.via);
        boolean gone = be.isRemoved() || !level.isLoaded(be.getBlockPos()) || level.getBlockEntity(be.getBlockPos()) != be;
        if (gone) {
            entry.removed = true;
        } else {
            Map<String, String> after = snapshot(be);
            if (after == null) {
                return;
            }
            List<Change> changes = diff(pending.before, after);
            if (changes.isEmpty()) {
                return; // opened a screen, pressed save without changing anything, ...
            }
            entry.more = Math.max(0, changes.size() - MAX_CHANGES);
            entry.changes = changes.size() > MAX_CHANGES ? List.copyOf(changes.subList(0, MAX_CHANGES)) : changes;
            SettingsSnapshots.changed(be); // a controller's settings changed: refresh its restore snapshot
        }
        write(level.getServer(), entry);
    }

    private static Entry base(String kind, String actor, @Nullable String uuid, @Nullable ResourceLocation activity,
                              @Nullable BlockEntity be) {
        Entry entry = new Entry();
        entry.time = System.currentTimeMillis();
        entry.kind = kind;
        entry.actor = actor;
        entry.uuid = uuid;
        if (activity == null && be instanceof ActivityHost host) {
            activity = host.activityId();
        }
        entry.activity = activity == null ? null : activity.toString();
        if (be != null && be.getLevel() != null) {
            BlockPos pos = be.getBlockPos();
            entry.dim = be.getLevel().dimension().location().toString();
            entry.pos = new int[]{pos.getX(), pos.getY(), pos.getZ()};
            ResourceLocation block = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock());
            entry.block = block.toString();
        }
        return entry;
    }

    // ── diffing ──────────────────────────────────────────────────────────────

    private static @Nullable Map<String, String> snapshot(BlockEntity be) {
        try {
            CompoundTag tag = be.saveWithoutMetadata(Objects.requireNonNull(be.getLevel()).registryAccess());
            Map<String, String> out = new LinkedHashMap<>();
            flatten(tag, "", out);
            return out;
        } catch (RuntimeException e) {
            // A block entity that can't save would already be in trouble; the log just skips it.
            ArenasLdMod.LOGGER.warn("[Arenas] Admin log: could not snapshot {} at {}: {}", be.getType(),
                be.getBlockPos(), e.toString());
            return null;
        }
    }

    private static void flatten(Tag tag, String path, Map<String, String> out) {
        if (out.size() >= MAX_PATHS) {
            return;
        }
        if (tag instanceof CompoundTag compound) {
            for (String key : compound.getAllKeys().stream().sorted().toList()) {
                if (!RUNTIME_KEYS.contains(key)) {
                    flatten(Objects.requireNonNull(compound.get(key)), path.isEmpty() ? key : path + "." + key, out);
                }
            }
            if (compound.isEmpty()) {
                out.put(path, "{}");
            }
        } else if (tag instanceof CollectionTag<?> list) {
            if (list.isEmpty()) {
                out.put(path, "[]");
            }
            for (int i = 0; i < list.size(); i++) {
                flatten(list.get(i), path + "[" + i + "]", out);
            }
        } else {
            out.put(path, tag.getAsString());
        }
    }

    static List<Change> diff(Map<String, String> before, Map<String, String> after) {
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<String, String> e : before.entrySet()) {
            String now = after.get(e.getKey());
            if (!e.getValue().equals(now)) {
                changes.add(new Change(e.getKey(), cut(e.getValue()), now == null ? null : cut(now)));
            }
        }
        for (Map.Entry<String, String> e : after.entrySet()) {
            if (!before.containsKey(e.getKey())) {
                changes.add(new Change(e.getKey(), null, cut(e.getValue())));
            }
        }
        return changes;
    }

    private static String cut(String value) {
        return value.length() <= MAX_VALUE ? value : value.substring(0, MAX_VALUE - 1) + "…";
    }

    // ── files ────────────────────────────────────────────────────────────────

    private static Path file(MinecraftServer server, int index) {
        Path dir = server.getWorldPath(LevelResource.ROOT).resolve("arenas_ld");
        return dir.resolve(index == 0 ? "admin_log.jsonl" : "admin_log." + index + ".jsonl");
    }

    private static void write(MinecraftServer server, Entry entry) {
        String line = GSON.toJson(entry) + "\n";
        Path current = file(server, 0);
        List<Path> old = new ArrayList<>();
        for (int i = 1; i <= KEEP_OLD; i++) {
            old.add(file(server, i));
        }
        WRITER.execute(() -> {
            try {
                Files.createDirectories(current.getParent());
                if (Files.exists(current) && Files.size(current) >= MAX_BYTES) {
                    rotate(current, old);
                }
                Files.writeString(current, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            } catch (IOException e) {
                ArenasLdMod.LOGGER.warn("[Arenas] Admin log: could not write {}: {}", current, e.toString());
            }
        });
    }

    private static void rotate(Path current, List<Path> old) throws IOException {
        Files.deleteIfExists(old.get(old.size() - 1));
        for (int i = old.size() - 1; i > 0; i--) {
            if (Files.exists(old.get(i - 1))) {
                Files.move(old.get(i - 1), old.get(i), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.move(current, old.get(0), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * The newest {@code count} lines that pass {@code filter}, newest first, read on the writer
     * thread (after every line queued before) and handed to {@code done} on the server thread.
     * Open bursts are ended first, so an edit made a second ago is in.
     */
    public static void read(MinecraftServer server, Predicate<Entry> filter, int count, Consumer<List<Entry>> done) {
        flushAll();
        List<Path> files = new ArrayList<>();
        for (int i = 0; i <= KEEP_OLD; i++) {
            files.add(file(server, i));
        }
        WRITER.execute(() -> {
            List<Entry> found = new ArrayList<>();
            for (Path path : files) {
                if (found.size() >= count || !Files.exists(path)) {
                    continue;
                }
                try {
                    List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
                    for (int i = lines.size() - 1; i >= 0 && found.size() < count; i--) {
                        String line = lines.get(i);
                        if (line.isBlank()) {
                            continue;
                        }
                        try {
                            Entry entry = GSON.fromJson(line, Entry.class);
                            if (entry != null && filter.test(entry)) {
                                found.add(entry);
                            }
                        } catch (JsonParseException e) {
                            // A line cut by a crash mid-write; skip it.
                        }
                    }
                } catch (IOException e) {
                    ArenasLdMod.LOGGER.warn("[Arenas] Admin log: could not read {}: {}", path, e.toString());
                }
            }
            server.execute(() -> done.accept(found));
        });
    }

    /** Lines about blocks within {@code radius} of {@code pos} in {@code dimension}. */
    public static Predicate<Entry> near(ResourceKey<Level> dimension, BlockPos pos, int radius) {
        String dim = dimension.location().toString();
        long max = (long) radius * radius;
        return entry -> entry.pos != null && entry.pos.length == 3 && dim.equals(entry.dim)
            && pos.distSqr(new BlockPos(entry.pos[0], entry.pos[1], entry.pos[2])) <= max;
    }
}
