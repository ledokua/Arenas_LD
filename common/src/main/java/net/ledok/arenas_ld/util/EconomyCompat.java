package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;
import java.util.UUID;

public final class EconomyCompat {
    private static final Class<?> MANAGER_CLASS;
    private static final Method GET_INSTANCE;
    private static final Method DELIVER_CURRENCY;
    private static final Method DELIVER_ITEM;
    private static final Method GIVE;
    /** Economy_LD 1.0.9+: give(uuid, name, amount, type, note), credited and logged in one database transaction. */
    private static final Method GIVE_LOGGED;
    /** logTransaction(type, from, to, amount, note): the log row for older builds and for mailed coins. */
    private static final Method LOG;

    static {
        Class<?> managerClass = null;
        Method getInstance = null;
        Method currency = null;
        Method item = null;
        Method give = null;
        Method giveLogged = null;
        Method log = null;
        try {
            managerClass = Class.forName("net.ledok.economy_ld.manager.EconomyManager");
            getInstance = managerClass.getMethod("getInstance");
            currency = managerClass.getMethod("deliverCurrency", UUID.class, long.class, String.class);
        } catch (ClassNotFoundException e) {
            managerClass = null; // Economy_LD not installed
        } catch (Throwable e) {
            ArenasLdMod.LOGGER.warn("[Arenas] Economy_LD found but its API doesn't match; currency rewards are off", e);
            managerClass = null;
            getInstance = null;
            currency = null;
        }
        if (managerClass != null) {
            // Optional: newer API. Looked up on their own so an older Economy_LD build keeps the
            // required currency path working (giveCurrency falls back to deliverCurrency).
            item = optionalMethod(managerClass, "deliverItem", UUID.class, ItemStack.class, int.class, String.class);
            give = optionalMethod(managerClass, "give", UUID.class, String.class, long.class);
            giveLogged = optionalMethod(managerClass, "give", UUID.class, String.class, long.class, String.class, String.class);
            log = optionalMethod(managerClass, "logTransaction", String.class, UUID.class, UUID.class, long.class, String.class);
        }
        MANAGER_CLASS = managerClass;
        GET_INSTANCE = getInstance;
        DELIVER_CURRENCY = currency;
        DELIVER_ITEM = item;
        GIVE = give;
        GIVE_LOGGED = giveLogged;
        LOG = log;
    }

    private EconomyCompat() {
    }

