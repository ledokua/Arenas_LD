package net.ledok.arenas_ld.packet;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Audit L21: a loot popup past 32 cards ends with a "+N more" card instead of dropping the rest silently. */
class LootRewardPayloadMoreTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static List<LootRewardPayload.Entry> entries(int n) {
        List<LootRewardPayload.Entry> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new LootRewardPayload.Entry(new ItemStack(Items.DIAMOND, i + 1), LootRewardPayload.Destination.INVENTORY));
        }
        return out;
    }

    @Test
    void upToTheLimitNothingChanges() {
        List<LootRewardPayload.Entry> items = entries(LootRewardPayload.MAX_ENTRIES);
        assertSame(items, LootRewardPayload.capped(items));
        assertEquals(0, LootRewardPayload.moreCount(items.get(0).stack()));
    }

    @Test
    void pastTheLimitTheLastCardCountsTheRest() {
        List<LootRewardPayload.Entry> sent = LootRewardPayload.capped(entries(40));
        assertEquals(LootRewardPayload.MAX_ENTRIES, sent.size());
        ItemStack last = sent.get(sent.size() - 1).stack();
        assertEquals(40 - (LootRewardPayload.MAX_ENTRIES - 1), LootRewardPayload.moreCount(last));
        assertEquals(9, last.getCount(), "an older client shows it as a counted chest");
        assertEquals(Items.DIAMOND, sent.get(sent.size() - 2).stack().getItem());
    }
}
