package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.mixin.ChunkMapSaveInvoker;
import net.ledok.arenas_ld.mixin.PlayerListSaveInvoker;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;
import java.util.function.Consumer;

/**
 * Audit L17 and L19 (Lows, rewards): the invokers the save-at-once after a payout uses work on this loader, and the
 * Wither and the Ender Dragon can't break Arenas' unbreakable blocks.
 */
public final class LowAuditSaveGameTests {
    private LowAuditSaveGameTests() {
    }

    /** L17: one chunk and one player file are written on demand (ChunkMap.save, PlayerList.save). */
    public static void saveInvokers(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        ServerLevel level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        LevelChunk chunk = level.getChunkAt(pos);
        chunk.setUnsaved(true);
        boolean saved = ((ChunkMapSaveInvoker) level.getChunkSource().chunkMap).arenasLd$saveChunk(chunk);
        helper.assertTrue(saved && !chunk.isUnsaved(), "the chunk was written at once (saved " + saved + ")");

        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        moddedClient.accept(player);
        try {
            ((PlayerListSaveInvoker) level.getServer().getPlayerList()).arenasLd$savePlayer(player);
            // And the whole path, as a run end uses it (it logs and goes on if anything fails).
            net.ledok.arenas_ld.util.RunSaveCadence.saveNow(level, pos, List.of(player.getUUID()));
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    /** L19: every unbreakable Arenas block is in #wither_immune and #dragon_immune. */
    public static void bossImmuneBlocks(GameTestHelper helper) {
        List<Block> blocks = List.of(BlockRegistry.RAID_BOSS_SPAWNER_BLOCK, BlockRegistry.ARENA_SPAWNER_BLOCK,
            BlockRegistry.ARENA_CONTROLLER_BLOCK, BlockRegistry.PHASE_BLOCK, BlockRegistry.RAID_CONTROLLER_BLOCK,
            BlockRegistry.ROOM_CONTROLLER_BLOCK, BlockRegistry.MOB_SPAWNER_BLOCK, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK,
            BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        for (Block block : blocks) {
            var state = block.defaultBlockState();
            helper.assertTrue(state.is(BlockTags.WITHER_IMMUNE) && !WitherBoss.canDestroy(state),
                block + " is wither immune");
            helper.assertTrue(state.is(BlockTags.DRAGON_IMMUNE), block + " is dragon immune");
        }
        helper.succeed();
    }
}
