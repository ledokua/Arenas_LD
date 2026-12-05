package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.util.BrokenSave;
import net.ledok.arenas_ld.util.SafeSpot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks one instance (a Dungeon Boss Spawner, Raid Boss Spawner or Arena Spawner and everything
 * linked to it): every link points at the right block, the entrance and respawn points are free,
 * and which controllers list it. Made for copies pasted with WorldEdit or Axiom: every link inside
 * an instance is an offset from its own block, so a paste keeps them, but an entrance in another
 * dimension keeps the same offset there, which is rarely the right spot.
 *
 * <p>Loads the chunks it looks at, so it is an admin command, not something to run every tick.
 */
public final class InstanceCheck {
    private InstanceCheck() {
    }

    public enum Severity { ERROR, WARNING }

    /**
     * What a problem is about, so the Instance Overview (4.48.0) can offer the right fix (a Dungeon Tool mode, an
     * unlink) without parsing the text. Chat output does not use it.
     */
    public enum Kind {
        OTHER, ROOM_MISSING, SPAWNER_MISSING, DOOR_MISSING, RESPAWN_MISSING, RESPAWN_BLOCKED, ZONE_MISSING, BROKEN_SAVE
    }

    /**
     * One finding. {@code room} is the Room Controller it belongs to (null for instance-wide problems) and
     * {@code target} the block it points at (a missing spawner, a blocked respawn point), both for the Instance
     * Overview; the chat check prints only the message.
     */
    public record Problem(Severity severity, Component message, @Nullable BlockPos room, @Nullable BlockPos target,
                          Kind kind) {
        public Problem(Severity severity, Component message) {
            this(severity, message, null, null, Kind.OTHER);
        }
    }

    /** What was checked, the problems found and the activities whose controller lists this instance. */
    public record Report(Component what, BlockPos pos, ResourceKey<Level> dimension, Component summary,
                         List<Problem> problems, List<ResourceLocation> linkedTo, @Nullable String testKind) {
        public long errors() {
            return problems.stream().filter(p -> p.severity() == Severity.ERROR).count();
        }
    }

