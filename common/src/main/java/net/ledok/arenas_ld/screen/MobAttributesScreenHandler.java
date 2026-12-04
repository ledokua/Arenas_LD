package net.ledok.arenas_ld.screen;

import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.AttributeProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public class MobAttributesScreenHandler extends AbstractContainerMenu {
    /**
     * Null when the client has no such block entity: a spawner opened from far away through the
     * Dungeon Tool is loaded only on the server. The screen then shows a notice and turns Save off,
     * instead of this constructor throwing inside a button callback and crashing the client.
     */
    @Nullable public final AttributeProvider attributeProvider;
    @Nullable public final BlockEntity blockEntity;
    public final BlockPos pos;
    public final List<AttributeData> attributes;
    /** True when the attributes came from server data (always editable). */
    private boolean fromServerData;

    public MobAttributesScreenHandler(int syncId, Inventory inventory, MobAttributesData data) {
        super(ModScreenHandlers.MOB_ATTRIBUTES_SCREEN_HANDLER, syncId);
        this.pos = data.pos();
        BlockEntity be = inventory.player.level().getBlockEntity(data.pos());
        if (be instanceof AttributeProvider provider) {
            this.blockEntity = be;
            this.attributeProvider = provider;
            this.attributes = new ArrayList<>(provider.getAttributes());
        } else {
            this.blockEntity = null;
            this.attributeProvider = null;
            this.attributes = new ArrayList<>();
        }
    }

    /**
     * Built from a known attribute list (for example the server's, sent with the spawner's menu
     * data), so the editor never depends on the client's copy of the block entity.
     */
    public MobAttributesScreenHandler(int syncId, BlockPos pos, List<AttributeData> attributes) {
        super(ModScreenHandlers.MOB_ATTRIBUTES_SCREEN_HANDLER, syncId);
        this.pos = pos;
        this.blockEntity = null;
        this.attributeProvider = null;
        this.attributes = new ArrayList<>(attributes);
        this.fromServerData = true;
    }

    /** Whether the editor has real attributes to edit and may save them. */
    public boolean available() {
        return fromServerData || attributeProvider != null;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }
}
