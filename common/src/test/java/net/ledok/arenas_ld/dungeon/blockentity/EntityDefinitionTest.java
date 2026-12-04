package net.ledok.arenas_ld.dungeon.blockentity;

import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class EntityDefinitionTest {

    @BeforeAll
    static void bootstrap() {
        // EquipmentData.CODEC references ItemStack codecs, which require the registries to be loaded.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void defaultHasExpectedValues() {
        assertEquals("minecraft:husk", EntityDefinition.DEFAULT.mobId());
        assertEquals(List.of(), EntityDefinition.DEFAULT.attributes());
    }

    @Test
    void codecRoundTripsPopulatedInstance() {
        EntityDefinition original = new EntityDefinition(
            "minecraft:zombie",
            List.of(new AttributeData("minecraft:generic.max_health", 50.0)),
            new EquipmentData()
        );
        Tag encoded = EntityDefinition.CODEC.encodeStart(NbtOps.INSTANCE, original).getOrThrow();
        EntityDefinition decoded = EntityDefinition.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(original, decoded);
    }

    @Test
    void withMobIdProducesNewInstance() {
        EntityDefinition a = EntityDefinition.DEFAULT;
        EntityDefinition b = a.withMobId("minecraft:skeleton");
        assertNotSame(a, b);
        assertEquals("minecraft:husk", a.mobId());
        assertEquals("minecraft:skeleton", b.mobId());
    }

    @Test
    void waveDefaultsToOneWhenAbsentFromNbt() {
        // Pre-wave saves have no "wave" field; they must load as wave 1.
        Tag encoded = EntityDefinition.CODEC.encodeStart(NbtOps.INSTANCE,
            new EntityDefinition("minecraft:zombie", List.of(), new EquipmentData())).getOrThrow();
        ((net.minecraft.nbt.CompoundTag) encoded).remove("wave");
        EntityDefinition decoded = EntityDefinition.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(1, decoded.wave());
    }

    @Test
    void withWaveClampsToOne() {
        assertEquals(1, EntityDefinition.DEFAULT.withWave(0).wave());
        assertEquals(1, EntityDefinition.DEFAULT.withWave(-5).wave());
        assertEquals(3, EntityDefinition.DEFAULT.withWave(3).wave());
    }

    @Test
    void sanitizedClampsScreenValues() {
        EntityDefinition wild = new EntityDefinition(" " + "m".repeat(300) + " ", List.of(), new EquipmentData())
            .withSpawnCount(999).withWave(500).withSpawnOffsets(java.util.Collections.nCopies(2000,
                net.minecraft.core.BlockPos.ZERO)).withSummonData(null, 1);
        EntityDefinition clean = wild.sanitized();
        assertEquals(256, clean.mobId().length());
        assertEquals(EntityDefinition.MAX_SPAWN_COUNT, clean.spawnCount());
        assertEquals(EntityDefinition.MAX_WAVE, clean.wave());
        assertEquals(EntityDefinition.MAX_SPAWN_POSITIONS, clean.spawnOffsets().size());
        assertEquals("", clean.nbt());
        assertEquals(0, wild.withSpawnCount(-3).sanitized().spawnCount());
    }

    @Test
    void sanitizedKeepsValidValues() {
        EntityDefinition ok = new EntityDefinition("minecraft:zombie", List.of(), new EquipmentData())
            .withSpawnCount(5).withWave(3).withSpawnOffsets(List.of(new net.minecraft.core.BlockPos(1, 0, 2)));
        assertEquals(ok, ok.sanitized());
    }

    @Test
    void oldSaveOutOfRangeValuesLoadUnchanged() {
        // No save-format change in 4.48.0: old data above the screen limits still loads as saved; only the next
        // Apply clamps it.
        EntityDefinition old = new EntityDefinition("minecraft:zombie", List.of(), new EquipmentData())
            .withSpawnCount(80).withWave(150);
        Tag encoded = EntityDefinition.CODEC.encodeStart(NbtOps.INSTANCE, old).getOrThrow();
        EntityDefinition decoded = EntityDefinition.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
        assertEquals(80, decoded.spawnCount());
        assertEquals(150, decoded.wave());
    }
}
