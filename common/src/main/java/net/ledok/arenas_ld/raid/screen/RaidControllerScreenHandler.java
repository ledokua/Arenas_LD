package net.ledok.arenas_ld.raid.screen;

import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.dungeon.lobby.PendingJoinRequest;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class RaidControllerScreenHandler extends net.ledok.arenas_ld.activity.LobbyMenuBase {
    private final BlockPos pos;
    private List<Lobby> visibleLobbies;
    private Optional<Lobby> ownLobby;
    private List<PendingInvite> myInvites;
    private List<PendingJoinRequest> myJoinRequests;
    private List<RaidControllerData.RaidInstanceState> instances;
    private int queuePosition;
    private int estimatedWaitSeconds;
    private int maxPartySize;
    private int respawnTimeTicks;
    private long serverGameTick;
    private Set<UUID> busyPlayers;
    private Map<DifficultyTier, List<LeaderboardEntry>> topLeaderboards;
    private Set<DifficultyTier> enabledTiers;
    private Map<DifficultyTier, net.minecraft.network.chat.Component> lockedTiers;
    private Map<DifficultyTier, net.minecraft.network.chat.Component> metRequirements = Map.of();
    private net.minecraft.network.chat.Component runModifiers = net.minecraft.network.chat.Component.empty();
    private net.ledok.arenas_ld.util.RunSettings runSettings = net.ledok.arenas_ld.util.RunSettings.DEFAULT;
    private java.util.List<net.ledok.arenas_ld.rewards.RunModifierOption> modifierOptions = java.util.List.of();
    private Map<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> tierSummaries = Map.of();

    /** Client-side constructor — called when opening screen from packet data. */
    public RaidControllerScreenHandler(int syncId, Inventory playerInventory, RaidControllerData data) {
        super(ModScreenHandlers.RAID_CONTROLLER_SCREEN_HANDLER, syncId);
        this.pos = data.blockPos();
        applyData(data);
    }

    /** Server-side constructor — called when the block entity opens the screen. */
    public RaidControllerScreenHandler(int syncId, Inventory playerInventory, RaidControllerBlockEntity blockEntity) {
        super(ModScreenHandlers.RAID_CONTROLLER_SCREEN_HANDLER, syncId);
        this.pos = blockEntity.getBlockPos();
        this.visibleLobbies = List.of();
        this.ownLobby = Optional.empty();
        this.myInvites = List.of();
        this.myJoinRequests = List.of();
        this.instances = List.of();
        this.queuePosition = -1;
        this.estimatedWaitSeconds = 0;
        this.maxPartySize = blockEntity.getMaxPartySize();
        this.respawnTimeTicks = blockEntity.getRespawnTimeTicks();
        this.serverGameTick = 0L;
        this.busyPlayers = Set.of();
        this.topLeaderboards = Map.of();
        this.enabledTiers = Set.of(DifficultyTier.values());
        this.lockedTiers = Map.of();
    }

    public BlockPos getPos() {
        return pos;
    }

    public BlockPos getBlockPos() {
        return pos;
    }

    public List<Lobby> getVisibleLobbies() {
        return List.copyOf(visibleLobbies);
    }

    public Optional<Lobby> getOwnLobby() {
        return ownLobby;
    }

    public List<PendingInvite> getMyInvites() {
        return List.copyOf(myInvites);
    }

    public List<PendingJoinRequest> getMyJoinRequests() {
        return List.copyOf(myJoinRequests);
    }

    public List<RaidControllerData.RaidInstanceState> getInstances() {
        return List.copyOf(instances);
    }

    /** Returns -1 if not in queue, otherwise 1-based position. */
    public int getQueuePosition() {
        return queuePosition;
    }

    public int getEstimatedWaitSeconds() {
        return estimatedWaitSeconds;
    }

    public int getMaxPartySize() {
        return maxPartySize;
    }

    public int getRespawnTimeTicks() {
        return respawnTimeTicks;
    }

    public long getServerGameTick() {
        return serverGameTick;
    }

    public Set<UUID> getBusyPlayers() {
        return Set.copyOf(busyPlayers);
    }

    public Map<DifficultyTier, List<LeaderboardEntry>> getTopLeaderboards() {
        return Map.copyOf(topLeaderboards);
    }

    /** Tiers the builder left selectable; the screen disables the others in the picker. */
    public Set<DifficultyTier> getEnabledTiers() {
        return enabledTiers;
    }

    /** Enabled tiers the entry gate refuses this player, with the reason. */
    public Map<DifficultyTier, net.minecraft.network.chat.Component> getLockedTiers() {
        return lockedTiers;
    }

    public Map<DifficultyTier, net.minecraft.network.chat.Component> getMetRequirements() {
        return metRequirements;
    }

    /** The controller's rental mode and base loot rolls. */
    public net.ledok.arenas_ld.util.RunSettings getRunSettings() {
        return runSettings;
    }

    public net.minecraft.network.chat.Component getRunModifiers() {
        return runModifiers;
    }

    public java.util.List<net.ledok.arenas_ld.rewards.RunModifierOption> getModifierOptions() {
        return modifierOptions;
    }

    /** What each tier means, for the lobby's difficulty card. */
    public Map<DifficultyTier, net.ledok.arenas_ld.activity.TierSummary> getTierSummaries() {
        return tierSummaries;
    }

    public void applyData(RaidControllerData data) {
        this.visibleLobbies = List.copyOf(data.visibleLobbies());
        this.ownLobby = data.ownLobby();
        this.myInvites = List.copyOf(data.myInvites());
        this.myJoinRequests = List.copyOf(data.myJoinRequests());
        this.instances = List.copyOf(data.instances());
        this.queuePosition = data.queuePosition();
        this.estimatedWaitSeconds = data.estimatedWaitSeconds();
        this.maxPartySize = data.maxPartySize();
        this.respawnTimeTicks = data.respawnTimeTicks();
        this.serverGameTick = data.serverGameTick();
        this.busyPlayers = Set.copyOf(data.busyPlayers());
        this.topLeaderboards = Map.copyOf(data.topLeaderboards());
        this.enabledTiers = Set.copyOf(data.enabledTiers());
        this.lockedTiers = Map.copyOf(data.lockedTiers());
        this.metRequirements = Map.copyOf(data.metRequirements());
        this.runModifiers = data.runModifiers();
        this.runSettings = data.runSettings();
        this.modifierOptions = java.util.List.copyOf(data.modifierOptions());
        this.tierSummaries = Map.copyOf(data.tierSummaries());
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public BlockPos lobbyPos() {
        return pos;
    }

    @Override
    protected boolean isController(net.minecraft.world.level.block.entity.BlockEntity be) {
        return be instanceof RaidControllerBlockEntity;
    }

    @Override
    protected double maxDistanceSqr() {
        return 64 * 64;
    }
}
