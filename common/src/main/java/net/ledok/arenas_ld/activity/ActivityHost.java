package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * A controller block entity that is one activity of the public API: the dungeon, raid and arena
 * controllers. Holds the stable id and reports what the API lists.
 */
public interface ActivityHost {
    ArenasApi.ActivityType activityType();

    /** Null only until the controller's first server tick assigns one. */
    @Nullable ResourceLocation activityId();

    /** True when the controller was loaded from a save that predates activity ids (it gets one, with a warning). */
    boolean loadedWithoutId();

    /**
     * True when the saved settings failed to parse at the last load (the controller may now hold defaults or only
     * part of its settings). {@link SettingsSnapshots} never overwrites the activity's good snapshot from such a
     * controller; a restore clears it.
     */
    default boolean settingsLoadFailed() {
        return false;
    }

    default void clearSettingsLoadFailed() {
    }

    /** Stores the id without validation; {@link ActivityRegistry} owns uniqueness. */
    void storeActivityId(ResourceLocation id);

    /** The admin-entered name; may be blank. */
    String activityName();

    void setActivityName(String name);

    /**
     * This controller is a copy of another (a copied block brings the original's saved data): keep
     * the settings, drop everything that belongs to the original — instances, lobbies, queue,
     * invites, runs, leaderboards. Called before the copy's first tick, so copied runs never tick.
     *
     * @param original the original's controller when it is loaded, else null
     */
    void clearCopiedState(@Nullable ActivityHost original);

    /** The enabled difficulties, lowest first; empty for arenas. */
    List<DifficultyTier> enabledTiers();

    /**
     * What the controller is doing now, for {@code ArenasApi.status}. Polled often: read only what
     * the controller holds in memory, never a block entity or entity whose chunk may not be loaded
     * (guard with {@code level.isLoaded}), and never load a chunk.
     */
    LiveStatus liveStatus();

    /**
     * Staff ends runs ({@code ArenasApi.forceEnd}): a run still going ends as a forced loss
     * ({@code Outcome.FORCED}, players returned after the exit timer); a run already on its exit
     * timer is closed now, keeping its result. Safe to call from outside the controller's tick.
     *
     * @param instance the instance whose run to end, or null for every run
     * @return how many runs were ended or closed
     */
    int forceEnd(@Nullable ArenasApi.InstanceRef instance);

    /**
     * Staff makes instances on cooldown free ({@code ArenasApi.resetCooldowns}). The cooldown is cut to its last
     * tick, so the controller's own tick frees it as usual (the queue moves on, screens update).
     *
     * @param instance the instance, or null for every instance on cooldown
     * @return how many instances were on cooldown
     */
    int resetCooldowns(@Nullable ArenasApi.InstanceRef instance);

    /** How many entries this controller's leaderboards hold (every difficulty), for the season reset preview. */
    int leaderboardEntryCount();

    /**
     * Staff starts a new season ({@code /arenasld activity season reset leaderboards}): empties every
     * leaderboard here (every difficulty), saves, and updates open screens. Runs and settings stay.
     *
     * @return how many entries were removed
     */
    int clearLeaderboards();

    /** True while an instance is being prepared, started, played, or closed here. */
    default boolean holdsInstance(InstanceKey instance) { return false; }

    /**
     * Sends fresh data to everyone looking at this controller after a change made from outside its
     * screens (a rename through the API): a block update, the lobby screens' snapshot and the admin
     * screens' snapshot ({@link AdminScreens#viewers}).
     */
    void syncViewers();

    /** The controller's lobbies (forming, ready, queued and in a run). */
    List<net.ledok.arenas_ld.dungeon.lobby.Lobby> getLobbies();

    int getMaxPartySize();

    /** The lobby's 1-based place in this controller's instance queue, or 0 when it isn't queued (for the HUD badge). */
    default int queuePlace(UUID lobbyId) {
        return 0;
    }

    /**
     * When the lobby holds the queue's priority (an instance is free and it is the front): the game tick its
     * priority runs out and passes to the next lobby, or 0 when it can't run out (no other lobby is waiting);
     * -1 when the lobby doesn't hold priority. For the HUD badge's "Your turn" countdown.
     */
    default long priorityDeadlineTick(UUID lobbyId) {
        return -1L;
    }

    /**
     * Takes the player out of their lobby here (ownership passes to another member, or the lobby closes when they
     * were alone); false when they aren't in one or it is in a run. The caller syncs viewers.
     */
    boolean leaveLobby(UUID player);

    /** Joins a PUBLIC lobby here (the controller's own checks: full, gate, one lobby at a time); false when it can't. */
    boolean joinLobby(net.minecraft.server.level.ServerPlayer player, UUID lobbyId);

    /** Asks to join a FRIENDS lobby here (its owner accepts or declines); false when it can't. */
    boolean requestJoin(net.minecraft.server.level.ServerPlayer player, UUID lobbyId);

    /** Makes a lobby here for the player (the controller's usual checks; they are told why not); false when it can't. */
    boolean createLobbyFor(net.minecraft.server.level.ServerPlayer player);

    /**
     * The owner's lobby here gets all these settings at once ({@code tier} null keeps it), with one notice to the
     * members. Null when done; otherwise why not.
     */
    @org.jetbrains.annotations.Nullable net.minecraft.network.chat.Component applyLobbySettings(
        net.minecraft.server.level.ServerPlayer owner, @org.jetbrains.annotations.Nullable DifficultyTier tier,
        java.util.Set<String> modifiers, net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility visibility, int minLevel);

    /**
     * The run level of {@code tier}: the admin's explicit level (4.47.0), else the level in its reward loot table
     * ("…/level_20" → 20); -1 when it has none.
     * Rental kits never go above it.
     */
    default int runLevel(@org.jetbrains.annotations.Nullable DifficultyTier tier) {
        return -1;
    }

    /** The open invites of this controller's lobbies (expired ones may still be listed: compare their tick). */
    default List<net.ledok.arenas_ld.dungeon.lobby.PendingInvite> pendingInvites() {
        return List.of();
    }

    /** The loot tables a win pays out here ({@code tier} null: arenas, or any). For "possible drops". */
    List<String> rewardLootTables(@org.jetbrains.annotations.Nullable DifficultyTier tier);

    /**
     * A controller's in-memory state for {@code ArenasApi.status}; {@link ActivityAdmin} adds the
     * id-level warnings.
     *
     * @param openLobbies    lobbies forming or ready (queued included), not those whose run started
     * @param queuedLobbies  lobbies waiting for a free instance (stale queue ids not counted)
     * @param waitingPlayers members of the open lobbies
     */
    record LiveStatus(List<ArenasApi.InstanceStatus> instances, List<ArenasApi.RunStatus> runs,
                      int openLobbies, int queuedLobbies, int waitingPlayers) {
        public LiveStatus {
            instances = List.copyOf(instances);
            runs = List.copyOf(runs);
        }
    }

    default BlockEntity asBlockEntity() {
        return (BlockEntity) this;
    }

    /** The difficulty id the API uses for a tier ({@code "easy"} … {@code "nightmare"}). */
    static String difficultyId(DifficultyTier tier) {
        return tier.name().toLowerCase(java.util.Locale.ROOT);
    }
}
