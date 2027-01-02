package net.ledok.arenas_ld.platform;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/**
 * Loader-neutral server event lists. Common code adds listeners; each loader's glue fires them
 * from its own events (Fabric API callbacks, the NeoForge event bus).
 */
public final class ArenasEvents {
    private ArenasEvents() {}

    public static final List<Consumer<MinecraftServer>> SERVER_TICK_END = new CopyOnWriteArrayList<>();
    /** The worlds are loaded and the server is about to tick. */
    public static final List<Consumer<MinecraftServer>> SERVER_STARTED = new CopyOnWriteArrayList<>();
    public static final List<Consumer<MinecraftServer>> SERVER_STOPPING = new CopyOnWriteArrayList<>();
    public static final List<Consumer<MinecraftServer>> SERVER_STOPPED = new CopyOnWriteArrayList<>();

    /** A player finished joining (still inside the join handshake — defer teleports a tick). */
    public static final List<BiConsumer<ServerPlayer, MinecraftServer>> PLAYER_JOIN = new CopyOnWriteArrayList<>();
    /** A player is disconnecting; on the server thread, still in the player list and not saved yet. */
    public static final List<BiConsumer<ServerPlayer, MinecraftServer>> PLAYER_DISCONNECT = new CopyOnWriteArrayList<>();

    public static final List<Consumer<CommandDispatcher<CommandSourceStack>>> REGISTER_COMMANDS = new CopyOnWriteArrayList<>();

    /**
     * A server data-pack reload listener (loaded with the world and on {@code /reload}). The factory gets that
     * load's registries, so the listener can decode registry-backed data (item components, enchantments).
     */
    public record DataReloadListener(net.minecraft.resources.ResourceLocation id,
                                     java.util.function.Function<net.minecraft.core.HolderLookup.Provider,
                                         net.minecraft.server.packs.resources.PreparableReloadListener> factory) {
    }

    /** Data-pack listeners; each loader's glue registers them once, so add them during common init. */
    public static final List<DataReloadListener> SERVER_DATA_RELOAD = new CopyOnWriteArrayList<>();

    /**
     * Returns true to cancel a right-click with {@code hand} — using the item in the air, on a
     * block, or on an entity. Fired on both sides; check for a server player yourself.
     */
    public static final List<BiPredicate<Player, InteractionHand>> USE_BLOCKED = new CopyOnWriteArrayList<>();

    /** A right-click on the block at a position; true cancels it. Fired on both sides; check for a server player yourself. */
    @FunctionalInterface
    public interface BlockUseCheck {
        boolean blocked(Player player, InteractionHand hand, net.minecraft.core.BlockPos pos);
    }

    public static final List<BlockUseCheck> BLOCK_USE_BLOCKED = new CopyOnWriteArrayList<>();

    /** The item checks ({@link #USE_BLOCKED}) and then the block ones ({@link #BLOCK_USE_BLOCKED}). */
    public static boolean isBlockUseBlocked(Player player, InteractionHand hand, net.minecraft.core.BlockPos pos) {
        if (isUseBlocked(player, hand)) {
            return true;
        }
        for (BlockUseCheck check : BLOCK_USE_BLOCKED) {
            if (check.blocked(player, hand, pos)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isUseBlocked(Player player, InteractionHand hand) {
        for (BiPredicate<Player, InteractionHand> check : USE_BLOCKED) {
            if (check.test(player, hand)) {
                return true;
            }
        }
        return false;
    }

    public static void fire(List<Consumer<MinecraftServer>> event, MinecraftServer server) {
        for (Consumer<MinecraftServer> listener : event) {
            // Isolated: one failing listener must not skip the others (e.g. a SERVER_STOPPED
            // cleanup, leaking state into the next singleplayer world).
            try {
                listener.accept(server);
            } catch (RuntimeException | LinkageError e) {
                net.ledok.arenas_ld.ArenasLdMod.LOGGER.error("[Arenas] Server event listener failed", e);
            }
        }
    }

    public static void firePlayer(List<BiConsumer<ServerPlayer, MinecraftServer>> event, ServerPlayer player,
                                  MinecraftServer server) {
        for (BiConsumer<ServerPlayer, MinecraftServer> listener : event) {
            // Isolated: listeners are raid, dungeon, arena, then spectator handling in turn; one
            // failure must not skip the rest (a skipped disconnect handler never starts its grace
            // timer) nor escape into vanilla's login/logout code.
            try {
                listener.accept(player, server);
            } catch (RuntimeException | LinkageError e) {
                net.ledok.arenas_ld.ArenasLdMod.LOGGER.error("[Arenas] Player event listener failed for {}",
                    player.getGameProfile().getName(), e);
            }
        }
    }
}
