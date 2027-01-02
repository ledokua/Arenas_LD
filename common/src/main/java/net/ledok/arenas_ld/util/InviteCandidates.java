package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.PendingInvite;
import net.ledok.arenas_ld.packet.InviteCandidatesPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The lobby invite picker's list (4.40.3, LeDok): every other online player, with their relation to the owner (from
 * {@link ArenasApi#setPlayerRelations}), whether they're in the party or already invited, and the invite filter's
 * refusal. The client adds the busy states it already knows (in a lobby, in a run).
 */
public final class InviteCandidates {
    /** {@link ArenasApi#setPlayerRelations}; null: nobody is related. */
    public static volatile ArenasApi.@Nullable PlayerRelations relations;
    /** {@link ArenasApi#setPlayerVisibility}; null: everyone visible. */
    public static volatile java.util.function.@Nullable BiPredicate<ServerPlayer, ServerPlayer> visibility;

    /** Whether {@code candidate} shows in lists sent to {@code viewer} (see {@link ArenasApi#setPlayerVisibility}). */
    public static boolean visibleTo(ServerPlayer viewer, ServerPlayer candidate) {
        var filter = visibility;
        if (filter == null || viewer == candidate) {
            return true;
        }
        try {
            return filter.test(viewer, candidate);
        } catch (RuntimeException | LinkageError e) {
            ArenasLdMod.LOGGER.warn("[Arenas] The player visibility filter failed; it is dropped", e);
            visibility = null;
            return true;
        }
    }

    private static final java.util.Set<String> FAILED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Asked for every player in a list: one line per kind of failure, not one per player. */
    private static void logOnce(String what, Throwable e) {
        if (FAILED.add(what + " " + e.getClass().getName())) {
            ArenasLdMod.LOGGER.warn("[Arenas] The player {} failed (logged once)", what, e);
        }
    }

    private InviteCandidates() {
    }

    /** The list for {@code viewer}, owner of a lobby at {@code controller}; null when they own none there. */
    public static @Nullable InviteCandidatesPayload build(ServerPlayer viewer, BlockPos controller) {
        // 4.40.8: the lobby screen's bound controller (a hub-opened lobby is in another dimension), as every lobby
        // packet resolves it; the player's own level only for a screen opened at the block.
        if (!(net.ledok.arenas_ld.activity.LobbyScreens.controller(viewer, controller,
                net.minecraft.world.level.block.entity.BlockEntity.class) instanceof ActivityHost host)) {
            return null;
        }
        Lobby lobby = null;
        for (Lobby candidate : host.getLobbies()) {
            if (candidate.ownerUuid().equals(viewer.getUUID())) {
                lobby = candidate;
                break;
            }
        }
        if (lobby == null) {
            return null;
        }
        var hostLevel = host.asBlockEntity().getLevel();
        long now = hostLevel != null ? hostLevel.getGameTime() : viewer.serverLevel().getGameTime();
        Set<UUID> invited = new HashSet<>();
        for (PendingInvite invite : host.pendingInvites()) {
            if (invite.lobbyId().equals(lobby.lobbyId()) && invite.expiresAtTick() > now) {
                invited.add(invite.invitedUuid());
            }
        }
        ResolvedFilter filter = new ResolvedFilter(host);
        List<InviteCandidatesPayload.Entry> entries = new ArrayList<>();
        for (ServerPlayer other : viewer.server.getPlayerList().getPlayers()) {
            UUID id = other.getUUID();
            if (id.equals(viewer.getUUID())) {
                continue;
            }
            boolean member = lobby.members().contains(id);
            if (!member && !visibleTo(viewer, other)) {
                continue; // hidden from this viewer (vanished staff); a party member always shows
            }
            entries.add(new InviteCandidatesPayload.Entry(id, other.getGameProfile().getName(),
                relation(viewer, id).ordinal(), member, invited.contains(id),
                member ? Optional.empty() : Optional.ofNullable(filter.refusal(viewer, id))));
            if (entries.size() >= 256) {
                break;
            }
        }
        return new InviteCandidatesPayload(controller, entries);
    }

    /**
     * Whether a FRIENDS lobby lets {@code player} see it and ask to join (4.46.0, Eden review finding 66): its members,
     * players with a live invite to it, and the owner's friends as the relations provider tells them. With no provider
     * nobody is a friend, so a friends-only lobby is private plus invites. Checked on the server, because a modified
     * client can send a join request for any lobby id.
     */
    public static boolean friendsLobbyAdmits(ServerPlayer player, Lobby lobby, Collection<PendingInvite> invites) {
        UUID id = player.getUUID();
        if (lobby.isMember(id)) {
            return true;
        }
        long now = player.server.overworld().getGameTime();
        for (PendingInvite invite : invites) {
            if (invite.lobbyId().equals(lobby.lobbyId()) && invite.invitedUuid().equals(id) && invite.expiresAtTick() > now) {
                return true;
            }
        }
        if (relations == null) {
            return false;
        }
        // The provider answers for a ServerPlayer: ask from the owner's side while they're online, otherwise from the
        // player's (a friendship goes both ways).
        ServerPlayer owner = player.server.getPlayerList().getPlayer(lobby.ownerUuid());
        ArenasApi.PlayerRelation relation = owner != null ? relation(owner, id) : relation(player, lobby.ownerUuid());
        return relation == ArenasApi.PlayerRelation.FRIEND;
    }

    public static ArenasApi.PlayerRelation relation(ServerPlayer viewer, UUID other) {
        ArenasApi.PlayerRelations provider = relations;
        if (provider == null) {
            return ArenasApi.PlayerRelation.NONE;
        }
        try {
            ArenasApi.PlayerRelation relation = provider.relation(viewer, other);
            return relation == null ? ArenasApi.PlayerRelation.NONE : relation;
        } catch (RuntimeException | LinkageError e) {
            logOnce("relations provider", e);
            return ArenasApi.PlayerRelation.NONE;
        }
    }

    /** The invite filter asked without telling anyone (the real invite still asks it and tells the inviter). */
    private record ResolvedFilter(ActivityHost host) {
        @Nullable Component refusal(ServerPlayer viewer, UUID other) {
            ArenasApi.InviteFilter filter = net.ledok.arenas_ld.activity.EntryGates.inviteFilter;
            if (filter == null) {
                return null;
            }
            try {
                var id = host.activityId();
                return filter.refuse(viewer, other, id == null ? "" : id.toString());
            } catch (RuntimeException e) {
                return null;
            }
        }
    }
}
