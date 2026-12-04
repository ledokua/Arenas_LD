package net.ledok.arenas_ld.screen;

import net.ledok.arenas_ld.util.EquipmentData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;

/**
 * Opening data for the equipment editor. Carries the server's current templates so the client never
 * reads its own copy of the block entity: a spawner opened from far away (Dungeon Tool) has no block
 * entity on the client, and a nearby one may be out of date.
 */
public record EquipmentScreenData(BlockPos pos, EquipmentData equipment) {
    public static final StreamCodec<RegistryFriendlyByteBuf, EquipmentScreenData> STREAM_CODEC = StreamCodec.of(
            (buf, data) -> {
                buf.writeBlockPos(data.pos);
                for (int i = 0; i < EquipmentData.SLOT_COUNT; i++) {
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, data.equipment.items[i]);
                    buf.writeVarInt(data.equipment.chances[i]);
                }
                buf.writeBoolean(data.equipment.dropChance);
            },
            buf -> {
                BlockPos pos = buf.readBlockPos();
                ItemStack[] items = new ItemStack[EquipmentData.SLOT_COUNT];
                int[] chances = new int[EquipmentData.SLOT_COUNT];
                for (int i = 0; i < EquipmentData.SLOT_COUNT; i++) {
                    items[i] = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                    chances[i] = buf.readVarInt();
                }
                return new EquipmentScreenData(pos, new EquipmentData(items, chances, buf.readBoolean()));
            }
    );
}
