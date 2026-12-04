package net.ledok.arenas_ld.raid.screen;

import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.util.InstanceStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public record RaidControllerData(
    BlockPos blockPos,
    List<Lobby> visibleLobbies,
    Optional<Lobby> ownLobby,
    List<PendingInvite> myInvites,
    List<PendingJoinRequest> myJoinRequests,
    List<RaidInstanceState> instances,
    int queuePosition,
    int estimatedWaitSeconds,
    int maxPartySize,
    int respawnTimeTicks,
    long serverGameTick,
    Set<UUID> busyPlayers,
    Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards,
    Set<DifficultyTier> enabledTiers,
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
    /** Per tier: what it means, for the lobby's difficulty card (4.47.0). */
    Map<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> tierSummaries
) {
    /**
     * Flat data representation of a single raid instance, suitable for sending to the client.
     */
    public record RaidInstanceState(BlockPos spawnerPos, String dimension, InstanceStatus status, int cooldownTicks) {}

    public static final StreamCodec<RegistryFriendlyByteBuf, RaidControllerData> STREAM_CODEC = StreamCodec.of(
        RaidControllerData::encode,
        RaidControllerData::decode
    );

    private static void encode(RegistryFriendlyByteBuf buf, RaidControllerData data) {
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

        buf.writeVarInt(data.instances().size());
        for (RaidInstanceState inst : data.instances()) {
            buf.writeBlockPos(inst.spawnerPos());
            buf.writeUtf(inst.dimension());
            buf.writeVarInt(inst.status().ordinal());
            buf.writeVarInt(inst.cooldownTicks());
        }

        buf.writeVarInt(data.queuePosition());
        buf.writeVarInt(data.estimatedWaitSeconds());
        buf.writeVarInt(data.maxPartySize());
        buf.writeVarInt(data.respawnTimeTicks());
        buf.writeVarLong(data.serverGameTick());

        buf.writeVarInt(data.busyPlayers().size());
        for (UUID uuid : data.busyPlayers()) {
            buf.writeUUID(uuid);
        }

        // Write all DifficultyTier entries in fixed order
        DifficultyTier[] tiers = DifficultyTier.values();
        buf.writeVarInt(tiers.length);
        for (DifficultyTier tier : tiers) {
            DifficultyTier.STREAM_CODEC.encode(buf, tier);
            List<LeaderboardEntry> entries = data.topLeaderboards().getOrDefault(tier, List.of());
            buf.writeVarInt(entries.size());
            for (LeaderboardEntry entry : entries) {
                writeTag(buf, (CompoundTag) LeaderboardEntry.CODEC.encodeStart(NbtOps.INSTANCE, entry).getOrThrow());
            }
        }

        buf.writeVarInt(data.enabledTiers().size());
        for (DifficultyTier tier : data.enabledTiers()) {
            DifficultyTier.STREAM_CODEC.encode(buf, tier);
        }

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
        buf.writeVarInt(data.tierSummaries().size());
        for (Map.Entry<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> entry : data.tierSummaries().entrySet()) {
            DifficultyTier.STREAM_CODEC.encode(buf, entry.getKey());
            net.ledok.arenas_ld.activity.TierSummary.STREAM_CODEC.encode(buf, entry.getValue());
        }
    }

    private static RaidControllerData decode(RegistryFriendlyByteBuf buf) {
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

        int instanceCount = buf.readVarInt();
        List<RaidInstanceState> instances = new ArrayList<>(instanceCount);
        InstanceStatus[] statusValues = InstanceStatus.values();
        for (int i = 0; i < instanceCount; i++) {
            BlockPos spawnerPos = buf.readBlockPos();
            String dimension = buf.readUtf();
            int statusOrdinal = buf.readVarInt();
            InstanceStatus status = (statusOrdinal >= 0 && statusOrdinal < statusValues.length)
                ? statusValues[statusOrdinal]
                : InstanceStatus.FREE;
            int cooldownTicks = buf.readVarInt();
            instances.add(new RaidInstanceState(spawnerPos, dimension, status, cooldownTicks));
        }

        int queuePosition = buf.readVarInt();
        int estimatedWaitSeconds = buf.readVarInt();
        int maxPartySize = buf.readVarInt();
        int respawnTimeTicks = buf.readVarInt();
        long serverGameTick = buf.readVarLong();

        int busyCount = buf.readVarInt();
        Set<UUID> busyPlayers = new HashSet<>(busyCount);
        for (int i = 0; i < busyCount; i++) {
            busyPlayers.add(buf.readUUID());
        }

        int leaderboardTierCount = buf.readVarInt();
        Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < leaderboardTierCount; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            int entryCount = buf.readVarInt();
            List<LeaderboardEntry> entries = new ArrayList<>(entryCount);
            for (int j = 0; j < entryCount; j++) {
                entries.add(LeaderboardEntry.CODEC.parse(NbtOps.INSTANCE, readTag(buf)).getOrThrow());
            }
            topLeaderboards.put(tier, entries);
        }

        int enabledCount = buf.readVarInt();
        Set<DifficultyTier> enabledTiers = new HashSet<>(enabledCount);
        for (int i = 0; i < enabledCount; i++) {
            enabledTiers.add(DifficultyTier.STREAM_CODEC.decode(buf));
        }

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
        int summaryCount = buf.readVarInt();
        Map<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> tierSummaries = new EnumMap<>(DifficultyTier.class);
        for (int i = 0; i < summaryCount; i++) {
            DifficultyTier tier = DifficultyTier.STREAM_CODEC.decode(buf);
            tierSummaries.put(tier, net.ledok.arenas_ld.activity.TierSummary.STREAM_CODEC.decode(buf));
        }

        return new RaidControllerData(
            blockPos, visible, own, invites, joinReqs, instances,
            queuePosition, estimatedWaitSeconds, maxPartySize, respawnTimeTicks, serverGameTick, busyPlayers,
            topLeaderboards, enabledTiers, lockedTiers, metRequirements, runModifiers, modifierOptions, runSettings,
            tierSummaries
        );
    }

    private static void writeTag(RegistryFriendlyByteBuf buf, CompoundTag tag) {
        buf.writeNbt(tag);
    }

    private static CompoundTag readTag(RegistryFriendlyByteBuf buf) {
        CompoundTag tag = buf.readNbt();
        if (tag == null) {
            throw new IllegalStateException("Expected compound tag in RaidControllerData packet");
        }
        return tag;
    }
}
