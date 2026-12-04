package net.ledok.arenas_ld.arena.block;

import com.mojang.serialization.MapCodec;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

/**
 * Arena controller block. Mirrors {@link net.ledok.arenas_ld.raid.block.RaidControllerBlock}: a
 * server-side ticker drives active runs and instance cooldowns. (The player/admin screens are
 * wired in a later phase.)
 */
public class ArenaControllerBlock extends BaseEntityBlock {

    public static final MapCodec<ArenaControllerBlock> CODEC = simpleCodec(ArenaControllerBlock::new);

    public ArenaControllerBlock(Properties settings) {
        super(settings);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ArenaControllerBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public InteractionResult useWithoutItem(BlockState blockState, Level world, BlockPos pos, Player player, BlockHitResult hit) {
        if (player.getMainHandItem().getItem() instanceof DungeonToolItem || player.getOffhandItem().getItem() instanceof DungeonToolItem) {
            return InteractionResult.PASS;
        }
        if (!world.isClientSide && world.getBlockEntity(pos) instanceof ArenaControllerBlockEntity controller
            && player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
            net.ledok.arenas_ld.activity.LobbyScreens.open(serverPlayer, controller, false);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.SUCCESS;
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level world, BlockState state, BlockEntityType<T> type) {
        if (world.isClientSide) return null;
        return createTickerHelper(type, BlockEntitiesRegistry.ARENA_CONTROLLER_BLOCK_ENTITY, ArenaControllerBlockEntity::tick);
    }

    /** A controller placed from an item (a Ctrl+picked copy) starts blank; see ControllerSyncTag.dropPickedCopy. */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable net.minecraft.world.entity.LivingEntity placer,
                            net.minecraft.world.item.ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        net.ledok.arenas_ld.util.ControllerSyncTag.dropPickedCopy(level, pos, state, stack, placer);
    }

    /** Breaking (or replacing) the controller removes its activity from the API. */
    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())) {
            // Before the block entity goes (super.onRemove removes it): its runs end properly.
            if (level.getBlockEntity(pos) instanceof net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity controller) {
                controller.endRunsForRemoval();
            }
            net.ledok.arenas_ld.activity.ActivityRegistry.detach(level, pos);
            net.ledok.arenas_ld.util.ControllerChunks.release(level, pos);
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
