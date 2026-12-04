package net.ledok.arenas_ld.util;

import com.mojang.serialization.Codec;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The result of one block entity's {@code copyConfigFrom} (the Dungeon Tool's copy-settings mode, 4.47.0): which
 * parts of the setup actually changed, so the builder's chat line names them. A paste overwrites with no undo, so
 * "what did that click just change" must never be a guess.
 *
 * <p>Each block entity spells out its own field list on purpose instead of copying NBT: runtime state (alive mobs,
 * activation, objective timers) and positions (spawn offsets, zone corners, entrances, links) must stay the
 * target's own.
 */
public final class ConfigCopy {

    /** Lang key prefix of a part's label. */
    private static final String PART_KEY = "message.arenas_ld.dungeon_tool.copy.part.";

    private final Set<String> parts = new LinkedHashSet<>();

    /** Records {@code part} as changed when the values differ. */
    public void compare(String part, Object before, Object after) {
        if (!Objects.equals(before, after)) {
            parts.add(part);
        }
    }

    /** The changed parts' ids, in the order they were found (instance sync compares previews by them). */
    public Set<String> parts() {
        return java.util.Collections.unmodifiableSet(parts);
    }

    /** Whether anything changed. */
    public boolean any() {
        return !parts.isEmpty();
    }

    /** The changed parts' labels, joined with commas. */
    public Component summary() {
        MutableComponent out = Component.empty();
        boolean first = true;
        for (String part : parts) {
            if (!first) {
                out.append(", ");
            }
            out.append(Component.translatable(PART_KEY + part));
            first = false;
        }
        return out;
    }

    /**
     * The source spawner's mob setup with the target's spawn positions kept: mob id, attributes, equipment (a deep
     * copy), summon data, and for room spawners the mob count and wave.
     */
    public EntityDefinition entity(EntityDefinition target, EntityDefinition source, boolean countAndWave) {
        compare("mob", target.mobId(), source.mobId());
        compare("attributes", target.attributes(), source.attributes());
        compare("equipment", target.equipment(), source.equipment());
        compare("summon", target.nbt(), source.nbt());
        compare("summon", target.splitStrength(), source.splitStrength());
        int count = target.spawnCount();
        int wave = target.wave();
        if (countAndWave) {
            compare("count", count, source.spawnCount());
            compare("wave", wave, source.wave());
            count = source.spawnCount();
            wave = source.wave();
        }
        return new EntityDefinition(source.mobId(), new ArrayList<>(source.attributes()), source.equipment().copy(),
            count, target.spawnOffsets(), wave, source.nbt(), source.splitStrength());
    }

    /**
     * Deep copies of mutable codec-backed values (arena mob and reward entries), through the same codec the save
     * uses, so nothing is shared between two block entities. Entries that fail to round-trip are left out.
     */
    public static <T> List<T> deepCopy(Codec<T> codec, List<T> values, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        List<T> out = new ArrayList<>(values.size());
        for (T value : values) {
            codec.encodeStart(ops, value).flatMap(tag -> codec.parse(ops, tag)).result().ifPresent(out::add);
        }
        return out;
    }

    /** A codec-encoded form for comparing values whose classes have no equals. */
    public static <T> Optional<Tag> encoded(Codec<List<T>> codec, List<T> values, HolderLookup.Provider registries) {
        return codec.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), values).result();
    }
}
