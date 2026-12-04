package net.ledok.arenas_ld.raid.screen;

import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.ledok.arenas_ld.util.AttributeData;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public class RaidBossSpawnerScreenHandler extends AbstractContainerMenu {
    /**
     * The client's block entity, or null when its chunk isn't loaded there (a spawner opened from far away). The
     * screen reads {@link #data()} instead, which the server sends.
     */
    @Nullable public final RaidBossSpawnerBlockEntity blockEntity;
    public final Player player;
    private RaidBossSpawnerData data;

    // MOJANG MAPPINGS: PlayerInventory is now Inventory.
    public RaidBossSpawnerScreenHandler(int syncId, Inventory playerInventory, RaidBossSpawnerData data) {
        super(ModScreenHandlers.RAID_BOSS_SPAWNER_SCREEN_HANDLER, syncId);
        this.blockEntity = playerInventory.player.level().getBlockEntity(data.blockPos()) instanceof RaidBossSpawnerBlockEntity be
            ? be : null;
        this.player = playerInventory.player;
        this.data = data;
    }

    public RaidBossSpawnerScreenHandler(int syncId, Inventory playerInventory, RaidBossSpawnerBlockEntity blockEntity) {
        super(ModScreenHandlers.RAID_BOSS_SPAWNER_SCREEN_HANDLER, syncId);
        this.blockEntity = blockEntity;
        this.player = playerInventory.player;
        this.data = blockEntity.getScreenOpeningData(null);
    }

    public RaidBossSpawnerData data() {
        return data;
    }

    /** What the attribute editor just saved, so reopening it shows that and not the list from when this opened. */
    public void setAttributes(List<AttributeData> attributes) {
        data = data.withAttributes(attributes);
    }

    // MOJANG MAPPINGS: quickMove is now quickMoveStack, PlayerEntity is Player.
    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }

    // MOJANG MAPPINGS: canUse is now stillValid.
    @Override
    public boolean stillValid(Player player) {
        return true;
    }
}