    /** Checks the instance block at {@code pos}; null when no instance block is there. */
    public static @Nullable Report check(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof DungeonBossSpawnerBlockEntity dbs) {
            return checkDungeon(level, pos, dbs);
        }
        if (be instanceof RaidBossSpawnerBlockEntity raid) {
            if (raid.getRaidFileId() != null) {
                return checkFileRaid(level, pos, raid, raid.getRaidFileId());
            }
            return checkSpawner(level, pos, be, raid.getEntranceDimension(), raid.getAbsoluteEntrancePos(),
                raid.getRespawnPointOffsets());
        }
        if (be instanceof ArenaSpawnerBlockEntity arena) {
            return checkSpawner(level, pos, be, arena.getEntranceDimension(), arena.getAbsoluteEntrancePos(),
                arena.getRespawnPointOffsets());
        }
        return null;
    }

    /** Raid and arena spawners: the fight is at the spawner, so the entrance must share its dimension. */
    private static Report checkSpawner(ServerLevel level, BlockPos pos, BlockEntity be, ResourceKey<Level> entranceDimension,
                                       BlockPos entrance, List<BlockPos> respawnOffsets) {
        List<Problem> problems = new ArrayList<>();
        ServerLevel entranceLevel = checkEntrance(level, pos, entranceDimension, entrance, true, problems);
        if (be instanceof ArenaSpawnerBlockEntity arena) checkArenaWaves(level, arena, problems);
        // Their respawn points are used in the entrance's dimension.
        int respawns = checkRespawns(entranceLevel != null ? entranceLevel : level, pos, respawnOffsets, problems);
        return report(level, pos, be, Component.translatable("message.arenas_ld.instance.summary_spawner", respawns),
            problems);
    }

    private static Report checkDungeon(ServerLevel level, BlockPos pos, DungeonBossSpawnerBlockEntity dbs) {
        if (dbs.getDungeonFileId() != null) {
            return checkFileDungeon(level, pos, dbs, dbs.getDungeonFileId());
        }
        List<Problem> problems = new ArrayList<>();
        List<BlockPos> rooms = dbs.getRooms();
        if (rooms.isEmpty()) {
            problems.add(error("message.arenas_ld.instance.no_rooms"));
        }
        int spawners = 0;
        int doors = 0;
        int respawns = 0;
        for (int i = 0; i < rooms.size(); i++) {
            BlockPos roomPos = rooms.get(i);
            if (!(level.getBlockEntity(roomPos) instanceof RoomControllerBlockEntity room)) {
                problems.add(new Problem(Severity.ERROR, Component.translatable("message.arenas_ld.instance.room_missing",
                    i + 1, roomPos.toShortString()), roomPos.immutable(), roomPos.immutable(), Kind.ROOM_MISSING));
                continue;
            }
            spawners += room.getSpawnerPositions().size();
            doors += room.getDoorPositions().size();
            respawns += room.getRespawnPositions().size();
            checkRoom(level, room, roomLabel(room, i), false, problems);
        }

        BlockPos start = dbs.getAbsoluteStartRoomPos();
        BlockPos fin = dbs.getAbsoluteFinalRoomPos();
        if (start != null || fin != null) {
            if (start == null || fin == null) {
                problems.add(error("message.arenas_ld.instance.markers_incomplete"));
            }
            boolean startIsRoom = start != null && rooms.contains(start);
            if (start != null && !startIsRoom) {
                problems.add(error("message.arenas_ld.instance.marker_not_room",
                    Component.translatable("message.arenas_ld.instance.marker_start"), start.toShortString()));
            }
            if (fin != null && !rooms.contains(fin)) {
                problems.add(error("message.arenas_ld.instance.marker_not_room",
                    Component.translatable("message.arenas_ld.instance.marker_final"), fin.toShortString()));
            }
            if (startIsRoom && level.getBlockEntity(start) instanceof RoomControllerBlockEntity) {
                RoomGraph graph = RoomGraph.build(level, dbs);
                boolean hasWayIn = graph.doorsOf(start).stream().anyMatch(door -> door.partnerOf(start) == null
                    && level.getBlockState(door.anchor()).getBlock() instanceof PhaseBlock);
                if (fin != null && rooms.contains(fin) && !graph.canReach(level, start, fin)) {
                    problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                        "message.arenas_ld.instance.final_unreachable", "No connected path from the Start room to the Final room.")));
                }
                if (!hasWayIn) {
                    problems.add(error("message.arenas_ld.instance.start_no_way_in"));
                }
            }
        }

        // A dungeon's entrance may be in another dimension: only a warning (a copy keeps the same offset there).
        checkEntrance(level, pos, dbs.getEntranceDimension(), dbs.getAbsoluteEntrancePos(), false, problems);
        return report(level, pos, dbs,
            Component.translatable("message.arenas_ld.instance.summary_dungeon", rooms.size(), spawners, doors, respawns),
            problems);
    }

    /**
     * A dungeon linked to a dungeon file (4.53.0): the file's world checks at this instance (its doors, spawns and
     * respawn points; see DungeonFileCheck), and the entrance. Linked Room Controllers are not checked: runs ignore them.
     */
    private static Report checkFileDungeon(ServerLevel level, BlockPos pos, DungeonBossSpawnerBlockEntity dbs,
                                           net.minecraft.resources.ResourceLocation id) {
        List<Problem> problems = new ArrayList<>();
        var entry = net.ledok.arenas_ld.dungeon.file.DungeonFiles.get(id);
        int rooms = 0;
        if (entry == null || !entry.ok()) {
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.dungeon.file_missing",
                "This dungeon's file %s isn't loaded (see /arenasld dungeon list).", id.toString())));
        } else {
            rooms = entry.file().rooms().size();
            var report = new net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Report();
            net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.checkInstance(entry.file(), level, pos, 1, report);
            for (var issue : report.issues()) {
                if (issue.severity() == net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Severity.NOTE) {
                    continue;
                }
                problems.add(new Problem(issue.severity() == net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Severity.ERROR
                    ? Severity.ERROR : Severity.WARNING, Component.translatableWithFallback(
                    "message.arenas_ld.dungeon_file." + issue.code(), issue.english(), issue.args().toArray())));
            }
        }
        checkEntrance(level, pos, dbs.getEntranceDimension(), dbs.getAbsoluteEntrancePos(), false, problems);
        return report(level, pos, dbs, Component.translatableWithFallback("message.arenas_ld.instance.summary_file",
            "Dungeon file %s, %s rooms", id.toString(), rooms), problems);
    }

    /**
     * A raid linked to a raid file (4.56.0): the file's world checks at this instance (entrance, boss spot and respawn
     * points; see RaidFileCheck). The spawner's own setup is not checked: runs ignore it.
     */
    private static Report checkFileRaid(ServerLevel level, BlockPos pos, RaidBossSpawnerBlockEntity raid,
                                        ResourceLocation id) {
        List<Problem> problems = new ArrayList<>();
        var entry = net.ledok.arenas_ld.raid.file.RaidFiles.FILES.get(id);
        if (entry == null || !entry.ok()) {
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.raid.file_missing",
                "This raid's file %s isn't loaded (see /arenasld raid list).", id.toString())));
        } else {
            var report = new net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Report();
            net.ledok.arenas_ld.raid.file.RaidFileCheck.checkInstance(entry.file(), level, pos, 1, report);
            for (var issue : report.issues()) {
                if (issue.severity() == net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Severity.NOTE) {
                    continue;
                }
                problems.add(new Problem(issue.severity() == net.ledok.arenas_ld.dungeon.file.DungeonFileCheck.Severity.ERROR
                    ? Severity.ERROR : Severity.WARNING, Component.translatableWithFallback(
                    "message.arenas_ld.dungeon_file." + issue.code(), issue.english(), issue.args().toArray())));
            }
        }
        return report(level, pos, raid, Component.translatableWithFallback("message.arenas_ld.instance.summary_raid_file",
            "Raid file %s", id.toString()), problems);
    }

    /** How problems name a room: its builder-given name, else "#index" (1-based). */
    public static String roomLabel(RoomControllerBlockEntity room, int index) {
        return room.getRoomName().isBlank() ? "#" + (index + 1) : room.getRoomName();
    }

    /**
     * The checks of one room (its spawners, doors, respawn points and goal zone), each problem tagged with the room.
     * With {@code loadedOnly} (the Instance Overview, 4.48.0) a position in an unloaded chunk is skipped instead of
     * read, so this never loads a chunk; the chat check passes false and reads everything, as before.
     */
    public static void checkRoom(ServerLevel level, RoomControllerBlockEntity room, String label, boolean loadedOnly,
                                 List<Problem> problems) {
        BlockPos roomPos = room.getBlockPos().immutable();
        checkBrokenSave(room, problems);
        for (BlockPos spawnerPos : room.getSpawnerPositions()) {
            if (loadedOnly && !net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, spawnerPos)) {
                continue;
            }
            BlockEntity spawner = level.getBlockEntity(spawnerPos);
            if (spawner instanceof MobSpawnerBlockEntity) {
                checkBrokenSave(spawner, problems);
            }
            if (!(spawner instanceof MobSpawnerBlockEntity) && !(spawner instanceof DungeonBossSpawnerBlockEntity)) {
                problems.add(new Problem(Severity.ERROR, Component.translatable("message.arenas_ld.instance.spawner_missing",
                    label, spawnerPos.toShortString()), roomPos, spawnerPos.immutable(), Kind.SPAWNER_MISSING));
            }
        }
        for (BlockPos doorPos : room.getDoorPositions()) {
            if (loadedOnly && !net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, doorPos)) {
                continue;
            }
            if (!(level.getBlockState(doorPos).getBlock() instanceof PhaseBlock)) {
                problems.add(new Problem(Severity.ERROR, Component.translatable("message.arenas_ld.instance.door_missing",
                    label, doorPos.toShortString()), roomPos, doorPos.immutable(), Kind.DOOR_MISSING));
            }
        }
        if (room.getRespawnPositions().isEmpty()) {
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.instance.respawn_missing", "Room %s has no respawn point. Set one with the Dungeon Tool.", label),
                roomPos, null, Kind.RESPAWN_MISSING));
        }
        if (room.getObjective().type() == net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig.Type.REACH_ZONE
            && !room.getObjective().hasZone()) {
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.instance.zone_missing", "Room %s needs both corners of its goal zone.", label),
                roomPos, null, Kind.ZONE_MISSING));
        }
        for (BlockPos respawn : room.getRespawnPositions()) {
            if (loadedOnly && (!net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, respawn) || !net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, respawn.above()))) {
                continue;
            }
            if (!isFree(level, respawn)) {
                problems.add(new Problem(Severity.WARNING, Component.translatable("message.arenas_ld.instance.respawn_blocked",
                    label, respawn.toShortString()), roomPos, respawn.immutable(), Kind.RESPAWN_BLOCKED));
            }
        }
    }

    private static void checkArenaWaves(ServerLevel level, ArenaSpawnerBlockEntity arena, List<Problem> problems) {
        int maxWave = Integer.MAX_VALUE;
        List<ResourceLocation> owners = linkedTo(level.getServer(), level.dimension(), arena.getBlockPos());
        if (owners.size() == 1 && ActivityRegistry.resolve(level.getServer(), owners.getFirst()) instanceof ArenaControllerBlockEntity host
            && host.getMaxWave() > 0) maxWave = host.getMaxWave();
        var eligible = arena.getMobs().stream()
            .filter(mob -> net.ledok.arenas_ld.arena.run.ArenaRunLifecycle.isValidMob(level, mob))
            .toList();
        var boundaries = new java.util.TreeSet<Long>();
        boundaries.add(1L);
        boundaries.add(maxWave + 1L);
        for (var mob : eligible) {
            long from = Math.max(1, mob.minWave);
            long to = Math.min(maxWave, mob.maxWave);
            if (from <= to) {
                boundaries.add(from);
                boundaries.add(to + 1L);
            }
        }

        int cadence = arena.getBossEveryNWaves();
        for (long at : boundaries) {
            if (at > maxWave) break;
            boolean regular = eligible.stream().anyMatch(mob -> !mob.isBoss && at >= mob.minWave && at <= mob.maxWave);
            if (regular) continue;
            boolean boss = cadence > 0 && eligible.stream().anyMatch(mob -> mob.isBoss && at >= mob.minWave && at <= mob.maxWave);
            long invalid = !boss || at % cadence != 0 ? at : at + (cadence == 1 ? Integer.MAX_VALUE : 1L);
            if (invalid >= boundaries.higher(at)) continue;
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.instance.arena_no_mobs", "Wave %s has no valid enemy. Check mob IDs, wave ranges, and boss cadence.", invalid)));
            return;
        }
    }

    /** Checks the entrance; returns its level, or null when there is none to use. */
    private static @Nullable ServerLevel checkEntrance(ServerLevel level, BlockPos pos, ResourceKey<Level> dimension,
                                                       BlockPos entrance, boolean mustShareDimension,
                                                       List<Problem> problems) {
        if (entrance.equals(pos)) {
            // A zero offset: never set (whatever dimension it names, players would go to these coordinates).
            problems.add(error("message.arenas_ld.instance.entrance_unset"));
            return null;
        }
        ServerLevel entranceLevel = level.getServer().getLevel(dimension);
        if (entranceLevel == null) {
            problems.add(error("message.arenas_ld.instance.entrance_no_dimension", dimension.location().toString()));
            return null;
        }
        if (!dimension.equals(level.dimension())) {
            problems.add(mustShareDimension
                ? error("message.arenas_ld.instance.entrance_wrong_dimension",
                    dimension.location().toString(), entrance.toShortString())
                : warning("message.arenas_ld.instance.entrance_other_dimension",
                    dimension.location().toString(), entrance.toShortString()));
        }
        if (!isFree(entranceLevel, entrance)) {
            problems.add(error("message.arenas_ld.instance.entrance_blocked", entrance.toShortString()));
        }
        return entranceLevel;
    }

    private static int checkRespawns(ServerLevel level, BlockPos pos, List<BlockPos> offsets, List<Problem> problems) {
        Component label = Component.translatable("message.arenas_ld.instance.spawner_label");
        for (BlockPos offset : offsets) {
            BlockPos respawn = pos.offset(offset);
            if (!isFree(level, respawn)) {
                problems.add(warning("message.arenas_ld.instance.respawn_blocked", label, respawn.toShortString()));
            }
        }
        return offsets.size();
    }

    /** A player put here (feet in this block) wouldn't be stuck in a block (see {@link SafeSpot#fits}). */
    private static boolean isFree(ServerLevel level, BlockPos feet) {
        return SafeSpot.fits(level, feet);
    }

    /** A block whose save failed to load and is kept unchanged (see {@link BrokenSave}): what it holds now isn't saved. */
    private static void checkBrokenSave(BlockEntity be, List<Problem> problems) {
        if (be instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            BlockPos room = be instanceof RoomControllerBlockEntity ? be.getBlockPos().immutable() : null;
            problems.add(new Problem(Severity.ERROR, Component.translatableWithFallback("message.arenas_ld.instance.broken_save",
                "%s at %s: its save failed to load (%s). The original data is kept and saved unchanged, so changes made"
                    + " since the restart are not saved. Fix the cause and restart, or keep what it holds now with"
                    + " /arenasld instance accept_loaded.",
                be.getBlockState().getBlock().getName(), be.getBlockPos().toShortString(), holder.brokenSave().error()),
                room, be.getBlockPos().immutable(), Kind.BROKEN_SAVE));
        }
    }

    private static Report report(ServerLevel level, BlockPos pos, BlockEntity be, Component summary, List<Problem> problems) {
        List<ResourceLocation> owners = linkedTo(level.getServer(), level.dimension(), pos);
        List<Problem> sorted = new ArrayList<>(problems);
        checkBrokenSave(be, sorted);
        if (owners.isEmpty()) {
            // A controller whose save failed to load may have lost its instance list, this one included.
            for (ResourceLocation id : brokenControllers(level.getServer())) {
                sorted.add(new Problem(Severity.WARNING, Component.translatableWithFallback(
                    "message.arenas_ld.instance.broken_controller",
                    "The controller of %s failed to load its save, so its instance list may be incomplete. See /arenasld instance check %s.",
                    id.toString(), id.toString())));
            }
        }
        if (owners.size() > 1) {
            sorted.add(new Problem(Severity.ERROR, Component.translatableWithFallback(
                "message.arenas_ld.instance.shared", "Several activities link this instance. Give each activity its own copy.")));
        }
        // Errors first (a stable sort keeps the order they were found in), so a cut-off list never hides one.
        sorted.sort(java.util.Comparator.comparing(Problem::severity));
        String testKind = be instanceof ArenaSpawnerBlockEntity ? "wave" : be instanceof DungeonBossSpawnerBlockEntity ? "room" : null;
        return new Report(be.getBlockState().getBlock().getName(), pos.immutable(), level.dimension(), summary,
            List.copyOf(sorted), owners, testKind);
    }

    /** The activities whose controller lists this instance (controllers keep their chunks loaded). */
    public static List<ResourceLocation> linkedTo(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (var entry : ActivityRegistry.knownControllers(server)) {
            ServerLevel level = server.getLevel(entry.dimension());
            if (level == null || !level.isLoaded(entry.pos())) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(entry.pos());
            boolean listed = switch (be) {
                case DungeonControllerBlockEntity c ->
                    c.getInstances().contains(pos) && c.getInstanceDimension(pos).equals(dimension);
                case RaidControllerBlockEntity c -> c.getInstances().stream()
                    .anyMatch(inst -> inst.spawnerPos().equals(pos) && inst.dimension().equals(dimension));
                case ArenaControllerBlockEntity c -> c.getInstances().stream()
                    .anyMatch(inst -> inst.spawnerPos().equals(pos) && inst.dimension().equals(dimension));
                case null, default -> false;
            };
            if (listed) {
                ids.add(entry.id());
            }
        }
        return ids;
    }

    /** The loaded activity controllers holding a save that failed to load (see {@link BrokenSave}). */
    public static List<ResourceLocation> brokenControllers(MinecraftServer server) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (var entry : ActivityRegistry.knownControllers(server)) {
            ServerLevel level = server.getLevel(entry.dimension());
            if (level != null && level.isLoaded(entry.pos())
                && level.getBlockEntity(entry.pos()) instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
                ids.add(entry.id());
            }
        }
        return ids;
    }

    private static Problem error(String key, Object... args) {
        return new Problem(Severity.ERROR, Component.translatable(key, args));
    }

    private static Problem warning(String key, Object... args) {
        return new Problem(Severity.WARNING, Component.translatable(key, args));
    }
}
