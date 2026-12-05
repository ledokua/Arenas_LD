package net.ledok.arenas_ld.raid.block;

import com.mojang.serialization.MapCodec;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;
import net.ledok.arenas_ld.platform.ArenasMenus;

public class RaidBossSpawnerBlock extends BaseEntityBlock {

    public static final MapCodec<RaidBossSpawnerBlock> CODEC = simpleCodec(RaidBossSpawnerBlock::new);

    public RaidBossSpawnerBlock(Properties settings) {
        super(settings);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RaidBossSpawnerBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public InteractionResult useWithoutItem(BlockState blockState, Level world, BlockPos pos, Player player, BlockHitResult hit) {
        if (isHoldingDungeonTool(player)) {
            return InteractionResult.PASS;
        }
        if (!world.isClientSide) {
            if (!net.ledok.arenas_ld.dungeon.build.BuilderAccess.canBuild(player)) { // ops only, like every save (4.48.0)
                player.sendSystemMessage(Component.translatable("message.arenas_ld.room_controller.no_permission").withStyle(net.minecraft.ChatFormatting.RED));
                return InteractionResult.FAIL;
            }

            BlockEntity blockEntity = world.getBlockEntity(pos);
            if (blockEntity instanceof RaidBossSpawnerBlockEntity spawner) {
                if (spawner.getRaidFileId() != null) { // 4.56.0: the screen edits the spawner's own setup, unused while linked
                    player.sendSystemMessage(Component.translatableWithFallback("message.arenas_ld.raid_file.screen_unused",
                        "This instance runs the raid file %s, so this screen's boss setup is not used until it is unlinked.",
                        spawner.getRaidFileId().toString()).withStyle(net.minecraft.ChatFormatting.GOLD));
                }
                ArenasMenus.open(player, spawner);
                return InteractionResult.CONSUME;
            }
        }
        return InteractionResult.SUCCESS;
    }

    private static boolean isHoldingDungeonTool(Player player) {
        return player.getMainHandItem().getItem() instanceof DungeonToolItem
                || player.getOffhandItem().getItem() instanceof DungeonToolItem;
    }

    // No ticker: the raid controller drives active runs via RaidRunLifecycle.
    // This spawner is a passive arena/config holder.
}
