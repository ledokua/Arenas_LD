package net.ledok.arenas_ld.activity;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * An automatic settings snapshot per activity, and {@code /arenasld activity restore} to put it back onto a
 * controller that was lost (block gone, activity still listed) or broken (its saved State failed to parse).
 *
 * <p>A snapshot is the activity's {@link SettingsPreset} export (general, tier, run and breakable-block settings)
 * plus what a preset leaves out on purpose but a lost controller needs back: its id, name, position and instance
 * links. It lives in {@code <world>/arenas_ld/snapshots/}, next to the admin log, because instance links are
 * positions in this world. It is written after a controller's settings or instance links change (debounced:
 * {@link #QUIET_TICKS} after the last change) and once per session on the controller's first tick, on a background
 * thread, and only when the content really changed, so a quiet server never touches the disk.
 *
 * <p>Two guards keep a good snapshot from being overwritten by a bad controller. A controller whose saved State
 * failed to parse ({@link ActivityHost#settingsLoadFailed}) is never snapshotted until it is restored. And one
 * older generation is kept as {@code .json.bak}; while the snapshot has no instances, that backup is not rotated
 * away if it still has some, so a controller that came up empty and was then edited still leaves the last good
 * links behind ({@code restore <id> backup}).
 */
public final class SettingsSnapshots {
    /** A change burst ends (and the snapshot is written) once the controller has been quiet for this long. */
    private static final int QUIET_TICKS = 100;
    private static final String META = "snapshot";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")
        .withZone(ZoneId.systemDefault());

    /** One writer thread; daemon so it never holds the JVM open. */
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Arenas_LD settings snapshots");
        thread.setDaemon(true);
        return thread;
    });

    /** Controllers with a change not yet snapshotted, and the tick of their last change (identity, like AdminLog). */
    private static final Map<BlockEntity, Long> PENDING = new IdentityHashMap<>();

    private SettingsSnapshots() {
    }

    public static void register() {
        ArenasEvents.SERVER_TICK_END.add(SettingsSnapshots::tick);
        // Block entities are still there while stopping: write what is pending, then let the writer finish.
        ArenasEvents.SERVER_STOPPING.add(server -> flushAll());
        ArenasEvents.SERVER_STOPPED.add(server -> {
            PENDING.clear();
            try {
                WRITER.submit(() -> { }).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                ArenasLdMod.LOGGER.warn("[Arenas] Settings snapshots: the last ones may not have been written: {}",
                    e.toString());
            }
        });
    }

    // ── tracking ─────────────────────────────────────────────────────────────

    /** The controller's settings or instance links changed (or it just attached): snapshot it once it is quiet. */
    public static void changed(@Nullable BlockEntity be) {
        if (be instanceof ActivityHost && be.getLevel() instanceof ServerLevel level) {
            PENDING.put(be, (long) level.getServer().getTickCount());
        }
    }

    /** {@link #changed(BlockEntity)} by id, for changes that only know the activity; never loads a chunk. */
    public static void changed(MinecraftServer server, @Nullable ResourceLocation id) {
        if (id == null || server.overworld() == null) {
            return;
        }
        ActivityIndex.Entry entry = ActivityIndex.get(server).get(id);
        ActivityHost host = entry == null ? null : ActivityRegistry.liveHost(server, entry);
        if (host != null) {
            changed(host.asBlockEntity());
        }
    }

    private static void tick(MinecraftServer server) {
        if (PENDING.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        Iterator<Map.Entry<BlockEntity, Long>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockEntity, Long> e = it.next();
            BlockEntity be = e.getKey();
            if (be.isRemoved()) {
                it.remove();
                // Unloaded with a change pending: its in-memory settings are intact, so write them. Broken or
                // replaced (its chunk is loaded and the block is something else): keep the last snapshot as it is,
                // that is exactly what a restore needs.
                if (be.getLevel() instanceof ServerLevel level && !level.isLoaded(be.getBlockPos())) {
                    snapshot(server, be);
                }
            } else if (now - e.getValue() >= QUIET_TICKS) {
                // `be`, not e.getKey(): an IdentityHashMap entry can't be read once it is removed.
                it.remove();
                snapshot(server, be);
            }
        }
    }

    /** Writes every pending snapshot now (when the server stops). */
    public static void flushAll() {
        for (BlockEntity be : new ArrayList<>(PENDING.keySet())) {
            if (!be.isRemoved() && be.getLevel() instanceof ServerLevel level) {
                snapshot(level.getServer(), be);
            }
        }
        PENDING.clear();
    }

    private static void snapshot(MinecraftServer server, BlockEntity be) {
        if (!(be instanceof ActivityHost host) || host.activityId() == null || !(be.getLevel() instanceof ServerLevel)) {
            return;
        }
        ResourceLocation id = host.activityId();
        if (host.settingsLoadFailed()) {
            ArenasLdMod.LOGGER.warn("[Arenas] Not snapshotting {}: its saved settings failed to load, so its good snapshot"
                + " is kept. Restore it with /arenasld activity restore {}", id, id);
            return;
        }
        JsonObject doc;
        try {
            doc = document(host);
        } catch (RuntimeException e) {
            ArenasLdMod.LOGGER.warn("[Arenas] Could not build the settings snapshot of {}: {}", id, e.toString());
            return;
        }
        Path dir = directory(server);
        WRITER.execute(() -> write(dir, id, doc));
    }

    /** The snapshot document: the preset export plus the {@code snapshot} block (id, name, position, instances). */
    static JsonObject document(ActivityHost host) {
        JsonObject doc = SettingsPreset.export(host, "snapshot");
        doc.remove("exported_at"); // the snapshot's own saved_at says it; this would make every write "a change"
        BlockEntity be = host.asBlockEntity();
        JsonObject meta = new JsonObject();
        meta.addProperty("id", String.valueOf(host.activityId()));
        meta.addProperty("name", host.activityName() == null ? "" : host.activityName());
        meta.addProperty("dimension", Objects.requireNonNull(be.getLevel()).dimension().location().toString());
        meta.add("pos", posJson(be.getBlockPos()));
        JsonArray instances = new JsonArray();
        for (Link link : links(host)) {
            JsonObject one = new JsonObject();
            one.addProperty("dimension", link.dimension().location().toString());
            one.add("pos", posJson(link.pos()));
            instances.add(one);
        }
        meta.add("instances", instances);
        meta.addProperty("saved_at", Instant.now().toString());
        doc.add(META, meta);
        return doc;
    }

    /** On the writer thread: replace the snapshot when it changed, keeping one older generation (see class comment). */
    private static void write(Path dir, ResourceLocation id, JsonObject doc) {
        Path current = dir.resolve(fileName(id) + ".json");
        Path backup = dir.resolve(fileName(id) + ".json.bak");
        try {
            Files.createDirectories(dir);
            JsonObject old = readQuietly(current);
            if (old != null && sameContent(old, doc)) {
                return;
            }
            if (old != null) {
                int oldInstances = instanceCount(old);
                if (instanceCount(doc) == 0 && oldInstances > 0) {
                    ArenasLdMod.LOGGER.warn("[Arenas] The settings snapshot of {} has no instances now ({} before); the"
                        + " previous one is kept as {}", id, oldInstances, backup.getFileName());
                }
                // While the snapshot has no instances, a backup that still has some is the last good one: keep it.
                JsonObject oldBackup = oldInstances == 0 ? readQuietly(backup) : null;
                if (oldBackup == null || instanceCount(oldBackup) == 0) {
                    Files.copy(current, backup, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Path tmp = dir.resolve(fileName(id) + ".json.tmp");
            Files.writeString(tmp, GSON.toJson(doc) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, current, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, current, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            ArenasLdMod.LOGGER.warn("[Arenas] Could not write the settings snapshot {}: {}", current, e.toString());
        }
    }

    /** Equal apart from the save time; both sides go through text so numbers compare the same way. */
    private static boolean sameContent(JsonObject old, JsonObject doc) {
        JsonObject a = JsonParser.parseString(GSON.toJson(old)).getAsJsonObject();
        JsonObject b = JsonParser.parseString(GSON.toJson(doc)).getAsJsonObject();
        for (JsonObject o : List.of(a, b)) {
            if (o.get(META) instanceof JsonObject meta) {
                meta.remove("saved_at");
            }
        }
        return a.equals(b);
    }

    private static int instanceCount(JsonObject doc) {
        return doc.get(META) instanceof JsonObject meta && meta.get("instances") instanceof JsonArray list ? list.size() : 0;
    }

    private static @Nullable JsonObject readQuietly(Path path) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ── files ────────────────────────────────────────────────────────────────

    public static Path directory(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(ArenasLdMod.MOD_ID).resolve("snapshots");
    }

    /** {@code arenas_ld:dungeon/day} → {@code arenas_ld~dungeon+day}: ids can't hold '~' or '+', file names can. */
    static String fileName(ResourceLocation id) {
        return id.getNamespace() + "~" + id.getPath().replace('/', '+');
    }

    private static @Nullable ResourceLocation idOf(String fileName) {
        int sep = fileName.indexOf('~');
        return sep <= 0 ? null
            : ResourceLocation.tryBuild(fileName.substring(0, sep), fileName.substring(sep + 1).replace('+', '/'));
    }

    /** Activity ids that have a snapshot, for suggestions. */
    private static List<ResourceLocation> snapshotIds(MinecraftServer server) {
        Path dir = directory(server);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                .filter(f -> f.endsWith(".json"))
                .map(f -> idOf(f.substring(0, f.length() - ".json".length())))
                .filter(Objects::nonNull)
                .sorted()
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    // ── instance links ───────────────────────────────────────────────────────

    private record Link(ResourceKey<Level> dimension, BlockPos pos) {
        String where() {
            return pos.toShortString() + " (" + dimension.location() + ")";
        }
    }

    private static List<Link> links(ActivityHost host) {
        List<Link> out = new ArrayList<>();
        switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> c.getInstances().forEach(pos -> out.add(new Link(c.getInstanceDimension(pos), pos)));
            case RaidControllerBlockEntity c -> c.getInstances().forEach(i -> out.add(new Link(i.dimension(), i.spawnerPos())));
            case ArenaControllerBlockEntity c -> c.getInstances().forEach(i -> out.add(new Link(i.dimension(), i.spawnerPos())));
            default -> {
            }
        }
        return out;
    }

    // ── restore ──────────────────────────────────────────────────────────────

    private static final SuggestionProvider<CommandSourceStack> SNAPSHOT_IDS = (ctx, builder) ->
        SharedSuggestionProvider.suggestResource(snapshotIds(ctx.getSource().getServer()), builder);

    /**
     * {@code restore <id> [backup] [at <pos>] [confirm]}: without {@code at}, onto the controller at the snapshot's
     * own position (place a fresh one there first when the block is gone); {@code at} picks a controller in the
     * caller's dimension instead.
     */
    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        var id = argument("id", ResourceLocationArgument.id()).suggests(SNAPSHOT_IDS);
        tail(id, false);
        var backup = literal("backup");
        tail(backup, true);
        id.then(backup);
        return literal("restore").then(id);
    }

    private static void tail(ArgumentBuilder<CommandSourceStack, ?> node, boolean backup) {
        node.executes(ctx -> restore(ctx, backup, false, false))
            .then(literal("confirm").executes(ctx -> restore(ctx, backup, false, true)))
            .then(literal("at").then(argument("pos", BlockPosArgument.blockPos())
                .executes(ctx -> restore(ctx, backup, true, false))
                .then(literal("confirm").executes(ctx -> restore(ctx, backup, true, true)))));
    }

    private static int restore(CommandContext<CommandSourceStack> ctx, boolean backup, boolean at, boolean confirm) {
        CommandSourceStack source = ctx.getSource();
        MinecraftServer server = source.getServer();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "id");
        String actor = source.getTextName();
        Component which = Component.translatable(backup ? "message.arenas_ld.admin.restore.backup"
            : "message.arenas_ld.admin.restore.latest");

        Path dir = directory(server);
        Path file = dir.resolve(fileName(id) + (backup ? ".json.bak" : ".json"));
        if (!Files.isRegularFile(file)) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.restore.missing", which, id.toString(),
                file.toString()));
            return 0;
        }
        JsonObject doc = readQuietly(file);
        JsonObject meta = doc == null || !(doc.get(META) instanceof JsonObject m) ? null : m;
        ResourceLocation savedId = meta == null ? null : ResourceLocation.tryParse(text(meta, "id"));
        ResourceKey<Level> savedDim = meta == null ? null : dimension(text(meta, "dimension"));
        BlockPos savedPos = meta == null ? null : pos(meta.get("pos"));
        if (meta == null || !id.equals(savedId) || savedDim == null || savedPos == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.restore.bad_file", file.toString()));
            return 0;
        }
        String type = text(doc, "type");

        ServerLevel level = at ? source.getLevel() : server.getLevel(savedDim);
        BlockPos pos = at ? BlockPosArgument.getBlockPos(ctx, "pos") : savedPos;
        if (level == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.dimension_missing", id.toString(),
                savedDim.location().toString()));
            return 0;
        }
        String targetWhere = pos.toShortString() + " (" + level.dimension().location() + ")";

        // Drops a stale index entry (its chunk is loaded to look), so the id is free for the new controller.
        ActivityHost live = ActivityRegistry.resolve(server, id);
        if (live != null && (live.asBlockEntity().getLevel() != level || !live.asBlockEntity().getBlockPos().equals(pos))) {
            BlockPos livePos = live.asBlockEntity().getBlockPos();
            source.sendFailure(Component.translatable("message.arenas_ld.admin.restore.id_live", id.toString(),
                livePos.toShortString() + " (" + Objects.requireNonNull(live.asBlockEntity().getLevel()).dimension().location()
                    + ")"));
            return 0;
        }
        // May load the chunk: a one-off staff action.
        if (!(level.getBlockEntity(pos) instanceof ActivityHost host)
            || !SettingsPreset.typeName(host.activityType()).equals(type)) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.restore.no_controller", type, targetWhere));
            return 0;
        }
        if (!host.liveStatus().runs().isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.restore.runs", targetWhere));
            return 0;
        }

        String name = text(meta, "name");
        boolean idChange = !id.equals(host.activityId());
        boolean nameChange = !name.isBlank() && !name.equals(host.activityName());
        List<Link> missing = new ArrayList<>();
        List<Component> skipped = new ArrayList<>();
        instancesToAdd(server, host, meta, missing, skipped);
        JsonObject settings = doc.deepCopy();
        settings.remove(META);

        Instant savedAt = savedAt(meta, file);
        String time = savedAt == null ? "?" : TIME.format(savedAt);
        Component shownTime = savedAt == null ? Component.literal("?") : Component.literal(time + " (")
            .append(Component.translatable("message.arenas_ld.admin.restore.age", age(savedAt))).append(")");

        // Checked before anything changes, so a bad file never leaves the id or name half restored.
        SettingsPreset.Plan preview = SettingsCommands.restoring(() -> SettingsPreset.plan(server, host, settings, actor));
        if (!preview.problems().isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.preset.problems", preview.problems().size()));
            preview.problems().forEach(p -> source.sendFailure(Component.literal("  ").append(p)));
            return 0;
        }

        // A save that failed to load is still kept, and every save writes that one: also work to do when the rest matches.
        boolean broken = host.settingsLoadFailed();
        if (!confirm) {
            SettingsPreset.Plan plan = preview;
            int total = plan.steps().size() + missing.size() + (idChange ? 1 : 0) + (nameChange ? 1 : 0) + (broken ? 1 : 0);
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.restore.header", id.toString(), which,
                shownTime, targetWhere, total).withStyle(ChatFormatting.GOLD), false);
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.restore.files",
                fileTime(dir.resolve(fileName(id) + ".json")), fileTime(dir.resolve(fileName(id) + ".json.bak")))
                .withStyle(ChatFormatting.DARK_GRAY), false);
            if (idChange) {
                change(source, "activity_id", String.valueOf(host.activityId()), id.toString());
            }
            if (nameChange) {
                change(source, "name", host.activityName(), name);
            }
            plan.steps().forEach(step -> change(source, step.path(), step.before(), step.after()));
            missing.forEach(link -> change(source, "instance", "-", link.where()));
            if (broken) {
                source.sendSuccess(() -> Component.literal("  ").append(Component.translatable(
                    "message.arenas_ld.admin.restore.broken_save")).withStyle(ChatFormatting.YELLOW), false);
            }
            skipped.forEach(line -> source.sendSuccess(() -> Component.literal("  ").append(line)
                .withStyle(ChatFormatting.YELLOW), false));
            if (total == 0) {
                source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.restore.nothing", targetWhere,
                    id.toString()), false);
                return 0;
            }
            String command = "/arenasld activity restore " + id + (backup ? " backup" : "")
                + (at ? " at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() : "") + " confirm";
            Component click = Component.literal(command).withStyle(style -> style
                .withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(command))));
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.confirm_hint", click), false);
            return total;
        }

        if (preview.steps().isEmpty() && missing.isEmpty() && !idChange && !nameChange && !broken) {
            source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.restore.nothing", targetWhere,
                id.toString()), false);
            return 0;
        }
        BlockEntity be = host.asBlockEntity();
        AdminLog.touchFromCommand(actor, be); // the id and name changes are diffed into the admin log
        int done = 0;
        if (idChange) {
            Component refusal = ActivityRegistry.changeId(host, id.toString());
            if (refusal != null) {
                source.sendFailure(refusal);
                return 0;
            }
            done++;
        }
        if (nameChange && ActivityAdmin.rename(server, id, name) == null) {
            done++;
        }
        // The id and name changes are written now: the typed steps below log themselves, and an open
        // burst would diff each of them into the admin log a second time.
        AdminLog.flush(be);
        // Planned again now: the settings steps find the controller by its (possibly just restored) id.
        SettingsPreset.Plan plan = SettingsCommands.restoring(() -> SettingsPreset.plan(server, host, settings, actor));
        List<SettingsPreset.Step> steps = new ArrayList<>(plan.steps());
        for (Link link : missing) {
            steps.add(new SettingsPreset.Step("instance", "-", link.where(), () -> {
                AdminLog.touchFromCommand(actor, be); // instance links are diffed into the admin log
                return addInstance(host, link);
            }));
        }
        SettingsPreset.Applied applied = SettingsCommands.restoring(() -> SettingsPreset.apply(server,
            new SettingsPreset.Plan(id, steps, plan.problems()), actor, "restore", which.getString(), time));
        done += applied.applied();
        host.clearSettingsLoadFailed(); // what it holds now is the restored settings: snapshot it again
        ActivityRegistry.refresh(host);
        host.syncViewers();
        changed(be);
        if (applied.refusal() != null) {
            source.sendFailure(Component.translatable("message.arenas_ld.admin.preset.partial", done,
                steps.size() + (idChange ? 1 : 0) + (nameChange ? 1 : 0), id.toString(), applied.refusal()));
            return done;
        }
        int count = done;
        ArenasLdMod.LOGGER.info("{} restored {} from its {} snapshot ({}) onto {}: {} change(s)", actor, id,
            backup ? "backup" : "latest", time, targetWhere, count);
        // Broadcast to ops, as /data does: a restore shows up in the other admins' chat and the log.
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.restore.done", count, id.toString(),
            targetWhere), true);
        return count;
    }

    private static void change(CommandSourceStack source, String path, String before, String after) {
        source.sendSuccess(() -> Component.translatable("message.arenas_ld.admin.preset.change", path, before, after)
            .withStyle(ChatFormatting.GRAY), false);
    }

    /** The snapshot's instance links the controller lacks, split into those that can be linked and those skipped. */
    private static void instancesToAdd(MinecraftServer server, ActivityHost host, JsonObject meta, List<Link> add,
                                       List<Component> skipped) {
        if (!(meta.get("instances") instanceof JsonArray list)) {
            return;
        }
        List<Link> have = links(host);
        for (JsonElement el : list) {
            if (!(el instanceof JsonObject one)) continue;
            ResourceKey<Level> dim = dimension(text(one, "dimension"));
            BlockPos pos = pos(one.get("pos"));
            if (dim == null || pos == null) continue;
            Link link = new Link(dim, pos);
            if (have.contains(link) || add.contains(link)) continue;
            if (host.asBlockEntity() instanceof DungeonControllerBlockEntity c && c.getInstances().contains(pos)) {
                // A dungeon controller holds one instance per position, whatever the dimension.
                skipped.add(Component.translatable("message.arenas_ld.admin.restore.instance_taken", link.where()));
                continue;
            }
            ServerLevel level = server.getLevel(dim);
            // May load the instance's chunk: a one-off staff action, as instance add does.
            BlockEntity spawner = level == null ? null : level.getBlockEntity(pos);
            Block expected = expectedSpawner(host);
            if (!rightSpawner(host, spawner)) {
                skipped.add(Component.translatable("message.arenas_ld.admin.restore.instance_missing", link.where(),
                    expected.getName()));
                continue;
            }
            add.add(link);
        }
    }

    private static Block expectedSpawner(ActivityHost host) {
        return switch (host.activityType()) {
            case DUNGEON -> BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK;
            case RAID -> BlockRegistry.RAID_BOSS_SPAWNER_BLOCK;
            case ARENA -> BlockRegistry.ARENA_SPAWNER_BLOCK;
        };
    }

    private static boolean rightSpawner(ActivityHost host, @Nullable BlockEntity spawner) {
        return switch (host.activityType()) {
            case DUNGEON -> spawner instanceof DungeonBossSpawnerBlockEntity;
            case RAID -> spawner instanceof RaidBossSpawnerBlockEntity;
            case ARENA -> spawner instanceof ArenaSpawnerBlockEntity;
        };
    }

    private static SettingsCommands.Result addInstance(ActivityHost host, Link link) {
        boolean added = switch (host.asBlockEntity()) {
            case DungeonControllerBlockEntity c -> c.addInstance(link.pos(), link.dimension());
            case RaidControllerBlockEntity c -> c.addInstance(link.pos(), link.dimension());
            case ArenaControllerBlockEntity c -> c.addInstance(link.pos(), link.dimension());
            default -> false;
        };
        // Already linked (by someone else between preview and confirm) is fine: the link is there.
        return new SettingsCommands.Result(null, Component.literal(added ? "added" : "kept"));
    }

    // ── small helpers ────────────────────────────────────────────────────────

    private static String text(JsonObject o, String key) {
        return o.get(key) instanceof JsonElement el && el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static @Nullable ResourceKey<Level> dimension(String raw) {
        ResourceLocation loc = ResourceLocation.tryParse(raw);
        return loc == null || raw.isEmpty() ? null : ResourceKey.create(Registries.DIMENSION, loc);
    }

    private static JsonArray posJson(BlockPos pos) {
        JsonArray a = new JsonArray();
        a.add(pos.getX());
        a.add(pos.getY());
        a.add(pos.getZ());
        return a;
    }

    private static @Nullable BlockPos pos(@Nullable JsonElement el) {
        if (!(el instanceof JsonArray a) || a.size() != 3) {
            return null;
        }
        try {
            return new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** When the snapshot was taken: its own saved_at, or the file time for a hand-made file without one. */
    private static @Nullable Instant savedAt(JsonObject meta, Path file) {
        try {
            return Instant.parse(text(meta, "saved_at"));
        } catch (DateTimeParseException e) {
            try {
                return Files.getLastModifiedTime(file).toInstant();
            } catch (IOException ignored) {
                return null;
            }
        }
    }

    private static Component fileTime(Path file) {
        try {
            return Files.isRegularFile(file)
                ? Component.literal(TIME.format(Files.getLastModifiedTime(file).toInstant()))
                : Component.translatable("message.arenas_ld.admin.restore.none");
        } catch (IOException e) {
            return Component.literal("?");
        }
    }

    private static String age(Instant then) {
        Duration d = Duration.between(then, Instant.now());
        if (d.isNegative()) return "0m";
        if (d.toDays() > 0) return d.toDays() + "d";
        if (d.toHours() > 0) return d.toHours() + "h";
        return d.toMinutes() + "m";
    }
}
