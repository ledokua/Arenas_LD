package net.ledok.arenas_ld.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.activity.InstanceCheck;
import net.ledok.arenas_ld.activity.SettingsSnapshots;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.util.BrokenSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Staged import of an Arenas_LD blueprint onto existing blocks. Call on the server thread.
 * A deployment should authorize these methods separately from the read-only export API.
 */
public final class DungeonBlueprintImport {
    private static final long PREVIEW_TTL_NANOS = Duration.ofMinutes(2).toNanos();
    private static final Map<MinecraftServer, Session> SESSIONS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final String ACTOR = "MCP dungeon blueprint";

    private DungeonBlueprintImport() {
    }

    /** Preview one import against loaded geometry and an existing empty target controller. No world writes. */
    public static JsonObject preview(MinecraftServer server, String targetActivity, String targetDimension,
                                     int x, int y, int z, JsonObject blueprint) {
        requireServerThread(server);
        ResourceLocation activity = requiredId(targetActivity, "Target activity");
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, requiredId(targetDimension, "Target dimension"));
        BlockPos anchor = new BlockPos(x, y, z);
        ServerLevel level = level(server, dimension);
        var controller = controller(server, activity);
        requireIdle(controller);
        if (!controller.getInstances().isEmpty()) {
            throw new IllegalStateException("Target controller already has instances. Use a new empty controller");
        }
        requireUnclaimed(server, dimension, anchor, activity);
        var plan = DungeonBlueprintPlan.build(level, anchor, controller, blueprint);
        String token = UUID.randomUUID().toString();
        Plan pending = new Plan(activity, dimension, anchor, plan, token, System.nanoTime());
        session(server).pending = pending;
        JsonObject out = result(pending, "preview");
        out.addProperty("previewToken", token);
        out.addProperty("expiresInSeconds", Duration.ofNanos(PREVIEW_TTL_NANOS).toSeconds());
        JsonArray blocks = new JsonArray();
        for (DungeonBlueprintPlan.Change change : plan.changes()) {
            JsonObject block = new JsonObject();
            block.addProperty("kind", change.kind());
            block.addProperty("dimension", change.dimension().location().toString());
            block.add("position", DungeonBlueprintPlan.xyz(change.pos()));
            block.addProperty("different", !change.before().equals(change.desired()));
            blocks.add(block);
        }
        out.add("blocks", blocks);
        return out;
    }

    /** Re-check and apply exactly the previewed changes, rolling back a failed validation. */
    public static JsonObject apply(MinecraftServer server, String token) {
        requireServerThread(server);
        Session session = session(server);
        Plan plan = session.pending;
        if (plan == null || !plan.token().equals(token)
            || System.nanoTime() - plan.createdAt() >= PREVIEW_TTL_NANOS) {
            throw new IllegalArgumentException("Invalid or expired dungeon import preview token");
        }
        requireIdle(controller(server, plan.activity()));
        requireUnclaimed(server, plan.dimension(), plan.anchor(), plan.activity());
        List<BlockEntity> entities = verifySnapshots(server, plan.changes(), false);
        plan.placement().verifyGeometry(level(server, plan.dimension()));
        session.pending = null;

        var touched = new ArrayList<Integer>();
        List<CompoundTag> applied;
        try {
            for (int i = 0; i < entities.size(); i++) {
                touched.add(i);
                write(entities.get(i), plan.changes().get(i).desired());
            }
            DungeonControllerBlockEntity controller = controller(server, plan.activity());
            if (!controller.getInstances().equals(List.of(plan.anchor()))
                || !controller.getInstanceDimension(plan.anchor()).equals(plan.dimension())) {
                throw new IllegalStateException("Target controller did not register the imported instance");
            }

            ServerLevel level = level(server, plan.dimension());
            InstanceCheck.Report report = InstanceCheck.check(level, plan.anchor());
            if (report == null || report.errors() != 0 || !report.linkedTo().equals(List.of(plan.activity()))) {
                throw new IllegalStateException("Imported instance failed validation: " + (report == null
                    ? "boss spawner not found" : report.problems().stream().map(p -> p.message().getString()).limit(5).toList()));
            }
            applied = entities.stream().map(DungeonBlueprintPlan::snapshot).toList();
            JsonObject out = result(plan, "applied");
            String undoToken = UUID.randomUUID().toString();
            out.addProperty("undoToken", undoToken);
            JsonArray warnings = new JsonArray();
            report.problems().forEach(p -> warnings.add(p.message().getString()));
            out.add("warnings", warnings);
            session.undo = new Applied(plan, applied, undoToken);
            return out;
        } catch (RuntimeException failure) {
            rollback(entities, touched, plan.changes().stream().map(DungeonBlueprintPlan.Change::before).toList(), failure);
            throw failure;
        }
    }

    /** Undo the most recent import, only if every target block still matches its post-import state. */
    public static JsonObject undo(MinecraftServer server, String token) {
        requireServerThread(server);
        Session session = session(server);
        Applied imported = session.undo;
        if (imported == null || !imported.token().equals(token)) {
            throw new IllegalArgumentException("Invalid or superseded dungeon import undo token");
        }
        Plan plan = imported.plan();
        requireIdle(controller(server, plan.activity()));
        requireUnclaimed(server, plan.dimension(), plan.anchor(), plan.activity());
        List<DungeonBlueprintPlan.Change> restore = new ArrayList<>();
        for (int i = 0; i < plan.changes().size(); i++) {
            var change = plan.changes().get(i);
            restore.add(new DungeonBlueprintPlan.Change(change.dimension(), change.pos(), change.kind(), change.blockId(),
                change.before(), imported.applied().get(i)));
        }
        List<BlockEntity> entities = verifySnapshots(server, restore, true);
        var touched = new ArrayList<Integer>();
        try {
            // The controller is last in the plan. Unlink it first, before restoring editable rooms.
            for (int i = entities.size() - 1; i >= 0; i--) {
                touched.add(i);
                write(entities.get(i), restore.get(i).before());
            }
        } catch (RuntimeException failure) {
            rollback(entities, touched, imported.applied(), failure);
            throw failure;
        }
        session.undo = null;
        return result(plan, "undone");
    }

    private static Session session(MinecraftServer server) {
        return SESSIONS.computeIfAbsent(server, unused -> new Session());
    }

    private static void rollback(List<BlockEntity> entities, List<Integer> touched, List<CompoundTag> snapshots,
                                 RuntimeException original) {
        for (int i = touched.size() - 1; i >= 0; i--) {
            int index = touched.get(i);
            try {
                write(entities.get(index), snapshots.get(index));
            } catch (RuntimeException failure) {
                original.addSuppressed(failure);
            }
        }
    }

    private static void write(BlockEntity block, CompoundTag snapshot) {
        ServerLevel level = (ServerLevel) block.getLevel();
        var state = block.getBlockState();
        AdminLog.touchFromCommand(ACTOR, block);
        block.loadWithComponents(snapshot.copy(), level.registryAccess());
        if (block instanceof BrokenSave.Holder holder && holder.brokenSave().has()) {
            throw new IllegalStateException("Failed to load imported settings at " + block.getBlockPos().toShortString());
        }
        block.setChanged();
        level.sendBlockUpdated(block.getBlockPos(), state, state, 3);
        if (block instanceof DungeonControllerBlockEntity controller) {
            ActivityRegistry.refresh(controller);
            SettingsSnapshots.changed(controller);
            controller.syncViewers();
        }
    }

    private static List<BlockEntity> verifySnapshots(MinecraftServer server, List<DungeonBlueprintPlan.Change> changes,
                                                       boolean checkApplied) {
        List<BlockEntity> entities = new ArrayList<>(changes.size());
        for (var change : changes) {
            BlockEntity block = DungeonBlueprintPlan.block(level(server, change.dimension()), change.pos(), change.blockId());
            CompoundTag expected = checkApplied ? change.desired() : change.before();
            if (!DungeonBlueprintPlan.snapshot(block).equals(expected)) {
                throw new IllegalStateException("Target block changed since " + (checkApplied ? "import" : "preview")
                    + ": " + change.pos().toShortString() + " in " + change.dimension().location());
            }
            entities.add(block);
        }
        return entities;
    }

    private static DungeonControllerBlockEntity controller(MinecraftServer server, ResourceLocation id) {
        var entry = ActivityRegistry.knownControllers(server).stream()
            .filter(candidate -> id.equals(candidate.id())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown target activity " + id));
        if (entry.type() != ArenasApi.ActivityType.DUNGEON || !(DungeonBlueprintPlan.block(
            level(server, entry.dimension()), entry.pos(), null) instanceof DungeonControllerBlockEntity controller)
            || !id.equals(controller.activityId())) {
            throw new IllegalArgumentException("Target activity is not a loaded dungeon controller: " + id);
        }
        return controller;
    }

    private static void requireIdle(DungeonControllerBlockEntity controller) {
        if (!controller.getActiveRuns().isEmpty() || !controller.getLobbies().isEmpty()
            || !controller.getQueuedLobbyIds().isEmpty()) {
            throw new IllegalStateException("Target controller has an active run or lobby");
        }
    }

    private static void requireUnclaimed(MinecraftServer server, ResourceKey<Level> dimension, BlockPos anchor,
                                         ResourceLocation target) {
        for (var entry : ActivityRegistry.knownControllers(server)) {
            if (entry.type() != ArenasApi.ActivityType.DUNGEON || entry.id().equals(target)) {
                continue;
            }
            BlockEntity block = DungeonBlueprintPlan.block(level(server, entry.dimension()), entry.pos(), null);
            if (!(block instanceof DungeonControllerBlockEntity controller)) {
                throw new IllegalStateException("Cannot verify ownership because a dungeon controller is missing: " + entry.id());
            }
            if (controller.getInstances().contains(anchor) && controller.getInstanceDimension(anchor).equals(dimension)) {
                throw new IllegalStateException("Target boss spawner already belongs to " + entry.id());
            }
        }
    }

    private static ResourceLocation requiredId(String raw, String label) {
        ResourceLocation id = ResourceLocation.tryParse(raw);
        if (id == null) {
            throw new IllegalArgumentException(label + " must be a resource id");
        }
        return id;
    }

    private static ServerLevel level(MinecraftServer server, ResourceKey<Level> dimension) {
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            throw new IllegalArgumentException("Unknown dimension " + dimension.location());
        }
        return level;
    }

    private static void requireServerThread(MinecraftServer server) {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Dungeon blueprint import requires the server thread");
        }
    }

    private static JsonObject result(Plan plan, String state) {
        JsonObject out = new JsonObject();
        out.addProperty("status", state);
        out.addProperty("activityId", plan.activity().toString());
        out.addProperty("dimension", plan.dimension().location().toString());
        out.add("anchor", DungeonBlueprintPlan.xyz(plan.anchor()));
        out.addProperty("blockCount", plan.changes().size());
        return out;
    }

    private static final class Session {
        private Plan pending;
        private Applied undo;
    }

    private record Plan(ResourceLocation activity, ResourceKey<Level> dimension, BlockPos anchor,
                        DungeonBlueprintPlan.Placement placement, String token, long createdAt) {
        List<DungeonBlueprintPlan.Change> changes() {
            return placement.changes();
        }
    }

    private record Applied(Plan plan, List<CompoundTag> applied, String token) {
    }
}
