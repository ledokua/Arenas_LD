package net.ledok.arenas_ld.raid.run;

import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.raid.file.RaidFile;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * Where a raid instance's boss and positions come from (4.56.0): the Raid Boss Spawner's own setup ({@link Block}),
 * the raid file linked to it ({@link File}), or a linked file that isn't loaded ({@link MissingFile}: no run starts;
 * a run already going keeps using the spawner's own positions for respawns). Every position here is absolute.
 * The run code reads the instance only through this.
 */
public sealed interface RaidSource permits RaidSource.Block, RaidSource.File, RaidSource.MissingFile {

    /** The stray-boss sweep around a spawner without an arena box: blocks each way horizontally / vertically. */
    int SWEEP_HORIZONTAL = 96;
    int SWEEP_VERTICAL = 64;
    /** Blocks added around a file's arena box for the stray-boss sweep (a boss knocked against a wall). */
    int SWEEP_BOX_MARGIN = 8;

    /** The instance's source, or null when there is no Raid Boss Spawner at {@code pos}. */
    @Nullable
    static RaidSource of(ServerLevel level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof RaidBossSpawnerBlockEntity spawner ? spawner.source() : null;
    }

    BlockPos anchor();

    EntityDefinition entity();

    boolean scaleMinions();

    /** The scoreboard team the boss joins (blank = the default team). */
    String groupId();

    BlockPos entrance();

    ResourceKey<Level> entranceDimension();

    List<BlockPos> respawns();

    /** The arena box, when the source has one. */
    Optional<AABB> arena();

    /** 4.60.0: the boss waits for a party member to press START (raid files with startButton). */
    default boolean startButton() {
        return false;
    }

    /** Null when a run can start here; else why not. */
    @Nullable
    default Component unavailable() {
        return null;
    }

    /** The box the stray-boss sweep searches: the arena (plus a margin), else a fixed box around the spawner. */
    default AABB sweepBox(ServerLevel level) {
        AABB box = arena().map(a -> a.inflate(SWEEP_BOX_MARGIN)).orElseGet(() -> new AABB(
            anchor().getX() - SWEEP_HORIZONTAL, anchor().getY() - SWEEP_VERTICAL, anchor().getZ() - SWEEP_HORIZONTAL,
            anchor().getX() + SWEEP_HORIZONTAL + 1, anchor().getY() + SWEEP_VERTICAL + 1,
            anchor().getZ() + SWEEP_HORIZONTAL + 1));
        return new AABB(box.minX, Math.max(level.getMinBuildHeight(), box.minY), box.minZ,
            box.maxX, Math.min(level.getMaxBuildHeight(), box.maxY), box.maxZ);
    }

    /** The spawner's own setup. */
    record Block(RaidBossSpawnerBlockEntity spawner) implements RaidSource {
        @Override
        public BlockPos anchor() {
            return spawner.getBlockPos();
        }

        @Override
        public EntityDefinition entity() {
            return spawner.getEntityDefinition();
        }

        @Override
        public boolean scaleMinions() {
            return spawner.scalesMinions();
        }

        @Override
        public String groupId() {
            return spawner.getGroupId();
        }

        @Override
        public BlockPos entrance() {
            return spawner.getAbsoluteEntrancePos();
        }

        @Override
        public ResourceKey<Level> entranceDimension() {
            return spawner.getEntranceDimension() != null ? spawner.getEntranceDimension()
                : spawner.getLevel() != null ? spawner.getLevel().dimension() : Level.OVERWORLD;
        }

        @Override
        public List<BlockPos> respawns() {
            return spawner.getRespawnPointOffsets().stream().map(anchor()::offset).toList();
        }

        @Override
        public Optional<AABB> arena() {
            return Optional.empty();
        }
    }

    /** A loaded raid file at this anchor. The entrance is always in the spawner's dimension. */
    record File(ResourceLocation id, RaidFile file, BlockPos anchor, ResourceKey<Level> dimension) implements RaidSource {
        @Override
        public EntityDefinition entity() {
            return file.definition();
        }

        @Override
        public boolean scaleMinions() {
            return file.boss().scaleMinions();
        }

        @Override
        public boolean startButton() {
            return file.startButton();
        }

        @Override
        public String groupId() {
            return file.team();
        }

        @Override
        public BlockPos entrance() {
            return anchor.offset(file.entrance());
        }

        @Override
        public ResourceKey<Level> entranceDimension() {
            return dimension;
        }

        @Override
        public List<BlockPos> respawns() {
            return file.respawns().stream().map(anchor::offset).toList();
        }

        @Override
        public Optional<AABB> arena() {
            // Inclusive corner blocks: the box ends at the far side of its max block.
            return file.box().map(box -> AABB.encapsulatingFullBlocks(anchor.offset(box.min()), anchor.offset(box.max())));
        }
    }

    /**
     * A linked file that isn't loaded (removed, renamed, or broken at the last {@code /reload}). No run starts; a run
     * already going (after a restart) respawns players with the spawner's own positions.
     */
    record MissingFile(ResourceLocation id, Block fallback) implements RaidSource {
        @Override
        public BlockPos anchor() {
            return fallback.anchor();
        }

        @Override
        public EntityDefinition entity() {
            return fallback.entity();
        }

        @Override
        public boolean scaleMinions() {
            return fallback.scaleMinions();
        }

        @Override
        public String groupId() {
            return fallback.groupId();
        }

        @Override
        public BlockPos entrance() {
            return fallback.entrance();
        }

        @Override
        public ResourceKey<Level> entranceDimension() {
            return fallback.entranceDimension();
        }

        @Override
        public List<BlockPos> respawns() {
            return fallback.respawns();
        }

        @Override
        public Optional<AABB> arena() {
            return Optional.empty();
        }

        @Override
        public Component unavailable() {
            return Component.translatableWithFallback("message.arenas_ld.raid.file_missing",
                "This raid's file %s isn't loaded (see /arenasld raid list).", id.toString());
        }
    }
}
