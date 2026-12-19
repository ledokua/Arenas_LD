package net.ledok.arenas_ld.util;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Audit L20: the server's translations go along as fallbacks, for clients older than the keys. */
class ServerTextsTest {
    private static final Language SERVER = new Language() {
        final Map<String, String> map = Map.of("a.start", "Press %s", "a.button", "START", "a.hover", "Starts the run");

        @Override
        public String getOrDefault(String key, String fallback) {
            return map.getOrDefault(key, fallback);
        }

        @Override
        public boolean has(String key) {
            return map.containsKey(key);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return false;
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return FormattedCharSequence.EMPTY;
        }
    };

    private static TranslatableContents contents(Component c) {
        return (TranslatableContents) c.getContents();
    }

    @Test
    void everyKnownPartGetsItsFallback() {
        Component text = Component.translatable("a.start", Component.translatable("a.button")
                .withStyle(Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.translatable("a.hover")))))
            .append(Component.translatable("a.unknown"));
        Component out = ServerTexts.copy(text, SERVER);
        assertEquals("Press %s", contents(out).getFallback());
        Component button = (Component) contents(out).getArgs()[0];
        assertEquals("START", contents(button).getFallback());
        Component hover = button.getStyle().getHoverEvent().getValue(HoverEvent.Action.SHOW_TEXT);
        assertEquals("Starts the run", contents(hover).getFallback());
        assertNull(contents(out.getSiblings().get(0)).getFallback(), "a key the server doesn't know stays as it was");
    }

    @Test
    void anExistingFallbackIsKept() {
        Component out = ServerTexts.copy(Component.translatableWithFallback("a.start", "Own %s", "x"), SERVER);
        assertEquals("Own %s", contents(out).getFallback());
        assertEquals("x", contents(out).getArgs()[0]);
    }
}
