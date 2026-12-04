package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.List;

public class DungeonBossSpawnerScreenHandler extends AbstractContainerMenu {
    private DungeonBossSpawnerData data;

    public DungeonBossSpawnerScreenHandler(int syncId, Inventory playerInventory, DungeonBossSpawnerData data) {
        super(ModScreenHandlers.DUNGEON_BOSS_SPAWNER_SCREEN_HANDLER, syncId);
        this.data = data;
    }

    public DungeonBossSpawnerScreenHandler(int syncId, Inventory playerInventory, net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity blockEntity) {
        this(syncId, playerInventory, blockEntity.getScreenOpeningData(null));
    }

    public BlockPos getBlockPos() { return data.blockPos(); }
    public String getMobId() { return data.mobId(); }
    public int getWave() { return data.wave(); }
    public List<BlockPos> getRooms() { return data.rooms(); }
    public List<String> getRoomNames() { return data.roomNames(); }
    public java.util.Optional<BlockPos> getStartRoom() { return data.startRoom(); }
    public java.util.Optional<BlockPos> getFinalRoom() { return data.finalRoom(); }
    public List<net.ledok.arenas_ld.util.AttributeData> getAttributes() { return data.attributes(); }

    /** What the attribute editor just saved, until the next snapshot. */
    public void setAttributes(List<net.ledok.arenas_ld.util.AttributeData> attributes) {
        data = new DungeonBossSpawnerData(data.blockPos(), data.mobId(), data.wave(), data.rooms(), data.roomNames(),
            data.startRoom(), data.finalRoom(), List.copyOf(attributes));
    }

    public void applyData(DungeonBossSpawnerData data) {
        this.data = data;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        // No distance clause: the Dungeon Tool's gear button opens this screen from anywhere in
        // the room. The screen is op-gated and every mutation re-checks permission server-side;
        // only the block ceasing to exist (or its chunk unloading) closes it.
        BlockPos pos = data.blockPos();
        return net.ledok.arenas_ld.dungeon.build.BuilderAccess.stillThere(player, pos,
            net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity.class);
    }
}
