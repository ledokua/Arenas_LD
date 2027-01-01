package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Prisms_LD's rescue module (optional, by reflection): a deadly hit puts a run player on the ground, where the party can
 * help them up, before the run counts it as a death. Runs stop deaths themselves ({@link LivingEntityHooks}), so they
 * have to ask. On the ground a player is still an ACTIVE participant with 1 health; when their time is over, the module
 * deals the deadly hit again and {@link #goDown} is false.
 *
 * <p>And its relics module: helping someone up costs a relic charge, and all charges come back at a dungeon's boss room
 * and on the way home ({@link #refillRelics}). At the start of a run that mod gives them back itself. Server thread only.
 *
 * <p>And its own effects (Rampage, Unstoppable): a run stops Minecraft's death, so it tells them of one
 * ({@link #died}) and of its end ({@link #runOver}). A new attempt that mod sees itself.
 */
public final class RescueCompat {
    /** What runs need from the module; a game test puts its own in ({@link #replaceForTest}). */
    public interface Rescue {
        /** The deadly hit: true when the player lies on the ground now and nothing more is to be done. */
        boolean goDown(ServerPlayer player, @Nullable DamageSource source);

        /** They stand again at once, for free; nothing when they weren't down. */
        void standUp(ServerPlayer player);

        boolean isDown(ServerPlayer player);
    }

    private static final Rescue NONE = new Rescue() {
        @Override
        public boolean goDown(ServerPlayer player, @Nullable DamageSource source) {
            return false;
        }

        @Override
        public void standUp(ServerPlayer player) {
        }

        @Override
        public boolean isDown(ServerPlayer player) {
            return false;
        }
    };

    private static Rescue rescue = find();
    /** {@code RelicService.refill}; null without the relics module. */
    private static java.util.function.@Nullable Consumer<ServerPlayer> refill = findRefill();
    /** {@code EffectsApi.happened}; null without the effects module (Prisms_LD before 0.5.0). */
    private static java.util.function.@Nullable BiConsumer<ServerPlayer, String> effects = findEffects();

    private RescueCompat() {
    }

    private static Rescue find() {
        Class<?> api;
        try {
            api = Class.forName("net.ledok.prisms_ld.rescue.RescueApi");
        } catch (ClassNotFoundException | LinkageError e) {
            return NONE; // not installed, or a version without the rescue module
        }
        try {
            Method goDown = api.getMethod("goDown", ServerPlayer.class, DamageSource.class);
            Method standUp = api.getMethod("standUp", ServerPlayer.class);
            Method isDown = api.getMethod("isDown", net.minecraft.world.entity.player.Player.class);
            return new Rescue() {
                @Override
                public boolean goDown(ServerPlayer player, @Nullable DamageSource source) {
                    return call(goDown, player, source);
                }

                @Override
                public void standUp(ServerPlayer player) {
                    call(standUp, player);
                }

                @Override
                public boolean isDown(ServerPlayer player) {
                    return call(isDown, player);
                }
            };
        } catch (NoSuchMethodException | LinkageError e) {
            ArenasLdMod.LOGGER.warn("Prisms_LD's rescue module has changed: players in runs can't be helped up", e);
            return NONE;
        }
    }

    private static java.util.function.@Nullable Consumer<ServerPlayer> findRefill() {
        try {
            Method method = Class.forName("net.ledok.prisms_ld.relics.service.RelicService").getMethod("refill", ServerPlayer.class);
            return player -> {
                try {
                    method.invoke(null, player);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    ArenasLdMod.LOGGER.error("Prisms_LD's relics module failed: no charges back at boss rooms and run ends until the next restart", e);
                    refill = null;
                }
            };
        } catch (ReflectiveOperationException | LinkageError e) {
            return null; // not installed, or a version without the relics module
        }
    }

    private static java.util.function.@Nullable BiConsumer<ServerPlayer, String> findEffects() {
        try {
            Method method = Class.forName("net.ledok.effects_ld.api.EffectsApi").getMethod("happened", ServerPlayer.class, String.class);
            return (player, what) -> {
                try {
                    method.invoke(null, player, what);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    ArenasLdMod.LOGGER.error("Prisms_LD's effects module failed ({}): its effects outlast deaths in runs and run ends until "
                        + "the next restart", what, e);
                    effects = null;
                }
            };
        } catch (ReflectiveOperationException | LinkageError e) {
            return null; // not installed, or a version without the effects module
        }
    }

    /** A module that fails once is not asked again: then runs handle deaths as without it. */
    private static boolean call(Method method, Object... args) {
        try {
            return (boolean) method.invoke(null, args);
        } catch (ReflectiveOperationException | RuntimeException e) {
            ArenasLdMod.LOGGER.error("Prisms_LD's rescue module failed ({}): players in runs can't be helped up until the "
                + "next restart", method.getName(), e);
            rescue = NONE;
            return false;
        }
    }

    /**
     * Prisms_LD's rescue module is there. Then a deadly hit only injures a player, and one who really dies in a dungeon or
     * raid is out until the party wins ({@code oneLife()} of the runs): no respawn, no time penalty, and the lobby doesn't
     * offer hardcore (LeDok 2026-12-25). Arenas keep their rules. The client asks this too, for the lobby's texts.
     */
    public static boolean available() {
        return rescue != NONE;
    }

    /** To the player who died with one life each. */
    public static net.minecraft.network.chat.Component outMessage(boolean hardcore) {
        return ServerTexts.withFallbacks(net.minecraft.network.chat.Component.translatable(hardcore
            ? "message.arenas_ld.run.hardcore_out" : "message.arenas_ld.run.fallen_out").withStyle(net.minecraft.ChatFormatting.RED));
    }

    /** To the rest of the party. */
    public static net.minecraft.network.chat.Component outPartyMessage(boolean hardcore, String name) {
        return ServerTexts.withFallbacks(net.minecraft.network.chat.Component.translatable(hardcore
            ? "message.arenas_ld.run.hardcore_out_party" : "message.arenas_ld.run.fallen_out_party", name)
            .withStyle(net.minecraft.ChatFormatting.RED));
    }

    public static boolean goDown(ServerPlayer player, @Nullable DamageSource source) {
        return rescue.goDown(player, source);
    }

    public static void standUp(ServerPlayer player) {
        rescue.standUp(player);
    }

    /** The run is over, or revives everyone: whoever of these players is online and on the ground stands. */
    public static void standUp(net.minecraft.server.MinecraftServer server, Iterable<UUID> players) {
        if (rescue == NONE) return;
        for (UUID uuid : players) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player != null) rescue.standUp(player);
        }
    }

    public static boolean isDown(ServerPlayer player) {
        return rescue.isDown(player);
    }

    /** All of the player's relic charges come back. */
    public static void refillRelics(ServerPlayer player) {
        if (refill != null) refill.accept(player);
    }

    /** The run takes the player's death: their Prisms_LD effects that end by one end now. */
    public static void died(ServerPlayer player) {
        if (effects != null) effects.accept(player, "death");
    }

    /** The run is over for the player: the same for what ends by that. Harmless when told twice. */
    public static void runOver(ServerPlayer player) {
        if (effects != null) effects.accept(player, "run_over");
    }

    /** For game tests; returns what was there, to put back. */
    public static java.util.function.@Nullable BiConsumer<ServerPlayer, String> replaceEffectsForTest(
            java.util.function.@Nullable BiConsumer<ServerPlayer, String> other) {
        java.util.function.BiConsumer<ServerPlayer, String> before = effects;
        effects = other;
        return before;
    }

    /** For game tests; returns what was there, to put back. */
    public static java.util.function.@Nullable Consumer<ServerPlayer> replaceRefillForTest(
            java.util.function.@Nullable Consumer<ServerPlayer> other) {
        java.util.function.Consumer<ServerPlayer> before = refill;
        refill = other;
        return before;
    }

    /** For game tests; returns what was there, to put back. */
    public static Rescue replaceForTest(Rescue other) {
        Rescue before = rescue;
        rescue = other;
        return before;
    }
}
