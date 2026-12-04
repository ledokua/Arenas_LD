package net.ledok.arenas_ld.activity;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ProblemInfo;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.RoomInfo;
import net.ledok.arenas_ld.packet.InstanceOverviewPayloads.SpawnerInfo;
import net.ledok.arenas_ld.platform.ArenasEvents;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.ledok.arenas_ld.util.EditChunkTickets;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.RunItemRestrictions;
import net.ledok.arenas_ld.util.SafeSpot;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/**
 * Server side of the Instance Overview (4.48.0): one screen per builder that lists a dungeon instance's rooms with
 * their setup and the checker's problems, edits them from anywhere through the existing editor packets, and jumps to,
 * selects or tests a room. Ops only (permission level 2) on every packet and command.
 *
 * <p><b>Chunks.</b> Nothing here loads a chunk synchronously. On a request the builder takes non-ticking edit tickets
 * ({@link EditChunkTickets}) on the instance: first the boss spawner's chunk, then — as each loads — its rooms', then
 * the rooms' spawners, doors, respawn points, protect position and goal zone (and the entrance). Every read checks
 * {@link BuilderAccess#ready} first (the chunk really present, not only ticketed). The overview is sent once that set is loaded or after {@link #LOAD_TICKS} ticks, whatever
 * is loaded by then (missing rooms say "not loaded"). At most {@link EditChunkTickets#MAX_CHUNKS} chunks are held.
 * Closing the screen keeps the tickets for {@link #CLOSE_GRACE_TICKS} more ticks (each Dungeon Tool click in the
 * instance renews that), so far edits with the tool keep working; logging out releases them at once.
 *
 * <p><b>Live updates.</b> Every edit of a block in the overview (any {@link BuilderAccess#editable} packet, Dungeon
 * Tool clicks) marks the overview dirty; it is rebuilt and sent again at most every {@link #PUSH_INTERVAL_TICKS}
 * ticks, to everyone viewing that instance. A rebuild reads only loaded block entities and the cheap per-room checks;
 * the instance-wide checks (markers, the Start → Final flood fill, entrance) run only on open and the Check button.
 *
 * <p><b>Live edits are allowed</b> while the instance has a run (LeDok 2026-11-28); Go and Test wait for a free
 * instance, because teleporting in must never count as entering a run.
 */
public final class InstanceOverview {
    /** Most ticks to wait for the instance's chunks before sending what is loaded. */
    static final int LOAD_TICKS = 100;
    /** Most ticks to wait for chunks newly linked by an edit. */
    private static final int DIRTY_LOAD_TICKS = 40;
    /** Fewest ticks between two sends of one overview. */
    static final int PUSH_INTERVAL_TICKS = 5;
    /** How long the chunks stay held after the screen closes (2 minutes), renewed by each tool click in it. */
    static final int CLOSE_GRACE_TICKS = 2400;
    /** How far "room here" looks for a dungeon instance (blocks). */
    private static final int ROOM_HERE_RANGE = 256;
    /** How often an open overview renews its edit tickets (1 minute), so reading it never lets them run out. */
    static final int OPEN_REFRESH_TICKS = 1200;
    /** Summon data longer than this (characters) is left out of the overview and edited in the spawner's screen. */
    static final int NBT_INLINE_MAX = 2048;
    /**
     * Most characters of summon data and attribute ids one overview carries in all (about 480 KB of UTF-8 at worst),
     * so the Data packet stays well under the 1 MiB custom-payload limit on any instance. Spawners past it are sent
     * without those details and say so.
     */
    static final int DETAIL_BUDGET_CHARS = 160_000;

    /** One builder's overview: what they look at and what was sent. */
    private static final class View {
        final UUID player;
        final ResourceKey<Level> dimension;
        final BlockPos dbsPos;
        Optional<BlockPos> select;
        boolean open = true;
        boolean ready;
        boolean dirty;
        boolean wantCheck;
        boolean checked;
        boolean sentLoading;
        /** Sends made before every chunk loaded, each followed by one more try (bounded: some may never load). */
        int partialSends;
        long deadline;
        long lastSent = Long.MIN_VALUE / 2;
        long lastRefresh;
        /** Chunks the instance needs beyond {@link EditChunkTickets#MAX_CHUNKS} (0 = all of it fits). */
        int cutChunks;
        int wantedChunks;
        List<ProblemInfo> instanceProblems = List.of();
        /** The boss spawner, its rooms and their spawners: an edit of one of these refreshes the overview. */
        Set<BlockPos> watched = Set.of();

        View(UUID player, ResourceKey<Level> dimension, BlockPos dbsPos) {
            this.player = player;
            this.dimension = dimension;
            this.dbsPos = dbsPos.immutable();
        }

        boolean shows(ResourceKey<Level> dim, BlockPos pos) {
            return dimension.equals(dim) && (dbsPos.equals(pos) || watched.contains(pos));
        }
    }

    /** Where "Back" returns a builder to (not saved; dropped on logout). */
    private record Back(ResourceKey<Level> dimension, Vec3 pos, float yRot, float xRot) {
    }

    private static final Map<UUID, View> VIEWS = new HashMap<>();
    private static final Map<UUID, Back> BACK = new HashMap<>();

    private InstanceOverview() {
    }

