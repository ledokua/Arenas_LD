package net.ledok.arenas_ld.dungeon.file;

import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RunMobSpawning;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.packet.DungeonFileViewPayload;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Dungeon Tool's file mode (4.55.0, docs/PLAN-dungeon-files.md phase 5): select a boss spawner that runs a
 * dungeon file, pick a room and an action in the tool screen, then click blocks: box corners, doorways, respawn points
 * and spawn blocks are added (or removed when clicked again). Every edit is written to the file's working copy
 * ({@code config/arenas_ld/dungeons/}) and loaded at once; a run already going keeps the rooms it started with.
 */
public final class DungeonFileTool {
    private DungeonFileTool() {
    }

    /** What a world click does in the picked room. The ordinal is saved on the tool: append only. */
    public enum Action {
        BOX_A("item.arenas_ld.dungeon_tool.file.box_a"),
        BOX_B("item.arenas_ld.dungeon_tool.file.box_b"),
        DOOR("item.arenas_ld.dungeon_tool.file.door"),
        RESPAWN("item.arenas_ld.dungeon_tool.file.respawn"),
        SPAWN("item.arenas_ld.dungeon_tool.file.spawn"),
        /** Raid files (4.57.0): where the party lands. */
        ENTRANCE("item.arenas_ld.dungeon_tool.file.entrance"),
        /** Raid files (4.57.0): where the boss appears. */
        BOSS("item.arenas_ld.dungeon_tool.file.boss");

        /** What the tool offers for a dungeon file, and for a raid file. */
        public static final List<Action> DUNGEON = List.of(BOX_A, BOX_B, DOOR, RESPAWN, SPAWN);
        public static final List<Action> RAID = List.of(BOX_A, BOX_B, ENTRANCE, RESPAWN, BOSS);

        private final String key;

        Action(String key) {
            this.key = key;
        }

        public Component label() {
            return Component.translatable(key);
        }

        public static Action of(int ordinal) {
            Action[] all = values();
            return all[Math.floorMod(ordinal, all.length)];
        }
    }

    /** The loaded file of {@code id}, or null (missing or broken). */
    @Nullable
    public static DungeonFile current(ResourceLocation id) {
        ActivityFiles.Entry<DungeonFile> entry = DungeonFiles.get(id);
        return entry == null ? null : entry.file();
    }

    /** Writes the working copy and loads it. */
    public static void save(MinecraftServer server, ResourceLocation id, DungeonFile file) throws java.io.IOException {
        DungeonFiles.writeConfigCopy(id, file, DungeonFileExport.toJson(file, server.registryAccess()));
    }

    /** The view of {@code file} placed at {@code anchor}. */
    public static DungeonFileViewPayload view(ServerLevel level, BlockPos anchor, ResourceLocation id, DungeonFile file) {
        List<DungeonFileViewPayload.Room> rooms = new ArrayList<>();
        for (Map.Entry<String, DungeonFile.Room> entry : file.rooms().entrySet()) {
            DungeonFile.Room r = entry.getValue();
            List<BlockPos> spawns = new ArrayList<>();
            List<BlockPos> mobs = new ArrayList<>();
            List<BlockPos> bosses = new ArrayList<>();
            for (DungeonFile.Spawn spawn : r.spawns()) {
                spawns.add(spawn.at());
                (spawn.boss() ? bosses : mobs).addAll(RunMobSpawning.positions(spawn.definition(), spawn.at()));
            }
            rooms.add(new DungeonFileViewPayload.Room(entry.getKey(), r.name(), r.box().map(DungeonFile.Box::a),
                r.box().map(DungeonFile.Box::b), r.objective().autoStart(), r.doors(), r.respawns(), spawns, mobs, bosses));
        }
        return new DungeonFileViewPayload(level.dimension(), anchor, id.toString(), file.startRoom(), file.finalRoom(),
            rooms);
    }

    /** Sends the player the file view of {@code dbs} (or clears it when it has no loaded file). */
    public static void sendView(ServerPlayer player, ServerLevel level, @Nullable DungeonBossSpawnerBlockEntity dbs) {
        ResourceLocation id = dbs == null ? null : dbs.getDungeonFileId();
        DungeonFile file = id == null ? null : current(id);
        ArenasNetwork.sendToPlayer(player, file == null ? DungeonFileViewPayload.none(level.dimension())
            : view(level, dbs.getBlockPos(), id, file));
    }

    /** The tool's selected boss spawner, when it is loaded. */
    @Nullable
    public static DungeonBossSpawnerBlockEntity source(ServerPlayer player, DungeonToolDataComponent data) {
        if (data.sourcePos().isEmpty() || data.sourceDimension().isEmpty()) {
            return null;
        }
        ServerLevel level = player.server.getLevel(data.sourceDimension().get());
        if (level == null || !BuilderAccess.ready(level, data.sourcePos().get())) {
            return null;
        }
        return level.getBlockEntity(data.sourcePos().get()) instanceof DungeonBossSpawnerBlockEntity dbs ? dbs : null;
    }

