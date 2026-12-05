package net.ledok.arenas_ld.item;

import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.blockentity.ArenaSpawnerBlockEntity;
import net.ledok.arenas_ld.block.PhaseBlock;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.RoomGraph;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The one builder tool: the old Linker and Spawner Configurator merged. Every mode is
 * two-click ("select a source, then apply at a target"); RMB in air opens the mode-picker
 * screen, shift+scroll still cycles, shift+RMB in air clears the selection.
 *
 * <p>LINK mode replaces three old Linker modes: with a source selected, the (source type,
 * target type) pair determines the relationship — controller→instance, DBS→room,
 * room→spawner — so there is nothing to pick. When no pair matches, clicking a valid
 * source (re)selects it instead.
 */
public class DungeonToolItem extends Item {

    /** Set by client init; opens the client-side mode-picker screen for the given hand. */
    public static Consumer<InteractionHand> clientModeScreenOpener;

    public DungeonToolItem(Properties properties) {
        super(properties);
    }

    public enum Mode {
        LINK("item.arenas_ld.dungeon_tool.mode.link"),
        ROOM_DOOR("item.arenas_ld.dungeon_tool.mode.room_door"),
        MOB_SPAWN_POSITION("item.arenas_ld.dungeon_tool.mode.mob_spawn_position"),
        ENTRANCE_POSITION("item.arenas_ld.dungeon_tool.mode.entrance_position"),
        RESPAWN_POSITION("item.arenas_ld.dungeon_tool.mode.respawn_position"),
        PROTECT_POSITION("item.arenas_ld.dungeon_tool.mode.protect_position"),
        /** A room's goal zone (REACH_ZONE objective, 4.44.0): first click one corner, then the opposite one. */
        GOAL_ZONE("item.arenas_ld.dungeon_tool.mode.goal_zone"),
        /**
         * Paste one block's setup onto others of the same type (4.47.0): click a source, then each target. Kept last
         * so the saved mode indexes of the modes above stay the same.
         */
        COPY_SETTINGS("item.arenas_ld.dungeon_tool.mode.copy_settings"),
        /**
         * Edit a dungeon file in the world (4.55.0): select a boss spawner that runs one, pick a room and an action in
         * the tool screen, click blocks. Appended last so saved mode indexes stay the same.
         */
        DUNGEON_FILE("item.arenas_ld.dungeon_tool.mode.dungeon_file");

        private final String translationKey;

        Mode(String translationKey) {
            this.translationKey = translationKey;
        }

        public Component getName() {
            return Component.translatable(translationKey);
        }

        /** True when the block entity can be the selected source of this mode. */
        public boolean isValidSource(BlockEntity blockEntity) {
            return switch (this) {
                case LINK -> blockEntity instanceof DungeonControllerBlockEntity
                    || blockEntity instanceof RaidControllerBlockEntity
                    || blockEntity instanceof ArenaControllerBlockEntity
                    || blockEntity instanceof DungeonBossSpawnerBlockEntity
                    || blockEntity instanceof RoomControllerBlockEntity;
                case ROOM_DOOR, PROTECT_POSITION, GOAL_ZONE -> blockEntity instanceof RoomControllerBlockEntity;
                case MOB_SPAWN_POSITION -> blockEntity instanceof MobSpawnerBlockEntity
                    || blockEntity instanceof DungeonBossSpawnerBlockEntity
                    || blockEntity instanceof RaidBossSpawnerBlockEntity;
                case ENTRANCE_POSITION -> blockEntity instanceof DungeonBossSpawnerBlockEntity
                    || blockEntity instanceof RaidBossSpawnerBlockEntity
                    || blockEntity instanceof ArenaSpawnerBlockEntity;
                case RESPAWN_POSITION -> blockEntity instanceof RaidBossSpawnerBlockEntity
                    || blockEntity instanceof ArenaSpawnerBlockEntity
                    || blockEntity instanceof RoomControllerBlockEntity;
                case COPY_SETTINGS -> blockEntity instanceof MobSpawnerBlockEntity
                    || blockEntity instanceof RoomControllerBlockEntity
                    || blockEntity instanceof DungeonBossSpawnerBlockEntity
                    || blockEntity instanceof RaidBossSpawnerBlockEntity
                    || blockEntity instanceof ArenaSpawnerBlockEntity;
                case DUNGEON_FILE -> blockEntity instanceof DungeonBossSpawnerBlockEntity
                    || blockEntity instanceof RaidBossSpawnerBlockEntity; // 4.57.0 raid files
            };
        }

