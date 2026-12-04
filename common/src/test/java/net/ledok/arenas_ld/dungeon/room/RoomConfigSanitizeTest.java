package net.ledok.arenas_ld.dungeon.room;

import net.ledok.arenas_ld.util.AttributeData;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The screen-value clamps that moved into the room data classes in 4.48.0. */
class RoomConfigSanitizeTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void objectiveKeepsServerPositionsAndClamps() {
        RoomObjectiveConfig current = RoomObjectiveConfig.DEFAULT
            .withProtectOffset(Optional.of(new BlockPos(2, 0, 2)))
            .withZone(Optional.of(new BlockPos(-1, 0, -1)), Optional.of(new BlockPos(1, 2, 1)));
        List<AttributeData> attributes = new ArrayList<>();
        attributes.add(new AttributeData("minecraft:generic.armor", Double.POSITIVE_INFINITY));
        attributes.add(new AttributeData(" ", 3));
        for (int i = 0; i < 20; i++) {
            attributes.add(new AttributeData(" minecraft:generic.max_health ", i));
        }
        RoomObjectiveConfig sent = new RoomObjectiveConfig(null, 0, 100_000, " " + "v".repeat(300), true,
            Optional.of(new BlockPos(9, 9, 9)), attributes, 0,
            Optional.of(new BlockPos(5, 5, 5)), Optional.empty(), -7);
        RoomObjectiveConfig clean = sent.sanitized(current);
        assertEquals(RoomObjectiveConfig.Type.KILL_ALL, clean.type());
        assertEquals(1, clean.surviveSeconds());
        assertEquals(600, clean.surviveWaveIntervalSeconds());
        assertEquals(256, clean.protectMobId().length());
        assertEquals(current.protectOffset(), clean.protectOffset());
        assertEquals(current.zoneCornerA(), clean.zoneCornerA());
        assertEquals(current.zoneCornerB(), clean.zoneCornerB());
        assertEquals(16, clean.protectAttributes().size());
        assertEquals("minecraft:generic.max_health", clean.protectAttributes().get(0).id());
        assertEquals(1, clean.entryPercent());
        assertEquals(0, clean.maxAliveMobs());
    }

    @Test
    void objectiveValidValuesUnchanged() {
        RoomObjectiveConfig ok = new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 60, 10, "minecraft:villager",
            false, Optional.empty(), List.of(new AttributeData("minecraft:generic.max_health", 40)), 50,
            Optional.empty(), Optional.empty(), 30);
        assertEquals(ok, ok.sanitized(RoomObjectiveConfig.DEFAULT));
    }

    @Test
    void rewardSanitized() {
        assertSame(RoomRewardConfig.EMPTY, RoomRewardConfig.sanitized(null));
        List<RoomEffectData> effects = new ArrayList<>();
        effects.add(new RoomEffectData(" ", 10, 1));
        for (int i = 0; i < 20; i++) {
            effects.add(new RoomEffectData(" minecraft:speed ", i == 0 ? 0 : 99_999, i == 0 ? -1 : 50));
        }
        RoomRewardConfig clean = RoomRewardConfig.sanitized(new RoomRewardConfig(" " + "l".repeat(300), effects,
            -5L, -3, List.of()));
        assertEquals(256, clean.lootTableId().length());
        assertEquals(16, clean.effects().size());
        assertEquals(new RoomEffectData("minecraft:speed", 1, 0), clean.effects().get(0));
        assertEquals(new RoomEffectData("minecraft:speed", 3600, 9), clean.effects().get(1));
        assertEquals(0L, clean.currency());
        assertEquals(0, clean.skillXp());
    }

    @Test
    void rewardValidValuesUnchanged() {
        RoomRewardConfig ok = new RoomRewardConfig("minecraft:chests/simple_dungeon",
            List.of(new RoomEffectData("minecraft:speed", 30, 1)), 10L, 5, List.of());
        assertEquals(ok, RoomRewardConfig.sanitized(ok));
    }
}
