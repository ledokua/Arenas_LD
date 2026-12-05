package net.ledok.arenas_ld.raid.file;

import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.dungeon.file.ActivityFiles;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.dungeon.file.DungeonFileTool.Action;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.packet.RaidFileViewPayload;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Dungeon Tool's file mode on a Raid Boss Spawner (4.57.0, docs/PLAN-raid-files.md step 5): select a raid spawner
 * that runs a raid file, pick an action in the tool screen (arena box corner A/B, entrance, respawn point, boss spot),
 * then click blocks. Entrance, respawns and the boss stand on top of the clicked block; respawns toggle. Every edit is
 * written to the file's working copy ({@code config/arenas_ld/raids/}) and loaded at once; a raid already running keeps
 * the file it started with.
 */
public final class RaidFileTool {
    private RaidFileTool() {
    }

    @Nullable
    static RaidFile current(ResourceLocation id) {
        ActivityFiles.Entry<RaidFile> entry = RaidFiles.FILES.get(id);
        return entry == null ? null : entry.file();
    }

    /** The tool's selected raid spawner, when it is loaded. */
    @Nullable
    public static RaidBossSpawnerBlockEntity source(ServerPlayer player, DungeonToolDataComponent data) {
        if (data.sourcePos().isEmpty() || data.sourceDimension().isEmpty()) {
            return null;
        }
        ServerLevel level = player.server.getLevel(data.sourceDimension().get());
        if (level == null || !BuilderAccess.ready(level, data.sourcePos().get())) {
            return null;
        }
        return level.getBlockEntity(data.sourcePos().get()) instanceof RaidBossSpawnerBlockEntity s ? s : null;
    }

    public static RaidFileViewPayload view(ServerLevel level, BlockPos anchor, ResourceLocation id, RaidFile file) {
        return new RaidFileViewPayload(level.dimension(), anchor, id.toString(), file.box().map(DungeonFile.Box::a),
            file.box().map(DungeonFile.Box::b), file.entrance(), file.respawns(), file.bossPos(), file.boss().mobId());
    }

    /** Sends the raid view of {@code spawner}, or clears it when it runs no loaded file. */
    public static void sendView(ServerPlayer player, RaidBossSpawnerBlockEntity spawner) {
        ServerLevel level = (ServerLevel) spawner.getLevel();
        ResourceLocation id = spawner.getRaidFileId();
        RaidFile file = id == null ? null : current(id);
        ArenasNetwork.sendToPlayer(player, file == null || level == null
            ? RaidFileViewPayload.none(player.serverLevel().dimension())
            : view(level, spawner.getBlockPos(), id, file));
    }