    public static void register() {
        ArenasNetwork.registerServerReceiver(InstanceOverviewPayloads.Request.TYPE, (payload, context) ->
            context.execute(() -> request(context.player(), payload.dimension().orElse(null), payload.dbsPos(),
                payload.select(), payload.check(), false)));
        ArenasNetwork.registerServerReceiver(InstanceOverviewPayloads.Close.TYPE, (payload, context) ->
            context.execute(() -> close(context.player(), payload.away())));
        ArenasNetwork.registerServerReceiver(InstanceOverviewPayloads.Action.TYPE, (payload, context) ->
            context.execute(() -> action(context.player(), payload)));
        ArenasNetwork.registerServerReceiver(InstanceOverviewPayloads.CycleToolSpawner.TYPE, (payload, context) ->
            context.execute(() -> cycleToolSpawner(context.player(), payload.forward(), payload.mainHand())));
        ArenasEvents.SERVER_TICK_END.add(InstanceOverview::tick);
        ArenasEvents.SERVER_TICK_END.add(EditChunkTickets::tick);
        ArenasEvents.PLAYER_DISCONNECT.add((player, server) -> onLogout(player));
        ArenasEvents.SERVER_STOPPED.add(server -> clear());
    }

    // ---- requests ----

    /**
     * Opens (or refreshes) {@code player}'s overview of the instance at {@code dbsPos}. {@code dimension} null = the
     * dimension the dungeon controller listing it gives, else the player's own.
     */
    public static void request(ServerPlayer player, @Nullable ResourceKey<Level> dimension, BlockPos dbsPos,
                               Optional<BlockPos> select, boolean check) {
        request(player, dimension, dbsPos, select, check, true);
    }

