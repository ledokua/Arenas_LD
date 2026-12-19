package net.ledok.arenas_ld.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Audit L17: saves one chunk now ({@code ChunkMap.save}, private), so a controller whose run just paid out is on disk
 * at once instead of at the next eager chunk save (up to ~10 s later; a crash in between replayed the payout). Used
 * by {@link net.ledok.arenas_ld.util.RunSaveCadence}.
 */
@Mixin(ChunkMap.class)
public interface ChunkMapSaveInvoker {
    @Invoker("save")
    boolean arenasLd$saveChunk(ChunkAccess chunk);
}