    /** Selects {@code spawner} as the tool's source (keeping the picked action when it was a raid spawner too). */
    public static void select(ServerPlayer player, ServerLevel world, ItemStack stack, DungeonToolDataComponent data,
                              RaidBossSpawnerBlockEntity spawner) {
        ResourceLocation id = spawner.getRaidFileId();
        BlockPos pos = spawner.getBlockPos();
        if (id == null) {
            DungeonToolItem.tell(player, Component.translatableWithFallback("message.arenas_ld.raid_file.tool.no_link",
                "This raid spawner runs no raid file. Make one from its setup: /arenasld raid new <id> %s %s %s",
                pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.YELLOW));
            return;
        }
        boolean wasRaid = source(player, data) != null;
        DungeonToolDataComponent selected = data.withSource(pos, world.dimension());
        Action keep = Action.of(data.fileAction());
        selected = selected.withFileTarget(Optional.empty(),
            (wasRaid && Action.RAID.contains(keep) ? keep : Action.ENTRANCE).ordinal());
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, selected);
        RaidFile file = current(id);
        DungeonToolItem.tell(player, file == null
            ? Component.translatableWithFallback("message.arenas_ld.raid_file.tool.selected_missing",
                "Selected the raid spawner of %s, but that file isn't loaded (/arenasld raid list).", id.toString())
                .withStyle(ChatFormatting.YELLOW)
            : Component.translatableWithFallback("message.arenas_ld.raid_file.tool.selected",
                "Selected raid file %s. Right-click the air to pick what clicks do (box, entrance, respawn, boss).",
                id.toString()));
        sendView(player, spawner);
    }

    /** A world click in file mode while a raid spawner is (or gets) selected. */
    public static void click(ServerPlayer player, ServerLevel world, BlockPos clicked, ItemStack stack,
                             DungeonToolDataComponent data) {
        RaidBossSpawnerBlockEntity source = source(player, data);
        if (world.getBlockEntity(clicked) instanceof RaidBossSpawnerBlockEntity other
                && (source == null || !other.getBlockPos().equals(source.getBlockPos()))) {
            select(player, world, stack, data, other);
            return;
        }
        if (source == null) {
            tell(player, "select_source", "Click a Raid Boss Spawner that runs a raid file first.");
            return;
        }
        if (!world.dimension().equals(data.sourceDimension().orElse(null))) {
            tell(player, "other_dimension", "That block is in another dimension than the selected raid spawner.");
            return;
        }
        ResourceLocation id = source.getRaidFileId();
        RaidFile file = id == null ? null : current(id);
        if (file == null) {
            tell(player, "no_file", "The selected raid spawner has no loaded raid file (/arenasld raid new or link).");
            return;
        }
        BlockPos anchor = source.getBlockPos();
        Action action = Action.of(data.fileAction());
        BlockPos on = clicked.above().subtract(anchor); // where a player or the boss stands
        Component done;
        switch (action) {
            case BOX_A, BOX_B -> {
                BlockPos at = clicked.subtract(anchor);
                DungeonFile.Box old = file.box().orElse(new DungeonFile.Box(at, at));
                file = file.withBox(Optional.of(action == Action.BOX_B ? new DungeonFile.Box(old.a(), at)
                    : new DungeonFile.Box(at, old.b())));
                done = Component.translatableWithFallback("message.arenas_ld.raid_file.tool.box",
                    "Arena box corner %s at %s.", action == Action.BOX_A ? "A" : "B", clicked.toShortString());
            }
            case ENTRANCE -> {
                file = file.withEntrance(on);
                done = Component.translatableWithFallback("message.arenas_ld.raid_file.tool.entrance",
                    "Entrance on %s.", clicked.toShortString());
            }
            case RESPAWN -> {
                List<BlockPos> respawns = new ArrayList<>(file.respawns());
                boolean removed = respawns.remove(on);
                if (!removed) {
                    respawns.add(on);
                }
                file = file.withRespawns(respawns);
                done = removed
                    ? Component.translatableWithFallback("message.arenas_ld.raid_file.tool.respawn.removed",
                        "Respawn point on %s removed.", clicked.toShortString())
                    : Component.translatableWithFallback("message.arenas_ld.raid_file.tool.respawn.added",
                        "Respawn point on %s added (%s).", clicked.toShortString(), respawns.size());
            }
            case BOSS -> {
                DungeonFile.Spawn b = file.boss();
                // The boss appears at "at" + its first offset: keep "at", move the offset.
                file = file.withBoss(new DungeonFile.Spawn(b.at(), b.mobId(), b.spawnCount(), List.of(on.subtract(b.at())),
                    b.wave(), b.attributes(), b.equipment(), b.nbt(), b.splitStrength(), b.name(), b.scaleMinions(),
                    b.boss()));
                done = Component.translatableWithFallback("message.arenas_ld.raid_file.tool.boss",
                    "The boss (%s) appears on %s.", b.mobId(), clicked.toShortString());
            }
            default -> {
                tell(player, "pick_action", "Pick what clicks do: right-click the air with the tool.");
                return;
            }
        }
        try {
            RaidFileCommands.save(player.server, id, file);
        } catch (java.io.IOException e) {
            tell(player, "write_failed", "Could not write the file: %s", String.valueOf(e.getMessage()));
            return;
        }
        DungeonToolItem.tell(player, done);
        ArenasNetwork.sendToPlayer(player, view(world, anchor, id, file));
    }

    /** From the tool screen: what clicks do. Builders only; only the raid actions. */
    public static void setAction(ServerPlayer player, ItemStack stack, DungeonToolDataComponent data, int action) {
        if (!BuilderAccess.canBuild(player) || !Action.RAID.contains(Action.of(action))) {
            return;
        }
        stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data.withFileTarget(Optional.empty(), action));
    }

    private static void tell(ServerPlayer player, String code, String english, Object... args) {
        DungeonToolItem.tell(player, Component.translatableWithFallback("message.arenas_ld.raid_file.tool." + code,
            english, args).withStyle(ChatFormatting.YELLOW));
    }
}
