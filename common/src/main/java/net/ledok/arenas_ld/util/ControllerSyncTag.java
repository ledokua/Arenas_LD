package net.ledok.arenas_ld.util;

import com.mojang.serialization.Codec;
import net.ledok.arenas_ld.ArenasLdMod;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * The copy of a dungeon/raid/arena controller sent to clients in chunk data and block updates, built from an
 * allowlist.
 *
 * <p>Controllers save everything into one {@code State} compound. The update tag used to be that full save with a
 * denylist of keys emptied afterwards, so every client tracking the controller's (force-loaded) chunk got anything
 * nobody had remembered to add to the list, and the server built (and threw away) a full save, every run included,
 * for each block update. Clients never read run, lobby or tier data from the block entity: lobby and admin screens
 * get theirs from menu payloads, and the Dungeon Tool overlay ({@code SelectionOverlayRenderer}, also fed by
 * {@code ToolSourceSyncPayload}) only needs the instance list. So each controller now hands over a State holding
 * only its instances, with every other list and map empty, plus its name and activity id. It keeps the saved
 * layout, so the client parses it with the same codec as a save and a new server-only field stays on the server
 * unless someone puts it here on purpose.
 */
public final class ControllerSyncTag {
    private ControllerSyncTag() {
    }

    /**
     * The update tag: {@code clientState} (the controller's State with only the client-safe parts filled in) encoded
     * under {@code State}, {@code name} under {@code nameKey}, and {@code ActivityId} when set. If the State fails to
     * encode it is left out; the client then keeps its old instance list, which only affects the builder overlay.
     */
    public static <S> CompoundTag build(Codec<S> stateCodec, S clientState, String nameKey, String name,
                                        @Nullable ResourceLocation activityId, BlockPos pos) {
        CompoundTag tag = new CompoundTag();
        stateCodec.encodeStart(NbtOps.INSTANCE, clientState)
            .resultOrPartial(err -> ArenasLdMod.LOGGER.warn("[Arenas] Failed to build the client copy of the controller at {}: {}",
                pos.toShortString(), err))
            .ifPresent(state -> tag.put("State", state));
        tag.putString(nameKey, name);
        if (activityId != null) {
            tag.putString("ActivityId", activityId.toString());
        }
        return tag;
    }

    /**
     * Called from a controller block's {@code setPlacedBy}: a controller placed from an item that carries block
     * entity data starts blank. In creative, Ctrl+pick-block fills that data from the CLIENT copy, which holds only
     * this allowlisted tag (the instance list, a few knobs, the original's id), not the tier configs or settings, so
     * the placed block used to become a half-configured duplicate. Copies that keep their settings go through a
     * structure block, WorldEdit/Axiom or an activity preset, which don't place from an item. Tells the placer.
     */
    public static void dropPickedCopy(net.minecraft.world.level.Level level, BlockPos pos,
                                      net.minecraft.world.level.block.state.BlockState state,
                                      net.minecraft.world.item.ItemStack stack,
                                      @Nullable net.minecraft.world.entity.LivingEntity placer) {
        if (level.isClientSide || !stack.has(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA)) {
            return;
        }
        net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return;
        }
        net.minecraft.world.level.block.entity.BlockEntity blank = be.getType().create(pos, state);
        if (blank == null) {
            return;
        }
        var registries = level.registryAccess();
        be.loadCustomOnly(blank.saveCustomOnly(registries), registries);
        be.setChanged();
        ArenasLdMod.LOGGER.info("[Arenas] The controller placed from an item at {} started blank (the item's copied data"
            + " is dropped)", pos.toShortString());
        if (placer instanceof net.minecraft.server.level.ServerPlayer player) {
            player.sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                "message.arenas_ld.controller.picked_copy_cleared").withStyle(net.minecraft.ChatFormatting.YELLOW));
        }
    }
}