        String selectSourceMessageKey() {
            return switch (this) {
                case LINK -> "message.arenas_ld.dungeon_tool.link.select_source";
                case ROOM_DOOR -> "message.arenas_ld.dungeon_tool.door.select_source";
                case MOB_SPAWN_POSITION -> "message.arenas_ld.configurator.select_source.mob_spawn";
                case ENTRANCE_POSITION -> "message.arenas_ld.configurator.select_source.entrance";
                case RESPAWN_POSITION -> "message.arenas_ld.configurator.select_source.respawn";
                case PROTECT_POSITION -> "message.arenas_ld.configurator.select_source.protect";
                case GOAL_ZONE -> "message.arenas_ld.configurator.select_source.goal_zone";
                case COPY_SETTINGS -> "message.arenas_ld.dungeon_tool.copy.select_source";
                case DUNGEON_FILE -> "message.arenas_ld.dungeon_file.tool.select_source";
            };
        }
    }

    public static Mode selectedMode(DungeonToolDataComponent data) {
        Mode[] modes = Mode.values();
        return modes[Math.floorMod(data.mode(), modes.length)];
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level world = context.getLevel();
        Player player = context.getPlayer();
        if (world.isClientSide || player == null) {
            return InteractionResult.PASS;
        }
        // One gate with the editors (4.48.0): BuilderAccess.canBuild (operators).
        if (!net.ledok.arenas_ld.dungeon.build.BuilderAccess.canBuild(player)) {
            return InteractionResult.PASS;
        }

        BlockPos pos = context.getClickedPos();
        ItemStack stack = context.getItemInHand();
        DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
        BlockEntity clicked = world.getBlockEntity(pos);

        InteractionResult result = switch (selectedMode(data)) {
            case LINK -> handleLink(world, pos, player, stack, clicked, data);
            case ROOM_DOOR -> handleDoor(world, pos, player, stack, clicked, data);
            case MOB_SPAWN_POSITION, ENTRANCE_POSITION, RESPAWN_POSITION, PROTECT_POSITION, GOAL_ZONE ->
                handlePosition(world, pos, player, stack, clicked, data);
            case COPY_SETTINGS -> handleCopy(world, pos, player, stack, clicked, data);
            case DUNGEON_FILE -> {
                if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer
                        && world instanceof ServerLevel serverWorld) {
                    net.ledok.arenas_ld.dungeon.file.DungeonFileTool.click(serverPlayer, serverWorld, pos, stack, data);
                }
                yield InteractionResult.SUCCESS;
            }
        };
        syncFarSource(player, stack);
        if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
            // Instance Overviews showing these blocks refresh; a builder's held edit chunks stay a while (4.48.0).
            net.ledok.arenas_ld.activity.InstanceOverview.toolUsed(serverPlayer, world, pos, data.sourcePos());
        }
        return result;
    }

    /**
     * The tool's source (and a room's picked spawner) to the builder when it is out of their client's range, so
     * the selection overlay shows what they just changed (4.44.0). For a room source also its linked spawners (at
     * most 64), so the overlay draws the whole room after the Instance Overview selected it from afar (4.48.0).
     * Only loaded blocks are sent.
     */
    public static void syncFarSource(Player player, ItemStack stack) {
        if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)) {
            return;
        }
        DungeonToolDataComponent now = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
        if (now.sourcePos().isEmpty() || now.sourceDimension().isEmpty()) {
            return;
        }
        ServerLevel level = serverPlayer.server.getLevel(now.sourceDimension().get());
        if (level == null) {
            return;
        }
        net.ledok.arenas_ld.packet.ToolSourceSyncPayload.send(serverPlayer, level, now.sourcePos().get());
        if (net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, now.sourcePos().get())
                && level.getBlockEntity(now.sourcePos().get()) instanceof RoomControllerBlockEntity room) {
            int sent = 0;
            for (BlockPos spawner : room.getSpawnerPositions()) {
                if (sent++ >= 64) {
                    break;
                }
                net.ledok.arenas_ld.packet.ToolSourceSyncPayload.send(serverPlayer, level, spawner);
            }
        } else {
            now.spawnerPos().ifPresent(spawner ->
                net.ledok.arenas_ld.packet.ToolSourceSyncPayload.send(serverPlayer, level, spawner));
        }
    }

    // ---- LINK mode ----

    private InteractionResult handleLink(Level world, BlockPos pos, Player player, ItemStack stack,
                                         BlockEntity clicked, DungeonToolDataComponent data) {
        if (data.sourcePos().isPresent() && data.sourceDimension().isPresent()) {
            ServerLevel sourceWorld = world.getServer().getLevel(data.sourceDimension().get());
            if (sourceNotLoaded(player, sourceWorld, data.sourcePos().get())) {
                return InteractionResult.SUCCESS;
            }
            BlockEntity source = sourceWorld != null ? sourceWorld.getBlockEntity(data.sourcePos().get()) : null;
            if (source != null) {
                InteractionResult linked = tryLink(world, pos, player, source, data.sourceDimension().get(), clicked);
                if (linked != null) {
                    return linked;
                }
            }
        }
        // No link resolved: clicking a valid source (re)selects it.
        if (Mode.LINK.isValidSource(clicked)) {
            selectSource(stack, pos, world.dimension(), data);
            tell(player, Component.translatable(linkSelectedMessageKey(clicked), pos.toShortString()), clicked);
            return InteractionResult.SUCCESS;
        }
        tell(player, Component.translatable("message.arenas_ld.dungeon_tool.link.wrong_blocks"));
        return InteractionResult.SUCCESS;
    }

    /**
     * The (source type, target type) pair determines the link; returns null when no pair matches
     * so the caller can fall back to reselecting. Click order disambiguates the two-sided types:
     * DBS→room adds a room, room→DBS links the boss spawner into the room.
     */
    @Nullable
    private InteractionResult tryLink(Level world, BlockPos pos, Player player,
                                      BlockEntity source, ResourceKey<Level> sourceDim, BlockEntity target) {
        // Controller → instance links may cross dimensions; the controller stores each instance's dimension.
        if (source instanceof DungeonControllerBlockEntity controller && target instanceof DungeonBossSpawnerBlockEntity) {
            return instanceResult(player, controller.addInstance(pos, world.dimension()));
        }
        if (source instanceof RaidControllerBlockEntity controller && target instanceof RaidBossSpawnerBlockEntity) {
            return instanceResult(player, controller.addInstance(pos, world.dimension()));
        }
        if (source instanceof ArenaControllerBlockEntity controller && target instanceof ArenaSpawnerBlockEntity) {
            return instanceResult(player, controller.addInstance(pos, world.dimension()));
        }
        if (source instanceof DungeonBossSpawnerBlockEntity dbs && target instanceof RoomControllerBlockEntity) {
            if (!sourceDim.equals(world.dimension())) {
                tell(player, Component.translatable("message.arenas_ld.linker.dbs_room.wrong_blocks"));
                return InteractionResult.SUCCESS;
            }
            boolean added = dbs.addRoom(pos);
            tell(player, Component.translatable(
                added ? "message.arenas_ld.linker.dbs_room.added"
                    : "message.arenas_ld.linker.dbs_room.duplicate"), target);
            return InteractionResult.SUCCESS;
        }
        if (source instanceof RoomControllerBlockEntity room
                && (target instanceof MobSpawnerBlockEntity || target instanceof DungeonBossSpawnerBlockEntity)) {
            if (!sourceDim.equals(world.dimension())) {
                tell(player, Component.translatable("message.arenas_ld.linker.room_spawner.wrong_blocks"));
                return InteractionResult.SUCCESS;
            }
            // Toggle, like doors: clicking an already-linked spawner unlinks it.
            boolean linked = room.toggleSpawner(pos);
            tell(player, Component.translatable(
                linked ? "message.arenas_ld.linker.room_spawner.added"
                    : "message.arenas_ld.linker.room_spawner.removed"), room);
            return InteractionResult.SUCCESS;
        }
        return null;
    }

    private static InteractionResult instanceResult(Player player, boolean added) {
        tell(player, Component.translatable(
            added ? "message.arenas_ld.linker.controller_instance.added"
                : "message.arenas_ld.linker.controller_instance.duplicate"));
        return InteractionResult.SUCCESS;
    }

    private static String linkSelectedMessageKey(BlockEntity blockEntity) {
        if (blockEntity instanceof DungeonControllerBlockEntity) {
            return "message.arenas_ld.linker.dungeon_controller_selected";
        }
        if (blockEntity instanceof RaidControllerBlockEntity) {
            return "message.arenas_ld.linker.raid_controller_selected";
        }
        if (blockEntity instanceof ArenaControllerBlockEntity) {
            return "message.arenas_ld.linker.arena_controller_selected";
        }
        return "message.arenas_ld.linker.set_main_spawner";
    }

    // ---- Door mode ----

    /**
     * Doors are direction-free: link the same doorway from both rooms and the graph connects
     * them; whichever side clears first opens it toward the other. A door linked by only one
     * room is a boundary door (the start room's spawn-side way in, or a dead end).
     */
    private InteractionResult handleDoor(Level world, BlockPos pos, Player player, ItemStack stack,
                                         BlockEntity clicked, DungeonToolDataComponent data) {
        if (clicked instanceof RoomControllerBlockEntity) {
            selectSource(stack, pos, world.dimension(), data);
            tell(player, Component.translatable("message.arenas_ld.linker.set_main_spawner", pos.toShortString()), clicked);
            return InteractionResult.SUCCESS;
        }

        if (data.sourcePos().isEmpty() || data.sourceDimension().isEmpty()
                || !data.sourceDimension().get().equals(world.dimension())) {
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.door.select_source"));
            return InteractionResult.SUCCESS;
        }
        if (sourceNotLoaded(player, world, data.sourcePos().get())) {
            return InteractionResult.SUCCESS;
        }
        BlockEntity source = world.getBlockEntity(data.sourcePos().get());
        if (!(source instanceof RoomControllerBlockEntity room) || !(world.getBlockState(pos).getBlock() instanceof PhaseBlock)) {
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.door.select_source"));
            return InteractionResult.SUCCESS;
        }

        // Toggle: clicking any block of an already-linked door unlinks the whole door.
        boolean linked = room.toggleDoor(pos);
        tell(player, linked
            ? Component.translatable("message.arenas_ld.dungeon_tool.door.linked", RoomGraph.expandDoorGroup(world, pos).size())
            : Component.translatable("message.arenas_ld.dungeon_tool.door.unlinked"), room);
        return InteractionResult.SUCCESS;
    }

    // ---- Copy settings mode (4.47.0) ----

    /**
     * The first click picks the source; each later click on a block of the same type pastes the source's setup
     * onto it (sneak-click also copies the builder-given name). A click on another copyable type picks that block
     * as the new source instead; shift+RMB in air clears the selection. Positions, links and runtime state are
     * never copied (each block entity's {@code copyConfigFrom} spells out its field list). Blocks of an instance
     * with a run on it are pasted too (live edits are always allowed, LeDok 2026-11-28); the builder gets an
     * action-bar note that the paste applies from the next wave.
     */
    private InteractionResult handleCopy(Level world, BlockPos pos, Player player, ItemStack stack,
                                         BlockEntity clicked, DungeonToolDataComponent data) {
        if (!Mode.COPY_SETTINGS.isValidSource(clicked)) {
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.wrong_block"));
            return InteractionResult.SUCCESS;
        }
        BlockEntity source = null;
        if (data.sourcePos().isPresent() && data.sourceDimension().isPresent()) {
            ServerLevel sourceWorld = world.getServer().getLevel(data.sourceDimension().get());
            if (sourceNotLoaded(player, sourceWorld, data.sourcePos().get())) {
                return InteractionResult.SUCCESS;
            }
            source = sourceWorld != null ? sourceWorld.getBlockEntity(data.sourcePos().get()) : null;
        }
        if (source == null || source.getClass() != clicked.getClass()) {
            selectSource(stack, pos, world.dimension(), data);
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.source_selected",
                clicked.getBlockState().getBlock().getName(), pos.toShortString()));
            return InteractionResult.SUCCESS;
        }
        if (source == clicked) {
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.same_block"));
            return InteractionResult.SUCCESS;
        }
        boolean live = world instanceof ServerLevel level && inRunningInstance(level, pos, clicked);

        // Snapshot for the admin change log first: the paste has no undo, and the log keeps the old values.
        if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
            net.ledok.arenas_ld.activity.AdminLog.touch(serverPlayer.getGameProfile().getName(),
                serverPlayer.getUUID().toString(), clicked, "dungeon_tool_copy");
        }
        boolean withName = player.isShiftKeyDown();
        net.ledok.arenas_ld.util.ConfigCopy result;
        if (clicked instanceof MobSpawnerBlockEntity target) {
            result = target.copyConfigFrom((MobSpawnerBlockEntity) source, withName);
        } else if (clicked instanceof RoomControllerBlockEntity target) {
            result = target.copyConfigFrom((RoomControllerBlockEntity) source, withName);
        } else if (clicked instanceof DungeonBossSpawnerBlockEntity target) {
            result = target.copyConfigFrom((DungeonBossSpawnerBlockEntity) source);
        } else if (clicked instanceof RaidBossSpawnerBlockEntity target) {
            result = target.copyConfigFrom((RaidBossSpawnerBlockEntity) source);
        } else {
            result = ((ArenaSpawnerBlockEntity) clicked).copyConfigFrom((ArenaSpawnerBlockEntity) source,
                world.registryAccess());
        }
        // The paste has no undo, so its list of changed parts stays in chat (not the action bar).
        player.sendSystemMessage(result.any()
            ? Component.translatable("message.arenas_ld.dungeon_tool.copy.pasted", pos.toShortString(), result.summary())
            : Component.translatable("message.arenas_ld.dungeon_tool.copy.unchanged", pos.toShortString()));
        if (live && result.any()) {
            tell(player, Component.translatable("message.arenas_ld.dungeon_tool.copy.live_note"));
        }
        return InteractionResult.SUCCESS;
    }

    /**
     * Whether the block belongs to an instance with a run on it (or being prepared), for the paste's "applies from
     * the next wave" note. Boss and arena spawners are
     * instances themselves; a room or room spawner is looked up through the dungeon runs going on now (only their
     * loaded boss spawners, so nothing is chunk-loaded), and a room that is mid-fight counts on its own as well.
     */
    private static boolean inRunningInstance(ServerLevel level, BlockPos pos, BlockEntity target) {
        net.minecraft.server.MinecraftServer server = level.getServer();
        net.ledok.arenas_ld.activity.InstanceKey key = new net.ledok.arenas_ld.activity.InstanceKey(level.dimension(), pos);
        // A dungeon boss spawner is an instance root, but it can also be a room's boss (in the room's
        // spawner list), so a free root still goes through the room check below.
        if (target instanceof DungeonBossSpawnerBlockEntity && net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeld(
                server, net.ledok.arenas_ld.api.ArenasApi.ActivityType.DUNGEON, key)) {
            return true;
        }
        if (target instanceof RaidBossSpawnerBlockEntity) {
            return net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeld(server,
                net.ledok.arenas_ld.api.ArenasApi.ActivityType.RAID, key);
        }
        if (target instanceof ArenaSpawnerBlockEntity) {
            return net.ledok.arenas_ld.activity.ActivityRegistry.instanceHeld(server,
                net.ledok.arenas_ld.api.ArenasApi.ActivityType.ARENA, key);
        }
        if (target instanceof RoomControllerBlockEntity room && room.isActivated() && !room.isCleared()) {
            return true;
        }
        for (net.ledok.arenas_ld.dungeon.run.DungeonRun run : net.ledok.arenas_ld.ArenasLdMod.DUNGEON_MANAGER.activeRuns()) {
            if (!run.dbsDimension().equals(level.dimension()) || !level.isLoaded(run.dbsPos())
                    || !(level.getBlockEntity(run.dbsPos()) instanceof DungeonBossSpawnerBlockEntity dbs)) {
                continue;
            }
            for (BlockPos roomPos : dbs.getRooms()) {
                if (roomPos.equals(pos)) {
                    return true;
                }
                if ((target instanceof MobSpawnerBlockEntity || target instanceof DungeonBossSpawnerBlockEntity)
                        && level.isLoaded(roomPos)
                        && level.getBlockEntity(roomPos) instanceof RoomControllerBlockEntity room
                        && room.getSpawnerPositions().contains(pos)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- Position modes (ported from the Spawner Configurator) ----

    private InteractionResult handlePosition(Level world, BlockPos clickedPos, Player player, ItemStack stack,
                                             BlockEntity clickedBlockEntity, DungeonToolDataComponent data) {
        Mode currentMode = selectedMode(data);

        // Clicking a valid source for the current mode always (re)selects it — except a spawner
        // that is linked to the currently selected room in MOB_SPAWN_POSITION mode: that picks it
        // as the room's acting spawner (same as picking it in the tool screen's list), keeping the
        // room selection and its spawner list.
        if (currentMode.isValidSource(clickedBlockEntity)) {
            if (currentMode == Mode.MOB_SPAWN_POSITION
                    && sourceRoom(world, data) instanceof RoomControllerBlockEntity room
                    && room.getSpawnerPositions().contains(clickedPos)) {
                stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withSpawner(clickedPos));
                tell(player, Component.translatable("message.arenas_ld.configurator.spawner_selected", clickedPos.toShortString()), room);
                return InteractionResult.SUCCESS;
            }
            selectSource(stack, clickedPos, world.dimension(), data);
            tell(player, Component.translatable("message.arenas_ld.configurator.spawner_selected", clickedPos.toShortString()), clickedBlockEntity);
            return InteractionResult.SUCCESS;
        }

        Optional<BlockPos> sourcePosOpt = data.sourcePos();
        Optional<ResourceKey<Level>> sourceDimOpt = data.sourceDimension();
        if (sourcePosOpt.isEmpty() || sourceDimOpt.isEmpty()) {
            tell(player, Component.translatable(currentMode.selectSourceMessageKey()));
            return InteractionResult.FAIL;
        }

        BlockPos sourcePos = sourcePosOpt.get();
        ResourceKey<Level> sourceDim = sourceDimOpt.get();
        ServerLevel sourceWorld = world.getServer().getLevel(sourceDim);
        if (sourceWorld == null) {
            tell(player, Component.translatable("message.arenas_ld.configurator.invalid_spawner"));
            stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withoutSource());
            return InteractionResult.FAIL;
        }

        // Never load the stored source's chunk (it may be far away or in another dimension); keep the selection.
        if (sourceNotLoaded(player, sourceWorld, sourcePos)) {
            return InteractionResult.FAIL;
        }
        BlockEntity sourceBlockEntity = sourceWorld.getBlockEntity(sourcePos);
        if (sourceBlockEntity == null) {
            tell(player, Component.translatable("message.arenas_ld.configurator.invalid_spawner"));
            stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withoutSource());
            return InteractionResult.FAIL;
        }
        // A room source in MOB_SPAWN_POSITION mode acts through its picked spawner (chosen in the
        // tool screen's list or by clicking a linked spawner), so builders edit any of the room's
        // spawners without reselecting the tool's source.
        // The room the click works on, named in the action-bar feedback (4.48.0).
        RoomControllerBlockEntity roomContext = sourceBlockEntity instanceof RoomControllerBlockEntity r ? r : null;
        if (currentMode == Mode.MOB_SPAWN_POSITION && sourceBlockEntity instanceof RoomControllerBlockEntity room) {
            BlockEntity picked = resolveRoomSpawner(sourceWorld, room, data);
            if (picked == null) {
                tell(player, Component.translatable("message.arenas_ld.dungeon_tool.pick_spawner"), roomContext);
                return InteractionResult.FAIL;
            }
            sourcePos = picked.getBlockPos();
            sourceBlockEntity = picked;
        }

        // Selection survives mode switches, so re-validate against the current mode with a
        // mode-specific hint instead of silently no-opping.
        if (!currentMode.isValidSource(sourceBlockEntity)) {
            tell(player, Component.translatable(currentMode.selectSourceMessageKey()), roomContext);
            return InteractionResult.FAIL;
        }

        // A raid spawner linked to a raid file (4.56.0): its own positions aren't used, the file's are.
        if (sourceBlockEntity instanceof RaidBossSpawnerBlockEntity linked && linked.getRaidFileId() != null
                && (currentMode == Mode.ENTRANCE_POSITION || currentMode == Mode.MOB_SPAWN_POSITION
                || currentMode == Mode.RESPAWN_POSITION)) {
            tell(player, Component.translatableWithFallback("message.arenas_ld.raid_file.edit_the_file",
                "This instance runs the raid file %s: edit it with the Dungeon file mode (or /arenasld raid edit %s), or unlink it first.",
                linked.getRaidFileId().toString(), linked.getRaidFileId().toString()).withStyle(net.minecraft.ChatFormatting.RED),
                roomContext);
            return InteractionResult.FAIL;
        }

        ResourceKey<Level> clickedDimension = world.dimension();

        switch (currentMode) {
            case ENTRANCE_POSITION: {
                // Players enter standing ON the clicked block (one block above it), matching how
                // mob-spawn and respawn positions are placed.
                BlockPos entranceAbsolute = clickedPos.above();
                if (sourceBlockEntity instanceof DungeonBossSpawnerBlockEntity dbs) {
                    dbs.setEntrancePosition(entranceAbsolute, clickedDimension);
                } else if (sourceBlockEntity instanceof RaidBossSpawnerBlockEntity bossSpawner) {
                    bossSpawner.setEntrancePosition(entranceAbsolute, clickedDimension);
                } else if (sourceBlockEntity instanceof ArenaSpawnerBlockEntity arenaSpawner) {
                    arenaSpawner.setEntrancePosition(entranceAbsolute, clickedDimension);
                }
                tell(player, Component.translatable("message.arenas_ld.configurator.entrance_pos_set", clickedPos.toShortString(), clickedDimension.location().toString()), roomContext);
                break;
            }
            case MOB_SPAWN_POSITION: {
                if (!sourceDim.equals(clickedDimension)) {
                    tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_wrong_dimension"), roomContext);
                    return InteractionResult.FAIL;
                }
                // Mob spawns ON the clicked block (one block above it), stored relative to the spawner.
                BlockPos spawnOffset = clickedPos.above().subtract(sourcePos);
                if (sourceBlockEntity instanceof MobSpawnerBlockEntity mobSpawner) {
                    EntityDefinition def = mobSpawner.getEntityDefinition();
                    List<BlockPos> offsets = new ArrayList<>(def.spawnOffsets());
                    int spawnCount = def.spawnCount();
                    if (offsets.remove(spawnOffset)) {
                        spawnCount = Math.max(0, spawnCount - 1);
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        offsets.add(spawnOffset);
                        spawnCount = Math.min(64, spawnCount + 1);
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_added", clickedPos.toShortString(), offsets.size()), roomContext);
                    }
                    mobSpawner.setEntityDefinition(def.withSpawnOffsets(offsets).withSpawnCount(spawnCount));
                } else if (sourceBlockEntity instanceof DungeonBossSpawnerBlockEntity bossSpawner) {
                    // Boss spawner holds a single spawn position: placing replaces it, clicking the same one clears it.
                    EntityDefinition def = bossSpawner.getEntityDefinition();
                    List<BlockPos> current = def.spawnOffsets();
                    if (current.size() == 1 && current.get(0).equals(spawnOffset)) {
                        bossSpawner.setEntityDefinition(def.withSpawnOffsets(List.of()));
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        bossSpawner.setEntityDefinition(def.withSpawnOffsets(List.of(spawnOffset)));
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_added", clickedPos.toShortString(), 1), roomContext);
                    }
                } else if (sourceBlockEntity instanceof RaidBossSpawnerBlockEntity raidBossSpawner) {
                    // Raid boss spawner also holds a single spawn position: placing replaces it, clicking the same one clears it.
                    EntityDefinition def = raidBossSpawner.getEntityDefinition();
                    List<BlockPos> current = def.spawnOffsets();
                    if (current.size() == 1 && current.get(0).equals(spawnOffset)) {
                        raidBossSpawner.setEntityDefinition(def.withSpawnOffsets(List.of()));
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        raidBossSpawner.setEntityDefinition(def.withSpawnOffsets(List.of(spawnOffset)));
                        tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_added", clickedPos.toShortString(), 1), roomContext);
                    }
                }
                break;
            }
            case RESPAWN_POSITION: {
                if (!sourceDim.equals(clickedDimension)) {
                    tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_wrong_dimension"), roomContext);
                    return InteractionResult.FAIL;
                }
                // Players respawn standing ON the clicked block, stored relative to the owner.
                BlockPos respawnAbsolute = clickedPos.above();
                if (sourceBlockEntity instanceof RaidBossSpawnerBlockEntity raidBossSpawner) {
                    // Raid spawner holds multiple respawn points: clicking toggles add/remove.
                    BlockPos respawnOffset = respawnAbsolute.subtract(sourcePos);
                    if (raidBossSpawner.removeRespawnPointOffset(respawnOffset)) {
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        raidBossSpawner.addRespawnPointOffset(respawnOffset);
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_added", clickedPos.toShortString(), raidBossSpawner.getRespawnPointOffsets().size()), roomContext);
                    }
                } else if (sourceBlockEntity instanceof ArenaSpawnerBlockEntity arenaSpawner) {
                    // Arena spawner holds multiple respawn points: clicking toggles add/remove.
                    BlockPos respawnOffset = respawnAbsolute.subtract(sourcePos);
                    if (arenaSpawner.removeRespawnPointOffset(respawnOffset)) {
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        arenaSpawner.addRespawnPointOffset(respawnOffset);
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_added", clickedPos.toShortString(), arenaSpawner.getRespawnPointOffsets().size()), roomContext);
                    }
                } else if (sourceBlockEntity instanceof RoomControllerBlockEntity room) {
                    // Rooms hold multiple respawn points (players spawn at the closest one):
                    // clicking toggles add/remove, like the raid and arena spawners.
                    BlockPos respawnOffset = respawnAbsolute.subtract(sourcePos);
                    if (room.removeRespawnPointOffset(respawnOffset)) {
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        room.addRespawnPointOffset(respawnOffset);
                        tell(player, Component.translatable("message.arenas_ld.configurator.respawn_pos_added", clickedPos.toShortString(), room.getRespawnPointOffsets().size()), roomContext);
                    }
                }
                break;
            }
            case PROTECT_POSITION: {
                if (!sourceDim.equals(clickedDimension)) {
                    tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_wrong_dimension"), roomContext);
                    return InteractionResult.FAIL;
                }
                // The target spawns ON the clicked block; single position — placing replaces it,
                // clicking the same one clears it (same semantics as the room respawn point).
                BlockPos protectAbsolute = clickedPos.above();
                if (sourceBlockEntity instanceof RoomControllerBlockEntity room) {
                    if (protectAbsolute.equals(room.getProtectPos())) {
                        room.setProtectPos(null);
                        tell(player, Component.translatable("message.arenas_ld.configurator.protect_pos_removed", clickedPos.toShortString()), roomContext);
                    } else {
                        room.setProtectPos(protectAbsolute);
                        tell(player, Component.translatable("message.arenas_ld.configurator.protect_pos_set", clickedPos.toShortString()), roomContext);
                    }
                }
                break;
            }
            case GOAL_ZONE: {
                if (!sourceDim.equals(clickedDimension)) {
                    tell(player, Component.translatable("message.arenas_ld.configurator.spawn_pos_wrong_dimension"), roomContext);
                    return InteractionResult.FAIL;
                }
                // The clicked blocks themselves are the corners (the zone is the box of blocks between them,
                // inclusive). One corner set and not the other: this click is the second; else a new zone starts.
                if (sourceBlockEntity instanceof RoomControllerBlockEntity room) {
                    BlockPos a = room.getZoneCornerA();
                    BlockPos b = room.getZoneCornerB();
                    if (a != null && b == null) {
                        room.setZone(a, clickedPos);
                        tell(player, Component.translatable("message.arenas_ld.configurator.goal_zone_set",
                            Math.abs(a.getX() - clickedPos.getX()) + 1, Math.abs(a.getY() - clickedPos.getY()) + 1,
                            Math.abs(a.getZ() - clickedPos.getZ()) + 1), roomContext);
                    } else {
                        room.setZone(clickedPos, null);
                        tell(player, Component.translatable("message.arenas_ld.configurator.goal_zone_first",
                            clickedPos.toShortString()), roomContext);
                    }
                }
                break;
            }
            default:
                throw new IllegalStateException("handlePosition called for non-position mode " + currentMode);
        }

        sourceBlockEntity.setChanged();
        sourceWorld.sendBlockUpdated(sourcePos, sourceBlockEntity.getBlockState(), sourceBlockEntity.getBlockState(), 3);
        // An open editor of that block (another op's, or one left open) shows the new positions (4.48.0).
        if (sourceBlockEntity instanceof MobSpawnerBlockEntity spawner) {
            net.ledok.arenas_ld.networking.SpawnerPacketHandlers.broadcastMobSpawnerSnapshot(null, spawner);
        } else if (sourceBlockEntity instanceof RoomControllerBlockEntity room) {
            net.ledok.arenas_ld.networking.SpawnerPacketHandlers.broadcastRoomControllerSnapshot(null, room);
        }
        return InteractionResult.SUCCESS;
    }

    // ---- Air use: mode screen / clear selection ----

    @Override
    public InteractionResultHolder<ItemStack> use(Level world, Player player, InteractionHand usedHand) {
        ItemStack stack = player.getItemInHand(usedHand);
        BlockHitResult hitResult = getPlayerPOVHitResult(world, player, ClipContext.Fluid.NONE);
        if (hitResult.getType() != BlockHitResult.Type.MISS) {
            return InteractionResultHolder.pass(stack);
        }
        if (player.isShiftKeyDown()) {
            if (!world.isClientSide) {
                DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
                stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withoutSource());
                tell(player, Component.translatable("message.arenas_ld.linker.cleared_selection"));
            }
            return InteractionResultHolder.success(stack);
        }
        // The tool screen (and its room/spawner gear buttons) only for players who pass BuilderAccess.canBuild.
        if (world.isClientSide && clientModeScreenOpener != null
                && net.ledok.arenas_ld.dungeon.build.BuilderAccess.canBuild(player)) {
            clientModeScreenOpener.accept(usedHand);
        }
        return InteractionResultHolder.success(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        super.appendHoverText(stack, context, tooltipComponents, tooltipFlag);
        DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
        tooltipComponents.add(Component.translatable("tooltip.arenas_ld.linker.mode", selectedMode(data).getName()).withStyle(ChatFormatting.GRAY));
        data.sourcePos().ifPresent(pos ->
            tooltipComponents.add(Component.translatable("tooltip.arenas_ld.linker.main_spawner", pos.toShortString()).withStyle(ChatFormatting.GOLD)));
        tooltipComponents.add(Component.translatable("tooltip.arenas_ld.dungeon_tool.open_screen").withStyle(ChatFormatting.DARK_GRAY));
        tooltipComponents.add(Component.translatable("tooltip.arenas_ld.linker.shift_scroll").withStyle(ChatFormatting.DARK_GRAY));
    }

    /** Tool feedback on the action bar instead of chat (4.48.0), so a building session doesn't flood the chat. */
    public static void tell(Player player, Component message) {
        tell(player, message, null);
    }

    /**
     * Tool feedback on the action bar, naming the room it worked on when {@code context} is a Room Controller
     * ("Respawn point added · Ambush hall"), so a click on the wrong room is noticed at once.
     */
    public static void tell(Player player, Component message, @Nullable BlockEntity context) {
        Component shown = message;
        if (context instanceof RoomControllerBlockEntity room) {
            String name = room.getRoomName();
            shown = Component.translatable("message.arenas_ld.dungeon_tool.in_room", message,
                name == null || name.isBlank() ? room.getBlockPos().toShortString() : name);
        }
        player.displayClientMessage(shown, true);
    }

    /**
     * True (and an action-bar note) when the tool's stored source sits in an unloaded chunk: the click handlers
     * never call {@code getBlockEntity} there, because that would load or generate the chunk on the server thread
     * for a position the item component holds (4.48.0). The selection is kept, since a far source is not a broken
     * one; shift+right-click in air clears it.
     */
    private static boolean sourceNotLoaded(Player player, @Nullable Level sourceWorld, BlockPos sourcePos) {
        if (sourceWorld == null || net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(sourceWorld, sourcePos)) {
            return false;
        }
        tell(player, Component.translatable("message.arenas_ld.dungeon_tool.source_not_loaded", sourcePos.toShortString()));
        return true;
    }

    private static void selectSource(ItemStack stack, BlockPos pos, ResourceKey<Level> dimension, DungeonToolDataComponent data) {
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withSource(pos, dimension));
    }

    /** The tool's source as a room controller in the given world, or null. */
    @Nullable
    public static RoomControllerBlockEntity sourceRoom(Level world, DungeonToolDataComponent data) {
        if (data.sourcePos().isEmpty() || data.sourceDimension().isEmpty()
                || !data.sourceDimension().get().equals(world.dimension())) {
            return null;
        }
        // isLoaded first: never load a chunk for the tool's stored source (4.48.0).
        return net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(world, data.sourcePos().get())
            && world.getBlockEntity(data.sourcePos().get()) instanceof RoomControllerBlockEntity room ? room : null;
    }

    /**
     * The room's picked spawner as a live, still-linked spawner block entity, or null when none
     * is picked, the link was removed, or the block is gone.
     */
    @Nullable
    public static BlockEntity resolveRoomSpawner(Level world, RoomControllerBlockEntity room, DungeonToolDataComponent data) {
        if (data.spawnerPos().isEmpty()) {
            return null;
        }
        BlockPos pos = data.spawnerPos().get();
        if (!room.getSpawnerPositions().contains(pos)) {
            return null;
        }
        BlockEntity be = net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(world, pos) ? world.getBlockEntity(pos) : null;
        return Mode.MOB_SPAWN_POSITION.isValidSource(be) ? be : null;
    }
}