    private static Method optionalMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
        try {
            return owner.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** A failed call loses a reward, so it must at least leave a trace in the log. */
    private static void logFailure(String call, UUID playerUuid, Throwable t) {
        Throwable cause = t instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null
            ? ite.getCause() : t;
        ArenasLdMod.LOGGER.warn("[Arenas] Economy_LD {} failed for {}; that reward was not delivered", call, playerUuid, cause);
    }

    public static boolean isAvailable() {
        return MANAGER_CLASS != null && GET_INSTANCE != null && DELIVER_CURRENCY != null;
    }

    private static Object managerInstance() {
        if (GET_INSTANCE == null) {
            return null;
        }
        try {
            return GET_INSTANCE.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Deposits currency straight into the player's wallet balance (not the claimable inbox).
     * Use for online players so the reward lands the moment the popup shows it; falls back to
     * {@link #deliverCurrency} when the running Economy_LD build predates the wallet API.
     */
    public static void giveCurrency(UUID playerUuid, String username, long amount, String reason) {
        if (playerUuid == null || amount <= 0L) {
            return;
        }
        if (GIVE == null || username == null || username.isBlank()) {
            deliverCurrency(playerUuid, amount, reason);
            return;
        }
        Object instance = managerInstance();
        if (instance == null) {
            return;
        }
        try {
            watch("give", playerUuid, GIVE.invoke(instance, playerUuid, username, amount)); // 4.61.0 (audit M16)
        } catch (Throwable t) {
            logFailure("give", playerUuid, t);
        }
    }

    /**
     * {@link #giveCurrency(UUID, String, long, String)} that also leaves an Economy_LD transaction row (4.53.3): type
     * {@code reason} (RAID_REWARD, DUNGEON_REWARD, ARENA_REWARD), {@code note} what paid ("arenas_ld:void_blossom ·
     * nightmare · Lv 40"). Uses the logged give of Economy_LD 1.0.9+, else the plain give plus logTransaction.
     */
    public static void giveCurrency(UUID playerUuid, String username, long amount, String reason, String note) {
        if (playerUuid == null || amount <= 0L) {
            return;
        }
        if (GIVE_LOGGED != null && username != null && !username.isBlank()) {
            Object instance = managerInstance();
            if (instance == null) {
                return;
            }
            try {
                watch("give", playerUuid, GIVE_LOGGED.invoke(instance, playerUuid, username, amount, reason, note));
            } catch (Throwable t) {
                logFailure("give", playerUuid, t);
            }
            return;
        }
        giveCurrency(playerUuid, username, amount, reason);
        logTransaction(reason, playerUuid, amount, note);
    }

    /** {@link #deliverCurrency(UUID, long, String)} (mailed coins) plus a transaction row noting "mailed" (4.53.3). */
    public static void deliverCurrency(UUID playerUuid, long amount, String reason, String note) {
        if (playerUuid == null || amount <= 0L) {
            return;
        }
        deliverCurrency(playerUuid, amount, reason);
        logTransaction(reason, playerUuid, amount, note == null || note.isBlank() ? "mailed" : note + " · mailed");
    }

    /** A transaction row: from the server (no sender) to the player. Nothing when Economy_LD has no logTransaction. */
    private static void logTransaction(String type, UUID playerUuid, long amount, String note) {
        if (LOG == null) {
            return;
        }
        Object instance = managerInstance();
        if (instance == null) {
            return;
        }
        try {
            watch("logTransaction", playerUuid, LOG.invoke(instance, type == null ? "ARENA_REWARD" : type, null,
                playerUuid, amount, note));
        } catch (Throwable t) {
            ArenasLdMod.LOGGER.warn("[Arenas] Economy_LD logTransaction failed for {} ({} {})", playerUuid, type, amount, t);
        }
    }

    /** Logs an Economy_LD call whose future fails later (the database runs it on its own thread). */
    private static void watch(String call, UUID playerUuid, Object result) {
        if (result instanceof java.util.concurrent.CompletableFuture<?> future) {
            future.whenComplete((ok, error) -> {
                if (error != null) {
                    ArenasLdMod.LOGGER.warn("[Arenas] Economy_LD {} failed for {}", call, playerUuid, error);
                }
            });
        }
    }

    public static void deliverCurrency(UUID playerUuid, long amount, String reason) {
        if (!isAvailable() || playerUuid == null || amount <= 0L) {
            return;
        }
        Object instance = managerInstance();
        if (instance == null) {
            return;
        }
        try {
            // 4.61.0 (audit M16): the returned future is watched too.
            watch("deliverCurrency", playerUuid,
                DELIVER_CURRENCY.invoke(instance, playerUuid, amount, reason == null ? "ARENA_REWARD" : reason));
        } catch (Throwable t) {
            logFailure("deliverCurrency", playerUuid, t);
        }
    }

    public static void deliverCurrencyByName(MinecraftServer server, String username, long amount, String reason) {
        if (!isAvailable() || server == null || username == null || username.isBlank() || amount <= 0L) {
            return;
        }
        UUID uuid = resolveUuid(server, username);
        if (uuid != null) {
            deliverCurrency(uuid, amount, reason);
        }
    }

    /**
     * 4.61.0 (audit M16): whether items can go to the Economy_LD inbox: {@link #isAvailable()} checks only the
     * currency API, and a build without {@code deliverItem} (or without an instance yet) would lose them.
     */
    public static boolean isItemInboxAvailable() {
        return MANAGER_CLASS != null && DELIVER_ITEM != null && managerInstance() != null;
    }

    /**
     * Mails {@code quantity} of {@code stack} to the player's Economy_LD inbox. 4.61.0 (audit M16): returns whether
     * Economy_LD took the item (method and instance present, the call did not throw, and its future did not already
     * fail); on false the caller still holds the item and must put it somewhere (drop it at the player's feet). A
     * future that fails later (database thread) is logged with the item, so an admin can give it back.
     */
    public static boolean deliverItem(UUID playerUuid, ItemStack stack, int quantity, String reason) {
        if (DELIVER_ITEM == null || playerUuid == null) {
            return false;
        }
        if (stack == null || stack.isEmpty() || quantity <= 0) {
            return true; // nothing to deliver, nothing lost
        }
        Object instance = managerInstance();
        if (instance == null) {
            return false;
        }
        String what = quantity + "x " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
        try {
            Object result = DELIVER_ITEM.invoke(instance, playerUuid, stack, quantity,
                reason == null ? "ARENA_REWARD" : reason);
            if (result instanceof java.util.concurrent.CompletableFuture<?> future && future.isCompletedExceptionally()) {
                future.exceptionally(error -> {
                    logFailure("deliverItem (" + what + ")", playerUuid, error);
                    return null;
                });
                return false;
            }
            watch("deliverItem (" + what + ", " + reason + "; the item is lost unless given back)", playerUuid, result);
            return true;
        } catch (Throwable t) {
            logFailure("deliverItem (" + what + ")", playerUuid, t);
            return false;
        }
    }

    private static UUID resolveUuid(MinecraftServer server, String username) {
        var online = server.getPlayerList().getPlayerByName(username);
        if (online != null) {
            return online.getUUID();
        }
        var cache = server.getProfileCache();
        if (cache == null) {
            return null;
        }
        return cache.get(username).map(profile -> profile.getId()).orElse(null);
    }
}
