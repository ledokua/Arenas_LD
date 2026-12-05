package net.ledok.arenas_ld.raid.file;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.file.DungeonFile;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A block raid instance as a raid file (4.56.0, {@code /arenasld raid export}): the spawner's boss, entrance and respawn
 * points. Raids have no arena box today, so none is written (the check notes it; add one by hand or with the tool).
 */
public final class RaidFileExport {
    private RaidFileExport() {
    }

    /** The file and what the builder should know (things the file leaves out). */
    public record Result(RaidFile file, List<String> notes) {
    }

    public static Result export(RaidBossSpawnerBlockEntity spawner, Optional<ResourceLocation> activity) {
        List<String> notes = new ArrayList<>();
        EntityDefinition d = spawner.getEntityDefinition();
        List<BlockPos> offsets = d.spawnOffsets().isEmpty() ? List.of() : List.of(d.spawnOffsets().getFirst());
        if (d.spawnOffsets().size() > 1) {
            notes.add("The spawner had " + d.spawnOffsets().size() + " boss positions; the raid used the first, so only "
                + "that one is written");
        }
        DungeonFile.Spawn boss = new DungeonFile.Spawn(BlockPos.ZERO, d.mobId(), 0, offsets, 1, d.attributes(),
            d.equipment().copy(), d.nbt(), d.splitStrength(), "", spawner.scalesMinions(), false);
        if (!spawner.getGroupId().isBlank()) {
            notes.add("The spawner's team \"" + spawner.getGroupId() + "\" is not in the file: a file raid's boss joins "
                + "the default team");
        }
        if (spawner.getLevel() != null && !spawner.getLevel().dimension().equals(spawner.getEntranceDimension())) {
            notes.add("The entrance was in " + spawner.getEntranceDimension().location() + "; a raid file's entrance is "
                + "always in the spawner's dimension");
        }
        if (spawner.getEntranceOffset().equals(BlockPos.ZERO)) {
            notes.add("The entrance was never set (it is the spawner itself); set it before linking");
        }
        RaidFile file = new RaidFile(activity, Optional.empty(), spawner.getEntranceOffset(),
            List.copyOf(spawner.getRespawnPointOffsets()), boss);
        return new Result(file, notes);
    }
}
