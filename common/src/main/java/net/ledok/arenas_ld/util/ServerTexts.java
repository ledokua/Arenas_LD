package net.ledok.arenas_ld.util;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Audit L20: texts for clients that may be older than the server. A key added after the client's Arenas_LD build shows
 * raw on it ({@code prompt.arenas_ld.start.title}); {@link #withFallbacks} gives every translatable part of a text the
 * server's own translation as its fallback, which such a client shows instead. A client that has the key ignores the
 * fallback. The server's language is English on a dedicated server (the loaders load each mod's {@code en_us}).
 */
public final class ServerTexts {
    private ServerTexts() {
    }

    /** A copy of {@code text} where each translatable part without a fallback gets the server's translation. */
    public static Component withFallbacks(Component text) {
        return copy(text, Language.getInstance());
    }

    static MutableComponent copy(Component text, Language language) {
        ComponentContents contents = text.getContents();
        if (contents instanceof TranslatableContents translatable) {
            Object[] args = translatable.getArgs().clone();
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Component arg) {
                    args[i] = copy(arg, language);
                }
            }
            String fallback = translatable.getFallback();
            if (fallback == null && language.has(translatable.getKey())) {
                fallback = language.getOrDefault(translatable.getKey());
            }
            contents = new TranslatableContents(translatable.getKey(), fallback, args);
        }
        MutableComponent out = MutableComponent.create(contents).setStyle(style(text.getStyle(), language));
        for (Component sibling : text.getSiblings()) {
            out.append(copy(sibling, language));
        }
        return out;
    }

    private static Style style(Style style, Language language) {
        HoverEvent hover = style.getHoverEvent();
        Component shown = hover == null ? null : hover.getValue(HoverEvent.Action.SHOW_TEXT);
        return shown == null ? style
            : style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, copy(shown, language)));
    }
}