    /**
     * {@code trusted}: an op typed the position (a command). A client-sent position must be an instance some
     * controller lists, or already loaded, so a packet can never make the server load (or generate) a chunk at an
     * arbitrary spot.
     */
    private static void request(ServerPlayer player, @Nullable ResourceKey<Level> dimension, BlockPos dbsPos,
                                Optional<BlockPos> select, boolean check, boolean trusted) {
        if (!BuilderAccess.canBuild(player)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.room_controller.no_permission")
                .withStyle(ChatFormatting.RED));
            return;
        }
        MinecraftServer server = player.server;
        ResourceKey<Level> dim = dimension != null ? dimension : controllerDimension(server, dbsPos);
        if (dim == null) {
            dim = player.level().dimension();
        }
        ServerLevel level = server.getLevel(dim);
        if (level == null) {
            return;
        }
        if (!trusted && !level.isLoaded(dbsPos) && InstanceCheck.linkedTo(server, dim, dbsPos).isEmpty()) {
            tell(player, Component.translatable("message.arenas_ld.overview.dbs_not_loaded", dbsPos.toShortString()));
            return;
        }
        View old = VIEWS.get(player.getUUID());
        View view = old != null && old.dimension.equals(dim) && old.dbsPos.equals(dbsPos)
            ? old : new View(player.getUUID(), dim, dbsPos);
        view.open = true;
        view.ready = false;
        view.dirty = false;
        view.sentLoading = false;
        view.partialSends = 0;
        view.select = select;
        view.wantCheck = check || view != old;
        view.deadline = server.getTickCount() + (long) LOAD_TICKS;
        view.lastSent = Long.MIN_VALUE / 2;
        view.lastRefresh = server.getTickCount();
        VIEWS.put(player.getUUID(), view);
        process(server, player, view, server.getTickCount());
    }

    /** The screen closed: stop sending; the chunks stay held for a grace period. */
    public static void close(ServerPlayer player) {
        close(player, false);
    }

    /**
     * The screen closed. {@code away}: an editor the overview opened replaced it, so the chunks stay held for
     * {@link EditChunkTickets#MAX_IDLE_TICKS} (that editor's menu renews them through {@link #touched}); else for
     * the short {@link #CLOSE_GRACE_TICKS}.
     */
    public static void close(ServerPlayer player, boolean away) {
        View view = VIEWS.get(player.getUUID());
        if (view != null) {
            view.open = false;
            EditChunkTickets.expireIn(player.server, player.getUUID(),
                away ? EditChunkTickets.MAX_IDLE_TICKS : CLOSE_GRACE_TICKS);
        }
    }

    /**
     * {@code player} uses a block at {@code pos} (an edit through {@link BuilderAccess#editable}, or an editor menu
     * open on it, checked each tick by its {@code stillValid}): when that block is in a chunk their closed overview
     * still holds, the hold lasts at least {@link #CLOSE_GRACE_TICKS} more. Bounded: only chunks already held, and
     * only while the editor stays open or edits keep coming; logging out releases them.
     */
    public static void touched(Player player, BlockPos pos) {
        touched(player, player.level().dimension(), pos);
    }

    /** As {@link #touched(Player, BlockPos)}, for a block in {@code dimension} (an undo can write outside the player's). */
    public static void touched(Player player, ResourceKey<Level> dimension, BlockPos pos) {
        if (!(player instanceof ServerPlayer serverPlayer) || VIEWS.isEmpty()) {
            return;
        }
        View view = VIEWS.get(serverPlayer.getUUID());
        if (view != null && !view.open && EditChunkTickets.holds(serverPlayer.getUUID(),
                new EditChunkTickets.HeldChunk(dimension, new ChunkPos(pos)))) {
            EditChunkTickets.extend(serverPlayer.server, serverPlayer.getUUID(), CLOSE_GRACE_TICKS);
        }
    }

    /**
     * A block is about to be edited or was just edited (editor packets through {@link BuilderAccess#editable}, Dungeon
     * Tool clicks): every open overview showing it is sent again soon.
     */
    public static void changed(@Nullable Level level, BlockPos pos) {
        if (VIEWS.isEmpty() || !(level instanceof ServerLevel serverLevel)) {
            return;
        }
        long now = serverLevel.getServer().getTickCount();
        for (View view : VIEWS.values()) {
            if (view.open && view.ready && view.shows(level.dimension(), pos)) {
                if (!view.dirty) {
                    view.deadline = now + DIRTY_LOAD_TICKS;
                }
                view.dirty = true;
            }
        }
    }

    /** A Dungeon Tool click by {@code player}: refresh overviews, and keep their held chunks a while longer. */
    public static void toolUsed(ServerPlayer player, Level level, BlockPos pos, Optional<BlockPos> source) {
        changed(level, pos);
        source.ifPresent(s -> changed(level, s));
        View view = VIEWS.get(player.getUUID());
        if (view != null && !view.open && EditChunkTickets.isHeld(player.getUUID())
                && (view.shows(level.dimension(), pos) || source.map(s -> view.shows(level.dimension(), s)).orElse(false))) {
            EditChunkTickets.extend(player.server, player.getUUID(), CLOSE_GRACE_TICKS);
        }
    }

    private static void onLogout(ServerPlayer player) {
        VIEWS.remove(player.getUUID());
        BACK.remove(player.getUUID());
        EditChunkTickets.release(player.server, player.getUUID());
    }

    /** Server stopped: forget everything (the tickets went with the levels). */
    public static void clear() {
        VIEWS.clear();
        BACK.clear();
        EditChunkTickets.clear();
    }

    private static void tick(MinecraftServer server) {
        if (VIEWS.isEmpty()) {
            return;
        }
        long now = server.getTickCount();
        for (View view : List.copyOf(VIEWS.values())) {
            ServerPlayer player = server.getPlayerList().getPlayer(view.player);
            if (player == null || (!view.open && !EditChunkTickets.isHeld(view.player))) {
                VIEWS.remove(view.player);
                continue;
            }
            if (view.open && (!view.ready || view.dirty) && now - view.lastSent >= PUSH_INTERVAL_TICKS) {
                process(server, player, view, now);
            } else if (view.open && now - view.lastRefresh >= OPEN_REFRESH_TICKS) {
                // Open and idle (the builder reads or plans): keep the chunks; only a closed view runs out.
                view.lastRefresh = now;
                EditChunkTickets.expireIn(server, view.player, EditChunkTickets.MAX_IDLE_TICKS);
            }
        }
    }

    /** Takes the tickets this view needs; sends the overview once they are loaded (or the wait is over). */
    private static void process(MinecraftServer server, ServerPlayer player, View view, long now) {
        ServerLevel level = server.getLevel(view.dimension);
        if (level == null) {
            VIEWS.remove(view.player);
            return;
        }
        Set<EditChunkTickets.HeldChunk> wanted = wantedChunks(server, level, view.dbsPos);
        EditChunkTickets.hold(server, view.player, wanted);
        view.lastRefresh = now;
        Set<EditChunkTickets.HeldChunk> held = EditChunkTickets.held(view.player);
        view.wantedChunks = wanted.size();
        view.cutChunks = Math.max(0, wanted.size() - held.size());
        // Wait only for the chunks really held: those cut by the cap never load, and waiting on them would leave the
        // screen "loading" forever.
        boolean allLoaded = true;
        for (EditChunkTickets.HeldChunk chunk : held) {
            ServerLevel chunkLevel = server.getLevel(chunk.level());
            // getChunkNow, not hasChunk: hasChunk is true as soon as the ticket is in, while the chunk still loads.
            if (chunkLevel != null && chunkLevel.getChunkSource().getChunkNow(chunk.chunk().x, chunk.chunk().z) == null) {
                allLoaded = false;
                break;
            }
        }
        boolean waiting = !allLoaded && now < view.deadline;
        if (waiting) {
            if (!view.sentLoading && !view.ready) {
                // Something to show at once (the screen opens on it); the full overview follows.
                view.sentLoading = true;
                send(player, view, build(level, view, false, true));
                view.lastSent = now;
            }
            return;
        }
        // The instance-wide check reads block entities directly, so it runs only when the whole instance is loaded.
        boolean fullCheck = view.wantCheck && allLoaded && view.cutChunks == 0;
        InstanceOverviewPayloads.Data data = build(level, view, fullCheck, false);
        view.wantCheck = view.wantCheck && !fullCheck;
        view.ready = true;
        view.dirty = false;
        view.lastSent = now;
        if (!allLoaded && view.partialSends++ < 2) {
            // Sent what was loaded in time: look again once the rest had more time (at most twice).
            view.dirty = true;
            view.deadline = now + LOAD_TICKS;
        }
        // Everyone else looking at the same instance sees the change too (two builders at once).
        for (View other : VIEWS.values()) {
            if (other.open && other.ready && other != view && other.dimension.equals(view.dimension)
                    && other.dbsPos.equals(view.dbsPos)) {
                ServerPlayer viewer = server.getPlayerList().getPlayer(other.player);
                if (viewer != null) {
                    other.watched = view.watched;
                    send(viewer, other, withViewer(data, other));
                    other.dirty = false;
                    other.lastSent = now;
                }
            }
        }
        send(player, view, data);
        view.select = Optional.empty();
    }

    private static InstanceOverviewPayloads.Data withViewer(InstanceOverviewPayloads.Data data, View view) {
        return new InstanceOverviewPayloads.Data(data.dimension(), data.dbsPos(), data.activity(), data.instanceNumber(),
            data.instanceCount(), data.previous(), data.next(), data.held(), data.loading(), data.checked() || view.checked,
            BACK.containsKey(view.player), data.startRoom(), data.finalRoom(), data.rooms(),
            data.checked() ? data.instanceProblems() : view.instanceProblems, Optional.empty());
    }

    private static void send(ServerPlayer player, View view, InstanceOverviewPayloads.Data data) {
        ArenasNetwork.sendToPlayer(player, data);
    }

    // ---- building ----

    /**
     * The chunks the overview reads, from what is loaded now, in priority order (the ticket cap keeps the first
     * ones): the boss spawner's, the entrance, then (once loaded) every room's controller, then each loaded room's
     * spawners, doors, respawn points, protect position and zone corners.
     */
    static Set<EditChunkTickets.HeldChunk> wantedChunks(MinecraftServer server, ServerLevel level, BlockPos dbsPos) {
        Set<EditChunkTickets.HeldChunk> chunks = new LinkedHashSet<>();
        ResourceKey<Level> dim = level.dimension();
        chunks.add(new EditChunkTickets.HeldChunk(dim, new ChunkPos(dbsPos)));
        if (!(BuilderAccess.ifLoaded(level, dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            return chunks;
        }
        BlockPos entrance = dbs.getAbsoluteEntrancePos();
        if (entrance != null && !entrance.equals(dbsPos) && server.getLevel(dbs.getEntranceDimension()) != null) {
            chunks.add(new EditChunkTickets.HeldChunk(dbs.getEntranceDimension(), new ChunkPos(entrance)));
        }
        for (BlockPos roomPos : dbs.getRooms()) {
            chunks.add(new EditChunkTickets.HeldChunk(dim, new ChunkPos(roomPos)));
        }
        for (BlockPos roomPos : dbs.getRooms()) {
            if (!(BuilderAccess.ifLoaded(level, roomPos) instanceof RoomControllerBlockEntity room)) {
                continue;
            }
            List<BlockPos> positions = new ArrayList<>();
            positions.addAll(room.getSpawnerPositions());
            positions.addAll(room.getDoorPositions());
            positions.addAll(room.getRespawnPositions());
            if (room.getProtectPos() != null) {
                positions.add(room.getProtectPos());
            }
            if (room.getZoneCornerA() != null) {
                positions.add(room.getZoneCornerA());
            }
            if (room.getZoneCornerB() != null) {
                positions.add(room.getZoneCornerB());
            }
            for (BlockPos pos : positions) {
                chunks.add(new EditChunkTickets.HeldChunk(dim, new ChunkPos(pos)));
            }
        }
        return chunks;
    }

    /** The overview from the loaded block entities only. {@code fullCheck} also runs the instance-wide checks. */
    private static InstanceOverviewPayloads.Data build(ServerLevel level, View view, boolean fullCheck, boolean loading) {
        MinecraftServer server = level.getServer();
        BlockPos dbsPos = view.dbsPos;
        ResourceKey<Level> dim = level.dimension();
        List<ResourceLocation> owners = InstanceCheck.linkedTo(server, dim, dbsPos);
        DungeonControllerBlockEntity controller = controllerOf(server, owners);
        int number = 0;
        int count = 0;
        Optional<BlockPos> previous = Optional.empty();
        Optional<BlockPos> next = Optional.empty();
        boolean held = false;
        if (controller != null) {
            List<BlockPos> instances = controller.getInstances();
            count = instances.size();
            int index = instances.indexOf(dbsPos);
            number = index + 1;
            if (index > 0) {
                previous = Optional.of(instances.get(index - 1));
            }
            if (index >= 0 && index < instances.size() - 1) {
                next = Optional.of(instances.get(index + 1));
            }
            held = controller.holdsInstance(new InstanceKey(dim, dbsPos));
        }

        List<RoomInfo> rooms = new ArrayList<>();
        Set<BlockPos> watched = new HashSet<>();
        watched.add(dbsPos);
        Optional<BlockPos> start = Optional.empty();
        Optional<BlockPos> fin = Optional.empty();
        List<ProblemInfo> instanceProblems = new ArrayList<>();
        BlockEntity dbsBe = BuilderAccess.ifLoaded(level, dbsPos);
        if (dbsBe instanceof DungeonBossSpawnerBlockEntity dbs) {
            start = Optional.ofNullable(dbs.getAbsoluteStartRoomPos());
            fin = Optional.ofNullable(dbs.getAbsoluteFinalRoomPos());
            List<BlockPos> roomPositions = dbs.getRooms();
            int[] budget = {DETAIL_BUDGET_CHARS};
            for (int i = 0; i < roomPositions.size(); i++) {
                BlockPos roomPos = roomPositions.get(i).immutable();
                watched.add(roomPos);
                rooms.add(roomInfo(level, roomPos, i, watched, budget));
            }
            if (view.cutChunks > 0) {
                instanceProblems.add(new ProblemInfo(false, Component.translatable("message.arenas_ld.overview.too_big",
                    view.wantedChunks, EditChunkTickets.MAX_CHUNKS), InstanceCheck.Kind.OTHER.ordinal(), Optional.empty()));
            }
            if (fullCheck) {
                InstanceCheck.Report report = InstanceCheck.check(level, dbsPos);
                List<ProblemInfo> found = new ArrayList<>();
                if (report != null) {
                    for (InstanceCheck.Problem problem : report.problems()) {
                        if (problem.room() == null) {
                            found.add(info(problem));
                        }
                    }
                }
                view.instanceProblems = List.copyOf(found);
                view.checked = true;
            }
            instanceProblems.addAll(view.instanceProblems);
        } else {
            instanceProblems.add(new ProblemInfo(true, BuilderAccess.ready(level, dbsPos)
                ? Component.translatable("message.arenas_ld.overview.not_dbs", dbsPos.toShortString())
                : Component.translatable("message.arenas_ld.overview.dbs_not_loaded", dbsPos.toShortString()),
                InstanceCheck.Kind.OTHER.ordinal(), Optional.of(dbsPos)));
        }
        view.watched = Set.copyOf(watched);
        return new InstanceOverviewPayloads.Data(dim, dbsPos,
            owners.size() == 1 ? Optional.of(owners.getFirst()) : Optional.empty(), number, count, previous, next, held,
            loading, view.checked, BACK.containsKey(view.player), start, fin, List.copyOf(rooms),
            List.copyOf(instanceProblems), view.select);
    }

    private static RoomInfo roomInfo(ServerLevel level, BlockPos roomPos, int index, Set<BlockPos> watched, int[] budget) {
        if (!BuilderAccess.ready(level, roomPos)) {
            return new RoomInfo(roomPos, false, "", RoomObjectiveConfig.DEFAULT, 0, 0, false, false, List.of(), List.of());
        }
        if (!(level.getBlockEntity(roomPos) instanceof RoomControllerBlockEntity room)) {
            ProblemInfo missing = new ProblemInfo(true, Component.translatable("message.arenas_ld.instance.room_missing",
                index + 1, roomPos.toShortString()), InstanceCheck.Kind.ROOM_MISSING.ordinal(), Optional.of(roomPos));
            return new RoomInfo(roomPos, true, "", RoomObjectiveConfig.DEFAULT, 0, 0, false, false, List.of(),
                List.of(missing));
        }
        List<SpawnerInfo> spawners = new ArrayList<>();
        for (BlockPos spawnerPos : room.getSpawnerPositions()) {
            watched.add(spawnerPos.immutable());
            spawners.add(spawnerInfo(level, spawnerPos, budget));
        }
        List<InstanceCheck.Problem> problems = new ArrayList<>();
        InstanceCheck.checkRoom(level, room, InstanceCheck.roomLabel(room, index), true, problems);
        problems.sort(Comparator.comparing(InstanceCheck.Problem::severity));
        List<ProblemInfo> infos = new ArrayList<>();
        for (InstanceCheck.Problem problem : problems) {
            infos.add(info(problem));
        }
        RoomObjectiveConfig objective = room.getObjective();
        return new RoomInfo(roomPos, true, room.getRoomName(), objective, room.getDoorPositions().size(),
            room.getRespawnPositions().size(), objective.protectOffset().isPresent(), !room.getRoomReward().isEmpty(),
            List.copyOf(spawners), List.copyOf(infos));
    }

    /**
     * One spawner for the overview. {@code budget} (characters of summon data and attribute ids left for this
     * overview) shrinks with each spawner; summon data over {@link #NBT_INLINE_MAX}, and details past the budget,
     * are left out and flagged.
     */
    static SpawnerInfo spawnerInfo(ServerLevel level, BlockPos pos, int[] budget) {
        BlockEntity be = BuilderAccess.ifLoaded(level, pos);
        EntityDefinition def;
        String name = "";
        boolean boss;
        if (be instanceof MobSpawnerBlockEntity spawner) {
            def = spawner.getEntityDefinition();
            name = spawner.getSpawnerName();
            boss = false;
        } else if (be instanceof DungeonBossSpawnerBlockEntity dbs) {
            def = dbs.getEntityDefinition();
            boss = true;
        } else {
            // Not loaded, or loaded with no spawner left there (broken: the row offers unlink, not "go load it").
            boolean missing = BuilderAccess.ready(level, pos);
            return new SpawnerInfo(pos.immutable(), false, false, "", "", 0, 0, 0, List.of(), false, "", 100, missing,
                false, false, 0);
        }
        String nbt = def.nbt() == null ? "" : def.nbt();
        boolean nbtOmitted = nbt.length() > NBT_INLINE_MAX || nbt.length() > budget[0];
        if (nbtOmitted) {
            nbt = "";
        } else {
            budget[0] -= nbt.length();
        }
        List<net.ledok.arenas_ld.util.AttributeData> attributes = def.attributes();
        int attributeCost = 0;
        for (net.ledok.arenas_ld.util.AttributeData attribute : attributes) {
            attributeCost += attribute.id().length() + 16;
        }
        boolean attributesOmitted = attributes.size() > 256 || attributeCost > budget[0];
        if (attributesOmitted) {
            attributes = List.of();
        } else {
            budget[0] -= attributeCost;
        }
        return new SpawnerInfo(pos.immutable(), true, boss, cut(name, 256), cut(def.mobId(), 256), def.spawnCount(),
            def.wave(), def.spawnOffsets().size(), attributes, hasEquipment(def.equipment()), nbt,
            def.splitStrength(), false, nbtOmitted, attributesOmitted, def.attributes().size());
    }

    private static boolean hasEquipment(@Nullable EquipmentData equipment) {
        if (equipment == null) {
            return false;
        }
        for (ItemStack stack : equipment.items) {
            if (stack != null && !stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static String cut(@Nullable String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static ProblemInfo info(InstanceCheck.Problem problem) {
        return new ProblemInfo(problem.severity() == InstanceCheck.Severity.ERROR, problem.message(),
            problem.kind().ordinal(), Optional.ofNullable(problem.target()));
    }

    // ---- actions ----

    private static void action(ServerPlayer player, Action action) {
        if (!BuilderAccess.canBuild(player)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.room_controller.no_permission")
                .withStyle(ChatFormatting.RED));
            return;
        }
        if (action.kind() == InstanceOverviewPayloads.ActionKind.BACK) {
            back(player);
            return;
        }
        ServerLevel level = player.server.getLevel(action.dimension());
        if (level == null) {
            return;
        }
        if (!(BuilderAccess.ifLoaded(level, action.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs)) {
            tell(player, Component.translatable("message.arenas_ld.overview.dbs_not_loaded", action.dbsPos().toShortString()));
            return;
        }
        if (!dbs.getRooms().contains(action.room())) {
            tell(player, Component.translatable("message.arenas_ld.overview.not_in_instance", action.room().toShortString()));
            return;
        }
        switch (action.kind()) {
            case SELECT -> select(player, level, action.room(), action.target(), action.mode(), true);
            case GO -> go(player, level, dbs, action.room(), action.target());
            case TEST -> test(player, level, dbs, action.room());
            default -> {
            }
        }
    }

    /**
     * Makes {@code roomPos} the source of the Dungeon Tool in {@code player}'s hand (main hand first), with
     * {@code target} as its acting spawner when it is one of the room's, in tool mode {@code mode} (-1 keeps it).
     * The selection overlay then draws the room from any distance. Returns whether a tool was there.
     */
    static boolean select(ServerPlayer player, ServerLevel level, BlockPos roomPos, Optional<BlockPos> target, int mode,
                          boolean tellMissingTool) {
        InteractionHand hand = player.getMainHandItem().getItem() instanceof DungeonToolItem ? InteractionHand.MAIN_HAND
            : player.getOffhandItem().getItem() instanceof DungeonToolItem ? InteractionHand.OFF_HAND : null;
        if (hand == null) {
            if (tellMissingTool) {
                tell(player, Component.translatable("message.arenas_ld.overview.need_tool"));
            }
            return false;
        }
        if (!(BuilderAccess.ifLoaded(level, roomPos) instanceof RoomControllerBlockEntity room)) {
            tell(player, Component.translatable("message.arenas_ld.builder.not_loaded", roomPos.toShortString()));
            return true;
        }
        ItemStack stack = player.getItemInHand(hand);
        DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
        DungeonToolItem.Mode[] modes = DungeonToolItem.Mode.values();
        int copy = DungeonToolItem.Mode.COPY_SETTINGS.ordinal();
        int newMode = mode >= 0 && mode < modes.length && mode != copy ? mode : data.mode();
        if (newMode == copy) {
            // Never make the selected room the Copy settings source: the next right-click on a room would paste it,
            // with no undo. Selecting from the overview switches such a tool to Link mode first.
            newMode = DungeonToolItem.Mode.LINK.ordinal();
        }
        data = data.switchMode(newMode, copy).withSource(roomPos.immutable(), level.dimension());
        if (target.isPresent() && room.getSpawnerPositions().contains(target.get())) {
            data = data.withSpawner(target.get().immutable());
        }
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data);
        DungeonToolItem.syncFarSource(player, stack);
        DungeonToolItem.tell(player, Component.translatable("message.arenas_ld.overview.selected",
            DungeonToolItem.selectedMode(data).getName()), room);
        return true;
    }

    /** Go: teleport to the room's respawn point nearest {@code target} (else onto the controller), then select it. */
    private static void go(ServerPlayer player, ServerLevel level, DungeonBossSpawnerBlockEntity dbs, BlockPos roomPos,
                           Optional<BlockPos> target) {
        if (BusyStateCompat.isBusy(player.getUUID()) || RunItemRestrictions.isPlayerInRun(player)) {
            tell(player, Component.translatable("message.arenas_ld.overview.go_busy"));
            return;
        }
        DungeonControllerBlockEntity controller = controllerOf(player.server,
            InstanceCheck.linkedTo(player.server, level.dimension(), dbs.getBlockPos()));
        if (controller != null && controller.holdsInstance(new InstanceKey(level.dimension(), dbs.getBlockPos()))) {
            tell(player, Component.translatable("message.arenas_ld.overview.go_held"));
            return;
        }
        if (!(BuilderAccess.ifLoaded(level, roomPos) instanceof RoomControllerBlockEntity room)) {
            tell(player, Component.translatable("message.arenas_ld.builder.not_loaded", roomPos.toShortString()));
            return;
        }
        BlockPos spot = safeSpot(level, room, target.orElse(roomPos));
        if (spot == null) {
            tell(player, Component.translatable("message.arenas_ld.overview.go_no_spot"));
            return;
        }
        BACK.putIfAbsent(player.getUUID(), new Back(player.level().dimension(), player.position(), player.getYRot(),
            player.getXRot()));
        player.teleportTo(level, spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, player.getYRot(), player.getXRot());
        select(player, level, roomPos, target, -1, false);
        player.sendSystemMessage(Component.translatable("message.arenas_ld.overview.went",
            room.getRoomName().isBlank() ? roomPos.toShortString() : room.getRoomName())
            .withStyle(ChatFormatting.GRAY));
    }

    /** Respawn points nearest {@code near} first, then the top of the controller; only loaded, free spots. */
    private static @Nullable BlockPos safeSpot(ServerLevel level, RoomControllerBlockEntity room, BlockPos near) {
        List<BlockPos> candidates = new ArrayList<>(room.getRespawnPositions());
        candidates.sort(Comparator.comparingDouble(pos -> pos.distSqr(near)));
        candidates.add(room.getBlockPos().above());
        if (!near.equals(room.getBlockPos())) {
            candidates.add(near.above());
        }
        for (BlockPos pos : candidates) {
            if (level.isInWorldBounds(pos) && BuilderAccess.ready(level, pos) && BuilderAccess.ready(level, pos.above())
                    && BuilderAccess.ready(level, pos.below()) && SafeSpot.fits(level, pos)) {
                return pos;
            }
        }
        return null;
    }

    private static void back(ServerPlayer player) {
        Back back = BACK.remove(player.getUUID());
        ServerLevel level = back == null ? null : player.server.getLevel(back.dimension());
        if (level == null) {
            tell(player, Component.translatable("message.arenas_ld.overview.no_back"));
            return;
        }
        if (BusyStateCompat.isBusy(player.getUUID()) || RunItemRestrictions.isPlayerInRun(player)) {
            BACK.put(player.getUUID(), back);
            tell(player, Component.translatable("message.arenas_ld.overview.go_busy"));
            return;
        }
        // The saved spot is where the builder stood, so its chunk loads like any teleport target.
        player.teleportTo(level, back.pos().x, back.pos().y, back.pos().z, back.yRot(), back.xRot());
        tell(player, Component.translatable("message.arenas_ld.overview.went_back"));
        View view = VIEWS.get(player.getUUID());
        if (view != null && view.open) {
            view.dirty = true; // the Back button goes away
            view.deadline = player.server.getTickCount();
        }
    }

    /** Test: a solo run of this room in the free instance, as {@code /arenasld instance test room}. */
    private static void test(ServerPlayer player, ServerLevel level, DungeonBossSpawnerBlockEntity dbs, BlockPos roomPos) {
        DungeonControllerBlockEntity controller = controllerOf(player.server,
            InstanceCheck.linkedTo(player.server, level.dimension(), dbs.getBlockPos()));
        int number = dbs.getRooms().indexOf(roomPos) + 1;
        boolean started = controller != null && number > 0
            && net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle.testRoom(player, level, controller, dbs.getBlockPos(), number);
        player.sendSystemMessage(started
            ? Component.translatableWithFallback("message.arenas_ld.instance.test_started",
                "Test run started. Rewards and rankings are disabled.").withStyle(ChatFormatting.GREEN)
            : Component.translatableWithFallback("message.arenas_ld.instance.test_failed",
                "Test run could not start. Choose a valid room or wave in a free instance.").withStyle(ChatFormatting.RED));
    }

    /**
     * Alt+scroll with the Dungeon Tool (4.48.0): the selected room's next (or previous) linked spawner becomes the
     * acting spawner, without opening a screen, and the tool switches to Mob spawn position mode (as picking a
     * spawner in the tool screen does), so the next click places a spawn spot for it. In Copy settings mode the
     * tool's source is a copy source, not a room being set up, so nothing is cycled.
     */
    private static void cycleToolSpawner(ServerPlayer player, boolean forward, boolean mainHand) {
        if (!BuilderAccess.canBuild(player)) {
            return;
        }
        ItemStack stack = mainHand ? player.getMainHandItem() : player.getOffhandItem();
        if (!(stack.getItem() instanceof DungeonToolItem)) {
            return;
        }
        DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
        RoomControllerBlockEntity room = data.mode() == DungeonToolItem.Mode.COPY_SETTINGS.ordinal() ? null
            : DungeonToolItem.sourceRoom(player.level(), data);
        if (room == null) {
            DungeonToolItem.tell(player, Component.translatable("message.arenas_ld.overview.cycle_no_room"));
            return;
        }
        List<BlockPos> spawners = room.getSpawnerPositions();
        if (spawners.isEmpty()) {
            DungeonToolItem.tell(player, Component.translatable("screen.arenas_ld.dungeon_tool.no_spawners"), room);
            return;
        }
        int index = data.spawnerPos().map(spawners::indexOf).orElse(-1);
        int nextIndex = index < 0 ? (forward ? 0 : spawners.size() - 1)
            : Math.floorMod(index + (forward ? 1 : -1), spawners.size());
        BlockPos next = spawners.get(nextIndex).immutable();
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withSpawner(next)
            .withMode(DungeonToolItem.Mode.MOB_SPAWN_POSITION.ordinal()));
        DungeonToolItem.syncFarSource(player, stack);
        DungeonToolItem.tell(player, Component.translatable("message.arenas_ld.overview.cycled",
            spawnerLabel(player.level(), next), nextIndex + 1, spawners.size()), room);
    }

    private static Component spawnerLabel(Level level, BlockPos pos) {
        BlockEntity be = BuilderAccess.ifLoaded(level, pos);
        if (be instanceof MobSpawnerBlockEntity spawner) {
            if (!spawner.getSpawnerName().isBlank()) {
                return Component.literal(spawner.getSpawnerName());
            }
            return Component.literal(spawner.getEntityDefinition().mobId());
        }
        if (be instanceof DungeonBossSpawnerBlockEntity) {
            return Component.translatable("screen.arenas_ld.dungeon_tool.boss_spawner", pos.toShortString());
        }
        return Component.literal(pos.toShortString());
    }

    // ---- lookups ----

    /** The single dungeon controller among {@code owners}, or null (none, several, not loaded, not a dungeon). */
    private static @Nullable DungeonControllerBlockEntity controllerOf(MinecraftServer server, List<ResourceLocation> owners) {
        if (owners.size() != 1) {
            return null;
        }
        ActivityHost host = ActivityRegistry.resolve(server, owners.getFirst());
        return host != null && host.asBlockEntity() instanceof DungeonControllerBlockEntity controller ? controller : null;
    }

    /** The dimension a loaded dungeon controller gives the instance at {@code pos}, or null. Loads nothing. */
    private static @Nullable ResourceKey<Level> controllerDimension(MinecraftServer server, BlockPos pos) {
        for (var entry : ActivityRegistry.knownControllers(server)) {
            ServerLevel level = server.getLevel(entry.dimension());
            if (level != null && BuilderAccess.ifLoaded(level, entry.pos()) instanceof DungeonControllerBlockEntity c
                    && c.getInstances().contains(pos)) {
                return c.getInstanceDimension(pos);
            }
        }
        return null;
    }

    private static void tell(ServerPlayer player, Component message) {
        player.displayClientMessage(Component.empty().append(message).withStyle(ChatFormatting.YELLOW), true);
    }

    // ---- commands ----

    /** {@code /arenasld instance rooms <activity> [number]} and {@code rooms at <pos> [dimension]}. */
    public static LiteralArgumentBuilder<CommandSourceStack> roomsNode() {
        return literal("rooms")
            .then(literal("at")
                .then(argument("pos", BlockPosArgument.blockPos())
                    .executes(ctx -> openAt(ctx, ctx.getSource().getLevel()))
                    .then(argument("dimension", DimensionArgument.dimension())
                        .executes(ctx -> openAt(ctx, DimensionArgument.getDimension(ctx, "dimension"))))))
            .then(argument("activity", ResourceLocationArgument.id())
                .suggests(InstanceCommands.ACTIVITY_IDS)
                .executes(ctx -> openActivity(ctx, 1))
                .then(argument("number", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                    .executes(ctx -> openActivity(ctx,
                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "number")))));
    }

    /** {@code /arenasld room here|back|undo} (op level 2). */
    public static LiteralArgumentBuilder<CommandSourceStack> roomNode() {
        return literal("room")
            .requires(source -> source.hasPermission(2))
            .then(literal("here").executes(InstanceOverview::roomHere))
            .then(net.ledok.arenas_ld.dungeon.setup.BuilderSetup.undoNode())
            .then(literal("back").executes(ctx -> {
                back(ctx.getSource().getPlayerOrException());
                return 1;
            }));
    }

    private static int openAt(CommandContext<CommandSourceStack> ctx, ServerLevel level) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        request(player, level.dimension(), BlockPosArgument.getBlockPos(ctx, "pos"), Optional.empty(), true);
        return 1;
    }

    private static int openActivity(CommandContext<CommandSourceStack> ctx, int number) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "activity");
        ActivityHost host = ActivityRegistry.resolve(source.getServer(), id);
        if (host == null) {
            source.sendFailure(Component.translatable("message.arenas_ld.activity.unknown", id.toString()));
            return 0;
        }
        if (!(host.asBlockEntity() instanceof DungeonControllerBlockEntity controller)) {
            source.sendFailure(Component.translatable("message.arenas_ld.overview.dungeons_only", id.toString()));
            return 0;
        }
        List<BlockPos> instances = controller.getInstances();
        if (instances.isEmpty()) {
            source.sendFailure(Component.translatable("message.arenas_ld.instance.none", id.toString()));
            return 0;
        }
        if (number > instances.size()) {
            source.sendFailure(Component.translatable("message.arenas_ld.overview.no_such_instance", number, instances.size()));
            return 0;
        }
        BlockPos pos = instances.get(number - 1);
        request(player, controller.getInstanceDimension(pos), pos, Optional.empty(), true);
        return 1;
    }

    /**
     * {@code /arenasld room here}: the overview of the dungeon instance around the player, with the room they stand in
     * (or the nearest one) selected, and selected on a held Dungeon Tool. Reads only loaded chunks (the player is
     * there) and a cheap box per room, no flood fill.
     */
    private static int roomHere(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = player.serverLevel();
        BlockPos at = player.blockPosition();
        BlockPos bestDbs = null;
        BlockPos bestRoom = null;
        double bestScore = Double.MAX_VALUE;
        for (var entry : ActivityRegistry.knownControllers(player.server)) {
            ServerLevel controllerLevel = player.server.getLevel(entry.dimension());
            if (controllerLevel == null
                    || !(BuilderAccess.ifLoaded(controllerLevel, entry.pos()) instanceof DungeonControllerBlockEntity controller)) {
                continue;
            }
            for (BlockPos dbsPos : controller.getInstances()) {
                if (!controller.getInstanceDimension(dbsPos).equals(level.dimension())
                        || dbsPos.distManhattan(at) > ROOM_HERE_RANGE * 3
                        || !(BuilderAccess.ifLoaded(level, dbsPos) instanceof DungeonBossSpawnerBlockEntity dbs)) {
                    continue;
                }
                for (BlockPos roomPos : dbs.getRooms()) {
                    if (!(BuilderAccess.ifLoaded(level, roomPos) instanceof RoomControllerBlockEntity room)) {
                        continue;
                    }
                    AABB box = roomBox(room);
                    double score;
                    if (box.contains(Vec3.atCenterOf(at))) {
                        score = box.getSize(); // inside: the smallest room wins
                    } else {
                        double dist = Math.sqrt(roomPos.distSqr(at));
                        if (dist > 16) {
                            continue;
                        }
                        score = 1_000_000 + dist; // only near a controller: after every room we stand in
                    }
                    if (score < bestScore) {
                        bestScore = score;
                        bestDbs = dbsPos;
                        bestRoom = roomPos;
                    }
                }
            }
        }
        if (bestDbs == null) {
            ctx.getSource().sendFailure(Component.translatable("message.arenas_ld.overview.no_room_here"));
            return 0;
        }
        select(player, level, bestRoom, Optional.empty(), -1, false);
        request(player, level.dimension(), bestDbs, Optional.of(bestRoom), true);
        return 1;
    }

    /** A cheap box around a room: controller, spawners, respawn points, doors, protect position and zone, plus 2. */
    private static AABB roomBox(RoomControllerBlockEntity room) {
        BlockPos c = room.getBlockPos();
        int minX = c.getX(), minY = c.getY(), minZ = c.getZ(), maxX = minX, maxY = minY, maxZ = minZ;
        List<BlockPos> points = new ArrayList<>();
        points.addAll(room.getSpawnerPositions());
        points.addAll(room.getRespawnPositions());
        points.addAll(room.getDoorPositions());
        if (room.getProtectPos() != null) {
            points.add(room.getProtectPos());
        }
        if (room.getZoneCornerA() != null) {
            points.add(room.getZoneCornerA());
        }
        if (room.getZoneCornerB() != null) {
            points.add(room.getZoneCornerB());
        }
        for (BlockPos p : points) {
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
            maxX = Math.max(maxX, p.getX());
            maxY = Math.max(maxY, p.getY());
            maxZ = Math.max(maxZ, p.getZ());
        }
        return new AABB(minX - 2, minY - 2, minZ - 2, maxX + 3, maxY + 3, maxZ + 3);
    }
}