    /**
     * Sends the view of the tool's selected spawner: a dungeon file or (4.57.0) a raid file; clears it when nothing
     * fitting is selected.
     */
    public static void sendSelectedView(ServerPlayer player, DungeonToolDataComponent data) {
        if (!BuilderAccess.canBuild(player)) {
            return; // audit L22: the layout is for builders
        }
        var raid = net.ledok.arenas_ld.raid.file.RaidFileTool.source(player, data);
        if (raid != null) {
            net.ledok.arenas_ld.raid.file.RaidFileTool.sendView(player, raid);
            return;
        }
        sendView(player, player.serverLevel(), source(player, data));
    }

    /** A world click in file mode. */
    public static void click(ServerPlayer player, ServerLevel world, BlockPos clicked, ItemStack stack,
                             DungeonToolDataComponent data) {
        // A raid spawner clicked, or one selected (4.57.0): the raid file tool takes it.
        boolean clickedOtherDungeon = world.getBlockEntity(clicked) instanceof DungeonBossSpawnerBlockEntity;
        if (!clickedOtherDungeon && (world.getBlockEntity(clicked)
                instanceof net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity
                || net.ledok.arenas_ld.raid.file.RaidFileTool.source(player, data) != null)) {
            net.ledok.arenas_ld.raid.file.RaidFileTool.click(player, world, clicked, stack, data);
            return;
        }
        DungeonBossSpawnerBlockEntity source = source(player, data);
        // Clicking another boss spawner selects it (the selected one takes the click: a spawn at the anchor).
        if (world.getBlockEntity(clicked) instanceof DungeonBossSpawnerBlockEntity dbs
                && (source == null || !dbs.getBlockPos().equals(source.getBlockPos()))) {
            select(player, world, stack, data, dbs);
            return;
        }
        if (source == null) {
            tell(player, "select_source", "Click a Dungeon Boss Spawner that runs a dungeon file first.");
            return;
        }
        if (!world.dimension().equals(data.sourceDimension().orElse(null))) {
            tell(player, "other_dimension", "That block is in another dimension than the selected boss spawner.");
            return;
        }
        ResourceLocation id = source.getDungeonFileId();
        DungeonFile file = id == null ? null : current(id);
        if (file == null) {
            tell(player, "no_file", "The selected boss spawner has no loaded dungeon file (/arenasld dungeon new or link).");
            return;
        }
        String room = data.fileRoom().orElse(null);
        if (room == null || !file.rooms().containsKey(room)) {
            tell(player, "no_room", "Pick a room first: right-click the air with the tool.");
            return;
        }
        BlockPos anchor = source.getBlockPos();
        Action action = Action.of(data.fileAction());
        Component done;
        try {
            switch (action) {
                case BOX_A, BOX_B -> {
                    file = DungeonFileEdit.setBoxCorner(file, room, action == Action.BOX_B, clicked.subtract(anchor));
                    done = Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.box",
                        "Room %s: box corner %s at %s.", room, action == Action.BOX_A ? "A" : "B", clicked.toShortString());
                }
                case DOOR -> {
                    if (file.isProximity()) {
                        // 4.63.0: a proximity file has no doors (its encounters start by presence in their triggers).
                        tell(player, "door_proximity", "This file uses proximity progression: it has no doors. "
                            + "Encounters start from their triggers (edit the JSON).");
                        return;
                    }
                    if (!(world.getBlockState(clicked).getBlock() instanceof PhaseBlock)) {
                        tell(player, "not_phase_block", "A doorway is phase blocks: click one.");
                        return;
                    }
                    BlockPos doorway = RoomGraph.canonicalAnchor(RoomGraph.expandDoorGroup(world, clicked));
                    var result = DungeonFileEdit.toggleDoor(file, room, doorway.subtract(anchor));
                    file = result.getKey();
                    done = Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.door."
                        + (result.getValue() == DungeonFileEdit.Toggle.ADDED ? "added" : "removed"),
                        result.getValue() == DungeonFileEdit.Toggle.ADDED ? "Room %s: doorway at %s added."
                            : "Room %s: doorway at %s removed.", room, doorway.toShortString());
                }
                case RESPAWN -> {
                    BlockPos spot = clicked.above();
                    var result = DungeonFileEdit.toggleRespawn(file, room, spot.subtract(anchor));
                    file = result.getKey();
                    done = Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.respawn."
                        + (result.getValue() == DungeonFileEdit.Toggle.ADDED ? "added" : "removed"),
                        result.getValue() == DungeonFileEdit.Toggle.ADDED ? "Room %s: respawn point at %s added."
                            : "Room %s: respawn point at %s removed.", room, spot.toShortString());
                }
                case SPAWN -> {
                    var result = DungeonFileEdit.toggleSpawn(file, room, clicked.subtract(anchor));
                    file = result.file();
                    done = result.toggle() == DungeonFileEdit.Toggle.ADDED
                        ? Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.spawn.added",
                            "Room %s: spawn #%s (%s) at %s. Change it: /arenasld dungeon edit %s spawn %s %s mob|count|wave|boss …",
                            room, result.number(), file.rooms().get(room).spawns().get(result.number() - 1).mobId(),
                            clicked.toShortString(), id.toString(), room, result.number())
                        : Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.spawn.removed",
                            "Room %s: spawn #%s at %s removed.", room, result.number(), clicked.toShortString());
                }
                default -> {
                    tell(player, "pick_action", "Pick what clicks do: right-click the air with the tool.");
                    return;
                }
            }
            save(player.server, id, file);
        } catch (DungeonFileEdit.EditException e) {
            DungeonToolItem.tell(player, Component.translatableWithFallback(
                "message.arenas_ld.dungeon_file.edit." + e.code(), e.getMessage(), e.args()).withStyle(ChatFormatting.RED));
            return;
        } catch (java.io.IOException e) {
            tell(player, "write_failed", "Could not write the file: %s", String.valueOf(e.getMessage()));
            return;
        }
        DungeonToolItem.tell(player, done);
        ArenasNetwork.sendToPlayer(player, view(world, anchor, id, file));
    }

    /** Selects {@code dbs} as the tool's source (keeping the picked room when it runs the same file). */
    public static void select(ServerPlayer player, ServerLevel world, ItemStack stack, DungeonToolDataComponent data,
                              DungeonBossSpawnerBlockEntity dbs) {
        ResourceLocation id = dbs.getDungeonFileId();
        if (id == null) {
            DungeonToolItem.tell(player, Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.no_link",
                "This boss spawner runs no dungeon file. Make one: /arenasld dungeon new <id> %s %s %s, or export the "
                    + "block dungeon.", dbs.getBlockPos().getX(), dbs.getBlockPos().getY(), dbs.getBlockPos().getZ())
                .withStyle(ChatFormatting.YELLOW));
            return;
        }
        DungeonBossSpawnerBlockEntity old = source(player, data);
        boolean sameFile = old != null && id.equals(old.getDungeonFileId());
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, sameFile
            ? data.withSourceKeepingFileTarget(dbs.getBlockPos(), world.dimension())
            : data.withSource(dbs.getBlockPos(), world.dimension()));
        DungeonFile file = current(id);
        DungeonToolItem.tell(player, file == null
            ? Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.selected_missing",
                "Selected the boss spawner of %s, but that file isn't loaded (/arenasld dungeon list).", id.toString())
                .withStyle(ChatFormatting.YELLOW)
            : Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.selected",
                "Selected dungeon file %s (%s rooms). Right-click the air to pick a room and what clicks do.",
                id.toString(), file.rooms().size()));
        sendView(player, world, dbs);
    }

    /**
     * From the tool screen: the room clicks edit ({@code "+"} adds a new room and picks it) and the action. Builders
     * only.
     */
    public static void setTarget(ServerPlayer player, ItemStack stack, String room, int action) {
        if (!BuilderAccess.canBuild(player)) {
            return;
        }
        DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA,
            DungeonToolDataComponent.DEFAULT);
        if (net.ledok.arenas_ld.raid.file.RaidFileTool.source(player, data) != null) {
            net.ledok.arenas_ld.raid.file.RaidFileTool.setAction(player, stack, data, action);
            return;
        }
        DungeonBossSpawnerBlockEntity source = source(player, data);
        ResourceLocation id = source == null ? null : source.getDungeonFileId();
        DungeonFile file = id == null ? null : current(id);
        if (file == null) {
            tell(player, "no_file", "The selected boss spawner has no loaded dungeon file (/arenasld dungeon new or link).");
            return;
        }
        String picked = room;
        if (room.isEmpty()) {
            // Only the action changes.
            stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withFileTarget(data.fileRoom(), action));
            return;
        }
        if ("+".equals(room)) {
            var added = DungeonFileEdit.addRoom(file, null, "");
            picked = added.getValue();
            try {
                save(player.server, id, added.getKey());
            } catch (java.io.IOException e) {
                tell(player, "write_failed", "Could not write the file: %s", String.valueOf(e.getMessage()));
                return;
            }
            file = added.getKey();
            DungeonToolItem.tell(player, Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool.room_added",
                "Added room %s. Set its box corners, doorways, respawn points and spawns with clicks.", picked));
        } else if (!file.rooms().containsKey(room)) {
            return;
        }
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withFileTarget(Optional.of(picked), action));
        ArenasNetwork.sendToPlayer(player, view((ServerLevel) source.getLevel(), source.getBlockPos(), id, file));
    }

    private static void tell(ServerPlayer player, String code, String english, Object... args) {
        DungeonToolItem.tell(player, Component.translatableWithFallback("message.arenas_ld.dungeon_file.tool." + code,
            english, args).withStyle(ChatFormatting.YELLOW));
    }
}
