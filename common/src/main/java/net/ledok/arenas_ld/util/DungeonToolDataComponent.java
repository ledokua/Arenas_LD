package net.ledok.arenas_ld.util;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Optional;

/**
 * The Dungeon Tool's held state: active mode plus the selected source block (with its dimension).
 * When the source is a room controller, {@code spawnerPos} may additionally hold one of the
 * room's linked spawners, picked from the tool screen's list: MOB_SPAWN_POSITION clicks then act
 * on that spawner while the room selection is kept. Always in the source's dimension; cleared
 * whenever the source changes.
 *
 * <p>File mode (4.55.0): {@code fileRoom} is the dungeon file room world clicks edit and {@code fileAction} what a click
 * does there (a {@code DungeonFileTool.Action} ordinal). Kept across source changes of the same file, cleared with the
 * source.
 */
public record DungeonToolDataComponent(
        int mode,
        Optional<BlockPos> sourcePos,
        Optional<ResourceKey<Level>> sourceDimension,
        Optional<BlockPos> spawnerPos,
        Optional<String> fileRoom,
        int fileAction
) {
    public static final DungeonToolDataComponent DEFAULT =
        new DungeonToolDataComponent(0, Optional.empty(), Optional.empty(), Optional.empty());

    public DungeonToolDataComponent(int mode, Optional<BlockPos> sourcePos, Optional<ResourceKey<Level>> sourceDimension,
                                    Optional<BlockPos> spawnerPos) {
        this(mode, sourcePos, sourceDimension, spawnerPos, Optional.empty(), 0);
    }

    public static final Codec<DungeonToolDataComponent> CODEC = RecordCodecBuilder.create(instance ->
            instance.group(
                    Codec.INT.fieldOf("mode").forGetter(DungeonToolDataComponent::mode),
                    BlockPos.CODEC.optionalFieldOf("source_pos").forGetter(DungeonToolDataComponent::sourcePos),
                    ResourceKey.codec(Registries.DIMENSION).optionalFieldOf("source_dimension").forGetter(DungeonToolDataComponent::sourceDimension),
                    BlockPos.CODEC.optionalFieldOf("spawner_pos").forGetter(DungeonToolDataComponent::spawnerPos),
                    Codec.STRING.optionalFieldOf("file_room").forGetter(DungeonToolDataComponent::fileRoom),
                    Codec.INT.optionalFieldOf("file_action", 0).forGetter(DungeonToolDataComponent::fileAction)
            ).apply(instance, DungeonToolDataComponent::new)
    );

    public static final StreamCodec<io.netty.buffer.ByteBuf, DungeonToolDataComponent> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT,
            DungeonToolDataComponent::mode,
            ByteBufCodecs.optional(BlockPos.STREAM_CODEC),
            DungeonToolDataComponent::sourcePos,
            ByteBufCodecs.optional(ResourceKey.streamCodec(Registries.DIMENSION)),
            DungeonToolDataComponent::sourceDimension,
            ByteBufCodecs.optional(BlockPos.STREAM_CODEC),
            DungeonToolDataComponent::spawnerPos,
            ByteBufCodecs.optional(ByteBufCodecs.STRING_UTF8),
            DungeonToolDataComponent::fileRoom,
            ByteBufCodecs.VAR_INT,
            DungeonToolDataComponent::fileAction,
            DungeonToolDataComponent::new
    );

    public DungeonToolDataComponent withMode(int mode) {
        return new DungeonToolDataComponent(mode, sourcePos, sourceDimension, spawnerPos, fileRoom, fileAction);
    }

    /** File mode: the room clicks edit and what they do. */
    public DungeonToolDataComponent withFileTarget(Optional<String> room, int action) {
        return new DungeonToolDataComponent(mode, sourcePos, sourceDimension, spawnerPos, room, action);
    }

    /**
     * A mode switch from the mode keys or the tool screen. Copy-settings mode pastes onto the next
     * block of the source's type with no undo, so a source picked in another mode (a room for its
     * doors, a spawner for linking) must never become the copy source: switching into or out of
     * copy mode drops the selection. {@code copyMode} is that mode's index.
     */
    public DungeonToolDataComponent switchMode(int newMode, int copyMode) {
        if (newMode != mode && (newMode == copyMode || mode == copyMode)) {
            return new DungeonToolDataComponent(newMode, Optional.empty(), Optional.empty(), Optional.empty());
        }
        return withMode(newMode);
    }

    /** Selecting a new source drops any picked spawner — it belonged to the old room. */
    public DungeonToolDataComponent withSource(BlockPos pos, ResourceKey<Level> dimension) {
        return new DungeonToolDataComponent(mode, Optional.of(pos), Optional.of(dimension), Optional.empty());
    }

    public DungeonToolDataComponent withoutSource() {
        return new DungeonToolDataComponent(mode, Optional.empty(), Optional.empty(), Optional.empty());
    }

    public DungeonToolDataComponent withSpawner(BlockPos pos) {
        return new DungeonToolDataComponent(mode, sourcePos, sourceDimension, Optional.of(pos), fileRoom, fileAction);
    }

    /** A new source keeping the file-mode room and action (another instance of the same dungeon file). */
    public DungeonToolDataComponent withSourceKeepingFileTarget(BlockPos pos, ResourceKey<Level> dimension) {
        return new DungeonToolDataComponent(mode, Optional.of(pos), Optional.of(dimension), Optional.empty(), fileRoom,
            fileAction);
    }
}
