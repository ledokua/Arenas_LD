package net.ledok.arenas_ld.dungeon.build;

import net.ledok.arenas_ld.activity.AdminLog;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * The one gate for every room, mob spawner, dungeon boss spawner and raid boss spawner edit (4.48.0).
 *
 * <ul>
 *   <li><b>Who:</b> permission level 2 (operators). The editor blocks open on the same gate, so a creative
 *       non-op is told "no permission" up front instead of getting a screen whose Save silently did nothing.
 *       The Dungeon Tool's block actions and mode screen use {@link #canBuild} too (Door mode also needs creative,
 *       because Phase Blocks have no interaction shape otherwise).</li>
 *   <li><b>Where:</b> any distance, in the sender's own dimension. Builders open these screens from the Dungeon
 *       Tool and the boss spawner's room list, so there is no reach check.</li>
 *   <li><b>Never loads chunks:</b> a block in an unloaded chunk is refused (action bar), because
 *       {@code getBlockEntity} on an unloaded position would load or generate the chunk on the server thread for
 *       a client-chosen position.</li>
 *   <li><b>Live edits are allowed</b> (LeDok 2026-11-28): an instance with a run or countdown is not refused.
 *       Room and spawner settings are read when a wave spawns, so an edit takes effect from the next wave.</li>
 * </ul>
 *
 * Every block handed out is recorded with {@link AdminLog#touch(ServerPlayer, BlockEntity)}, so the edit that
 * follows lands in the admin change log with its old → new values, and marks the Instance Overviews showing it for a
 * refresh ({@link net.ledok.arenas_ld.activity.InstanceOverview#changed}).
 *
 * <p>A far instance's chunks are loaded on purpose only by the Instance Overview, through non-ticking edit tickets
 * ({@link net.ledok.arenas_ld.util.EditChunkTickets}); while those are held, edits from any distance pass the
 * loaded check here.
 */
public final class BuilderAccess {
    private BuilderAccess() {
    }

    /** Whether the player may open and save room, spawner and boss spawner editors. */
    public static boolean canBuild(Player player) {
        return player.hasPermissions(2);
    }

    /**
     * The block entity of the given type at {@code pos} in the player's level, ready to edit, or null (the player
     * was told why when it is a permission or loading problem). Logs the touch for the admin change log.
     */
    public static <T> @Nullable T editable(ServerPlayer player, BlockPos pos, Class<T> type) {
        BlockEntity be = editable(player, pos);
        return type.isInstance(be) ? type.cast(be) : null;
    }

    /** {@link #editable(ServerPlayer, BlockPos, Class)} for any block entity. */
    public static @Nullable BlockEntity editable(ServerPlayer player, BlockPos pos) {
        BlockEntity be = loaded(player, pos);
        if (be != null) {
            AdminLog.touch(player, be);
            // Open Instance Overviews showing this block are sent again after the edit (4.48.0).
            net.ledok.arenas_ld.activity.InstanceOverview.changed(be.getLevel(), pos);
            // An editor opened from a closed overview keeps that overview's chunks a while longer.
            net.ledok.arenas_ld.activity.InstanceOverview.touched(player, pos);
        }
        return be;
    }

    /**
     * Like {@link #editable(ServerPlayer, BlockPos)} but without the change-log touch: for opening a menu, which is
     * not an edit by itself.
     */
    public static @Nullable BlockEntity loaded(ServerPlayer player, BlockPos pos) {
        if (!canBuild(player)) {
            player.sendSystemMessage(Component.translatable("message.arenas_ld.room_controller.no_permission")
                .withStyle(ChatFormatting.RED));
            return null;
        }
        Level level = player.level();
        if (!ready(level, pos)) {
            player.displayClientMessage(Component.translatable("message.arenas_ld.builder.not_loaded", pos.toShortString())
                .withStyle(ChatFormatting.YELLOW), true);
            return null;
        }
        return level.getBlockEntity(pos);
    }

    /** The block entity at {@code pos} if its chunk is loaded, else null. Never loads anything. */
    public static @Nullable BlockEntity ifLoaded(@Nullable Level level, BlockPos pos) {
        return level != null && ready(level, pos) ? level.getBlockEntity(pos) : null;
    }

    /**
     * Whether the chunk at {@code pos} is really there, so {@code getBlockEntity} returns at once. On the server
     * {@link Level#isLoaded} only says the chunk has a high enough ticket level: right after a ticket is added (the
     * Instance Overview's edit tickets) it is already true for several ticks while the chunk still loads or
     * generates, and a {@code getBlockEntity} then would wait for it on the server thread. So the full chunk must be
     * present too ({@code getChunkNow}, main thread only; off it this says false).
     */
    public static boolean ready(Level level, BlockPos pos) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        return !(level instanceof net.minecraft.server.level.ServerLevel serverLevel)
            || serverLevel.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /**
     * Whether an open menu's block is still there; false (close) for an unloaded chunk instead of loading it. Called
     * every tick by the editor menus' {@code stillValid}, it also keeps the chunks of an Instance Overview that opened
     * this editor held while the editor stays open ({@link net.ledok.arenas_ld.activity.InstanceOverview#touched}).
     */
    public static boolean stillThere(Player player, BlockPos pos, Class<? extends BlockEntity> type) {
        boolean there = type.isInstance(ifLoaded(player.level(), pos));
        if (there) {
            net.ledok.arenas_ld.activity.InstanceOverview.touched(player, pos);
        }
        return there;
    }
}
