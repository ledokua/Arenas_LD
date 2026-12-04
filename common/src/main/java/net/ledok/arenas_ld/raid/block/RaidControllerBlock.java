package net.ledok.arenas_ld.raid.block;

import com.mojang.serialization.MapCodec;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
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

public class RaidControllerBlock extends BaseEntityBlock {
    public static final MapCodec<RaidControllerBlock> CODEC = simpleCodec(RaidControllerBlock::new);

    public RaidControllerBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RaidControllerBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) {
            return null;
        }
        return createTickerHelper(type, BlockEntitiesRegistry.RAID_CONTROLLER_BLOCK_ENTITY, RaidControllerBlockEntity::tick);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (!level.isClientSide) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof RaidControllerBlockEntity controller && player instanceof ServerPlayer serverPlayer) {
                net.ledok.arenas_ld.activity.LobbyScreens.open(serverPlayer, controller, false);
            }
        }
        return InteractionResult.SUCCESS;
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
            if (level.getBlockEntity(pos) instanceof net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity controller) {
                controller.endRunsForRemoval();
            }
            net.ledok.arenas_ld.activity.ActivityRegistry.detach(level, pos);
            net.ledok.arenas_ld.util.ControllerChunks.release(level, pos);
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
