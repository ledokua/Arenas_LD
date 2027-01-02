package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.api.ArenasApi;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Clickable prompts (4.58.0): Arenas asks a registered {@link ArenasApi.PromptProvider} (Eden_LD's click layer) to show
 * a button, and the provider reports presses back through {@link ArenasApi#promptPressed}. Presses go to the handler
 * registered for the id's path prefix (e.g. {@code room_start/}). Without a provider, {@link #show} returns false and
 * the caller uses its own fallback (a chat line).
 */
public final class RunPrompts {
    @Nullable public static volatile ArenasApi.PromptProvider provider;
    private static final Map<String, BiConsumer<ServerPlayer, ResourceLocation>> HANDLERS = new ConcurrentHashMap<>();

    private static final java.util.Set<String> FAILED = ConcurrentHashMap.newKeySet();

    private RunPrompts() {
    }

    /** Arenas' own prompts: presses of {@code arenas_ld:<prefix>...} go to {@code handler}. */
    public static void handle(String prefix, BiConsumer<ServerPlayer, ResourceLocation> handler) {
        HANDLERS.put(prefix, handler);
    }

    /** Whether the player's client can show prompts. */
    public static boolean supported(ServerPlayer player) {
        ArenasApi.PromptProvider p = provider;
        try {
            return p != null && p.isSupported(player);
        } catch (RuntimeException | LinkageError e) {
            return failed("isSupported", e);
        }
    }

    /** Shows (or updates) a prompt; false when the player can't see it (no provider, or an older client). */
    public static boolean show(ServerPlayer player, ArenasApi.Prompt prompt) {
        ArenasApi.PromptProvider p = provider;
        try {
            return p != null && p.show(player, withFallbacks(prompt));
        } catch (RuntimeException | LinkageError e) {
            return failed("show", e);
        }
    }

    /** Audit L20: the prompt's texts with the server's translations as fallbacks (a client older than its keys). */
    static ArenasApi.Prompt withFallbacks(ArenasApi.Prompt prompt) {
        return new ArenasApi.Prompt(prompt.id(), ServerTexts.withFallbacks(prompt.title()),
            prompt.subtitle() == null ? null : ServerTexts.withFallbacks(prompt.subtitle()), prompt.style(), prompt.anchor(),
            prompt.enabled(), prompt.disabledReason() == null ? null : ServerTexts.withFallbacks(prompt.disabledReason()));
    }

    public static void hide(ServerPlayer player, ResourceLocation id) {
        ArenasApi.PromptProvider p = provider;
        try {
            if (p != null) {
                p.hide(player, id);
            }
        } catch (RuntimeException | LinkageError e) {
            failed("hide", e);
        }
    }

    /**
     * Audit 2027-01-02, M12: the provider is another mod. Its failure counts as "can't show prompts" (the chat line is
     * sent instead) and never stops a run's tick, start or end. Logged once per call and kind: it may fail every second.
     */
    private static boolean failed(String call, Throwable e) {
        if (FAILED.add(call + " " + e.getClass().getName())) {
            net.ledok.arenas_ld.ArenasLdMod.LOGGER.error("[Arenas] The prompt provider's {} failed (logged once)", call, e);
        }
        return false;
    }

    /** A press reported by the provider. Unknown ids are ignored; the handler re-checks everything. */
    public static void pressed(ServerPlayer player, ResourceLocation id) {
        if (!net.ledok.arenas_ld.ArenasLdMod.MOD_ID.equals(id.getNamespace())) {
            return;
        }
        for (Map.Entry<String, BiConsumer<ServerPlayer, ResourceLocation>> entry : HANDLERS.entrySet()) {
            if (id.getPath().startsWith(entry.getKey())) {
                entry.getValue().accept(player, id);
                return;
            }
        }
    }
}
