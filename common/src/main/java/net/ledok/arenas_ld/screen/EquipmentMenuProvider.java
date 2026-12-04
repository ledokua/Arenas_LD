package net.ledok.arenas_ld.screen;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

/**
 * Opens the equipment editor as a real, server-synced menu (required for the interactive ghost
 * slots). Built from any {@link net.ledok.arenas_ld.util.EquipmentProvider} block entity.
 */
public class EquipmentMenuProvider implements ExtendedMenuProvider<EquipmentScreenData> {
    private final BlockEntity blockEntity;

    public EquipmentMenuProvider(BlockEntity blockEntity) {
        this.blockEntity = blockEntity;
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("gui.arenas_ld.equipment");
    }

    @Override
    public EquipmentScreenData getScreenOpeningData(ServerPlayer player) {
        // Send the server's templates so the client never reads its own (possibly missing) block entity.
        var equipment = ((net.ledok.arenas_ld.util.EquipmentProvider) blockEntity).getEquipment();
        return new EquipmentScreenData(blockEntity.getBlockPos(), new net.ledok.arenas_ld.util.EquipmentData(
            equipment.items, equipment.chances, equipment.dropChance));
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, EquipmentScreenData> openingDataCodec() {
        return EquipmentScreenData.STREAM_CODEC;
    }

    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
        return new EquipmentScreenHandler(syncId, inventory, blockEntity);
    }
}
