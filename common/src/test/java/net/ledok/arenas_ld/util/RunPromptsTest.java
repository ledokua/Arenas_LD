package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.api.ArenasApi;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 4.58.0 click prompts: the record's withers and press dispatch by id prefix. */
class RunPromptsTest {
    @Test
    void witherKeepTheRest() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "room_start/x");
        ArenasApi.Prompt p = ArenasApi.Prompt.of(id, Component.literal("START"));
        assertTrue(p.enabled());
        assertEquals(ArenasApi.PromptStyle.PRIMARY, p.style());
        assertEquals(ArenasApi.PromptAnchor.HUD_CENTER_LOW, p.anchor());
        ArenasApi.Prompt off = p.withSubtitle(Component.literal("2 more")).asDisabled(Component.literal("leader only"));
        assertFalse(off.enabled());
        assertEquals("2 more", off.subtitle().getString());
        assertEquals("START", off.title().getString());
        assertNull(off.asEnabled().disabledReason());
    }

    @Test
    void pressesGoToTheirPrefix() {
        List<String> seen = new ArrayList<>();
        RunPrompts.handle("gt_prefix/", (player, id) -> seen.add(id.getPath()));
        RunPrompts.pressed(null, ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_prefix/a"));
        RunPrompts.pressed(null, ResourceLocation.fromNamespaceAndPath("eden_ld", "gt_prefix/b")); // not ours
        RunPrompts.pressed(null, ResourceLocation.fromNamespaceAndPath("arenas_ld", "other/c")); // no handler
        assertEquals(List.of("gt_prefix/a"), seen);
        assertFalse(RunPrompts.show(null, ArenasApi.Prompt.of(
            ResourceLocation.fromNamespaceAndPath("arenas_ld", "x"), Component.literal("x"))), "no provider: no prompt");
    }
}
