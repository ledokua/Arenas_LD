package net.ledok.arenas_ld.packet;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.ledok.arenas_ld.rewards.RaidExperiencePacing;
import net.ledok.arenas_ld.rewards.XpLevelWindow;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/**
 * Server → the viewer of a dungeon or raid controller (4.49.0): for each tier where the XP level window cuts their XP,
 * how many levels above its run level they are and their XP share, so the lobby's difficulty card says so before they
 * enter. Tiers with full XP are left out; an empty map clears the controller's entry.
 */
public record XpWindowPayload(BlockPos controller, Map<String, Integer> above, Map<String, Double> share)
    implements CustomPacketPayload {
    public static final Type<XpWindowPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(ArenasLdMod.MOD_ID, "xp_window"));
    public static final StreamCodec<RegistryFriendlyByteBuf, XpWindowPayload> STREAM_CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeBlockPos(p.controller());
            buf.writeVarInt(p.above().size());
            for (var entry : p.above().entrySet()) {
                buf.writeUtf(entry.getKey(), 32);
                buf.writeVarInt(entry.getValue());
                buf.writeDouble(p.share().getOrDefault(entry.getKey(), 1.0));
            }
        },
        buf -> {
            BlockPos pos = buf.readBlockPos();
            int n = Math.min(buf.readVarInt(), DifficultyTier.values().length);
            Map<String, Integer> above = new LinkedHashMap<>();
            Map<String, Double> share = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) {
                String tier = buf.readUtf(32);
                above.put(tier, buf.readVarInt());
                share.put(tier, buf.readDouble());
            }
            return new XpWindowPayload(pos, above, share);
        });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * Sends {@code player} their XP shares for the controller at {@code pos}: {@code runLevel} gives each tier's run
     * level (-1 = none), {@code mode} is "raid" or "dungeon". Nothing without Puffish Skills or an unreadable level.
     */
    public static void send(ServerPlayer player, BlockPos pos, String mode, IntUnaryOperator runLevel) {
        if (!ArenasPlatform.INSTANCE.isModLoaded("puffish_skills") || !XpLevelWindow.appliesTo(mode)) {
            return;
        }
        int classLevel = RaidExperiencePacing.classLevel(player);
        if (classLevel < 0) {
            return;
        }
        Map<String, Integer> above = new LinkedHashMap<>();
        Map<String, Double> share = new LinkedHashMap<>();
        for (DifficultyTier tier : DifficultyTier.values()) {
            int level = runLevel.applyAsInt(tier.ordinal());
            Double cut = XpLevelWindow.previewShare(mode, classLevel, level);
            if (cut != null) {
                String id = ActivityHost.difficultyId(tier);
                above.put(id, classLevel - level);
                share.put(id, cut);
            }
        }
        ArenasNetwork.sendToPlayer(player, new XpWindowPayload(pos, above, share));
    }
}
