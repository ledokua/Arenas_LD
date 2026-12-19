package net.ledok.arenas_ld.dungeon.screen;

import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public record DungeonControllerData(
    BlockPos blockPos,
    List<Lobby> visibleLobbies,
    Optional<Lobby> ownLobby,
    List<PendingInvite> myInvites,
    List<PendingJoinRequest> myJoinRequests,
    int maxPartySize,
    Map<DifficultyTier, TierConfig> tiers,
    long serverGameTick,
    Set<UUID> busyPlayers,
    Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards,
    int queuePosition,
    int estimatedWaitSeconds,
    /** Enabled tiers the entry gate refuses this viewer, with the reason to show. */
    Map<DifficultyTier, Component> lockedTiers,
    /** Enabled tiers this viewer may enter that have a requirement label (shown green). */
    Map<DifficultyTier, Component> metRequirements,
    /** The run modifiers every run here gets now (activity modifiers, reward events); empty for none. */
    Component runModifiers,
    /** The run modifiers a lobby owner here can switch on. */
    java.util.List<net.ledok.arenas_ld.rewards.RunModifierOption> modifierOptions,
    /** The controller's rental mode and base loot rolls (4.39.0). */
    net.ledok.arenas_ld.util.RunSettings runSettings,
    /** The General tab's mob HP per extra player, for the lobby's difficulty card (4.47.0). */
    double hpScalePerPlayer
) {
    public static final StreamCodec<RegistryFriendlyByteBuf, DungeonControllerData> STREAM_CODEC = StreamCodec.of(
        DungeonControllerData::encode,
        DungeonControllerData::decode
    );

    private static void encode(RegistryFriendlyByteBuf buf, DungeonControllerData data) {
        buf.writeBlockPos(data.blockPos());

        buf.writeVarInt(data.visibleLobbies().size());
        for (Lobby lobby : data.visibleLobbies()) {
            writeTag(buf, (CompoundTag) Lobby.CODEC.encodeStart(NbtOps.INSTANCE, lobby).getOrThrow());
        }

        buf.writeBoolean(data.ownLobby().isPresent());
        data.ownLobby().ifPresent(lobby ->
            writeTag(buf, (CompoundTag) Lobby.CODEC.encodeStart(NbtOps.INSTANCE, lobby).getOrThrow()));

        buf.writeVarInt(data.myInvites().size());
        for (PendingInvite invite : data.myInvites()) {
            writeTag(buf, (CompoundTag) PendingInvite.CODEC.encodeStart(NbtOps.INSTANCE, invite).getOrThrow());
        }

        buf.writeVarInt(data.myJoinRequests().size());
        for (PendingJoinRequest req : data.myJoinRequests()) {
            writeTag(buf, (CompoundTag) PendingJoinRequest.CODEC.encodeStart(NbtOps.INSTANCE, req).getOrThrow());
        }

        buf.writeVarInt(data.maxPartySize());
        buf.writeVarInt(data.tiers().size());
        for (Map.Entry<DifficultyTier, TierConfig> entry : data.tiers().entrySet()) {
            DifficultyTier.STREAM_CODEC.encode(buf, entry.getKey());
            // Audit L21: the reward commands stay on the server; the lobby never shows them (the admin screen has its
            // own data), and every viewer got them.
            TierConfig sent = entry.getValue().rewardCommands().isEmpty() ? entry.getValue()
                : entry.getValue().withRewardCommands(List.of());
            writeTag(buf, (CompoundTag) TierConfig.CODEC.encodeStart(NbtOps.INSTANCE, sent).getOrThrow());
        }
        buf.writeVarLong(data.serverGameTick());

        buf.writeVarInt(data.busyPlayers().size());
        for (UUID busy : data.busyPlayers()) {
            buf.writeUUID(busy);
        }

        buf.writeVarInt(data.topLeaderboards().size());
        for (Map.Entry<DifficultyTier, List<LeaderboardEntry>> entry : data.topLeaderboards().entrySet()) {
            DifficultyTier.STREAM_CODEC.encode(buf, entry.getKey());
            buf.writeVarInt(entry.getValue().size());
            for (LeaderboardEntry leaderboardEntry : entry.getValue()) {
                writeTag(buf, (CompoundTag) LeaderboardEntry.CODEC.encodeStart(NbtOps.INSTANCE, leaderboardEntry).getOrThrow());
            }
        }

        buf.writeVarInt(data.queuePosition());
        buf.writeVarInt(data.estimatedWaitSeconds());

        buf.writeVarInt(data.lockedTiers().size());
        for (Map.Entry<DifficultyTier, Component> entry : data.lockedTiers().entrySet()) {
            DifficultyTier.STREAM_CODEC.encode(buf, entry.getKey());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, entry.getValue());
        }
        buf.writeVarInt(data.metRequirements().size());
        for (Map.Entry<DifficultyTier, Component> entry : data.metRequirements().entrySet()) {
            DifficultyTier.STREAM_CODEC.encode(buf, entry.getKey());
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, entry.getValue());
        }
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, data.runModifiers());
        net.ledok.arenas_ld.rewards.RunModifierOption.LIST_CODEC.encode(buf, data.modifierOptions());
        net.ledok.arenas_ld.util.RunSettings.STREAM_CODEC.encode(buf, data.runSettings());
        buf.writeDouble(data.hpScalePerPlayer());
    }

    private static DungeonControllerData decode(RegistryFriendlyByteBuf buf) {
        BlockPos blockPos = buf.readBlockPos();

        int visibleCount = buf.readVarInt();
        List<Lobby> visible = new ArrayList<>(visibleCount);
        for (int i = 0; i < visibleCount; i++) {
            visible.add(Lobby.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
        }

        Optional<Lobby> own = Optional.empty();
        if (buf.readBoolean()) {
            own = Optional.of(Lobby.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
        }

        int inviteCount = buf.readVarInt();
        List<PendingInvite> invites = new ArrayList<>(inviteCount);
        for (int i = 0; i < inviteCount; i++) {
            invites.add(PendingInvite.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
        }

        int joinReqCount = buf.readVarInt();
        List<PendingJoinRequest> joinReqs = new ArrayList<>(joinReqCount);
        for (int i = 0; i < joinReqCount; i++) {
            joinReqs.add(PendingJoinRequest.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
        }

        int maxPartySize = buf.readVarInt();
        int tierCount = buf.readVarInt();
        Map<DifficultyTier, TierConfig> tiers = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < tierCount; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            tiers.put(tier, TierConfig.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
        }
        long serverGameTick = buf.readVarLong();

        int busyCount = buf.readVarInt();
        Set<UUID> busyPlayers = new HashSet<>(busyCount);
        for (int i = 0; i < busyCount; i++) {
            busyPlayers.add(buf.readUUID());
        }

        int leaderboardMapSize = buf.readVarInt();
        Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < leaderboardMapSize; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            int entrySize = buf.readVarInt();
            List<LeaderboardEntry> entries = new ArrayList<>(entrySize);
            for (int j = 0; j < entrySize; j++) {
                entries.add(LeaderboardEntry.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
            }
            topLeaderboards.put(tier, entries);
        }

        int queuePosition = buf.readVarInt();
        int estimatedWaitSeconds = buf.readVarInt();

        int lockedCount = buf.readVarInt();
        Map<DifficultyTier, Component> lockedTiers = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < lockedCount; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            lockedTiers.put(tier, ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
        }
        int metCount = buf.readVarInt();
        Map<DifficultyTier, Component> metRequirements = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < metCount; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            metRequirements.put(tier, ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf));
        }
        Component runModifiers = ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf);
        java.util.List<net.ledok.arenas_ld.rewards.RunModifierOption> modifierOptions =
            net.ledok.arenas_ld.rewards.RunModifierOption.LIST_CODEC.decode(buf);
        net.ledok.arenas_ld.util.RunSettings runSettings = net.ledok.arenas_ld.util.RunSettings.STREAM_CODEC.decode(buf);
        double hpScalePerPlayer = buf.readDouble();

        return new DungeonControllerData(blockPos, visible, own, invites, joinReqs, maxPartySize, tiers, serverGameTick, busyPlayers, topLeaderboards, queuePosition, estimatedWaitSeconds, lockedTiers, metRequirements, runModifiers, modifierOptions, runSettings,
            hpScalePerPlayer);
    }

    private static void writeTag(RegistryFriendlyByteBuf buf, CompoundTag tag) {
        buf.writeNbt(tag);
    }

    private static CompoundTag readTag(RegistryFriendlyByteBuf buf) {
        CompoundTag tag = buf.readNbt();
        if (tag == null) {
            throw new IllegalStateException("Expected compound tag in DungeonControllerData packet");
        }
        return tag;
    }
}
