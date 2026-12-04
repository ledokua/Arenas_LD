package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Optional;

public class RoomControllerScreenHandler extends AbstractContainerMenu {
    private final BlockPos blockPos;
    private List<RoomControllerData.SpawnerEntry> spawners;
    private List<BlockPos> doorPositions;
    private String roomName;
    private List<BlockPos> respawnPositions;
    private RoomRewardConfig roomReward;
    private RoomObjectiveConfig objective;
    private List<String> knownLootTableIds;
    /**
     * Client side only: the Dungeon Boss Spawner whose room list opened this screen (4.48.0), so closing the room
     * screen brings that boss spawner screen back. Kept on the menu because the rewards sub-screen rebuilds the
     * room screen.
     */
    private @org.jetbrains.annotations.Nullable BlockPos returnTo;

    public RoomControllerScreenHandler(int syncId, Inventory playerInventory, RoomControllerData data) {
        super(ModScreenHandlers.ROOM_CONTROLLER_SCREEN_HANDLER, syncId);
        this.blockPos = data.blockPos();
        applyData(data);
    }

    public RoomControllerScreenHandler(int syncId, Inventory playerInventory, RoomControllerBlockEntity blockEntity) {
        this(syncId, playerInventory, blockEntity.getScreenOpeningData(null));
    }

    public @org.jetbrains.annotations.Nullable BlockPos getReturnTo() {
        return returnTo;
    }

    public void setReturnTo(@org.jetbrains.annotations.Nullable BlockPos returnTo) {
        this.returnTo = returnTo;
    }

    public BlockPos getBlockPos() {
        return blockPos;
    }

    public List<RoomControllerData.SpawnerEntry> getSpawners() {
        return List.copyOf(spawners);
    }

    public List<BlockPos> getDoorPositions() {
        return List.copyOf(doorPositions);
    }

    public String getRoomName() {
        return roomName;
    }

    public List<BlockPos> getRespawnPositions() {
        return List.copyOf(respawnPositions);
    }

    public RoomRewardConfig getRoomReward() {
        return roomReward;
    }

    public RoomObjectiveConfig getObjective() {
        return objective;
    }

    public List<String> getKnownLootTableIds() {
        return knownLootTableIds;
    }

    public void applyData(RoomControllerData data) {
        this.spawners = List.copyOf(data.spawners());
        this.doorPositions = List.copyOf(data.doorPositions());
        this.roomName = data.roomName();
        this.respawnPositions = List.copyOf(data.respawnPositions());
        this.roomReward = data.roomReward();
        this.objective = data.objective();
        // Snapshots after an edit carry no loot table list (4.48.0): keep the one sent when the screen opened.
        if (knownLootTableIds == null || !data.knownLootTableIds().isEmpty()) {
            this.knownLootTableIds = List.copyOf(data.knownLootTableIds());
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        // No distance clause since 4.48.0: the screen opens remotely (Dungeon Tool, boss spawner room list), like
        // the spawner screens. Edits are op-gated server-side; the block going away or its chunk unloading (no
        // getBlockEntity on an unloaded position) closes it.
        return net.ledok.arenas_ld.dungeon.build.BuilderAccess.stillThere(player, blockPos, RoomControllerBlockEntity.class);
    }
}
