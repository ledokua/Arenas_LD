package net.ledok.arenas_ld.util;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.packet.AllyHealthPayload;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Sends each run member (dungeon, raid, arena) and each party member ({@code ArenasApi.setPartyProvider}: Eden's
 * parties) their teammates' health for the ally sidebar (UI rework step 4, TODO §7). Every
 * {@value #PERIOD} ticks, only to players whose list changed; health is rounded to 0.5 so regeneration doesn't
 * resend every time. A player with no teammates gets one empty list (the sidebar hides).
 */
public final class AllyHealthSync {
    private static final int PERIOD = 5;

    /** Who is in a player's party outside runs (the player included or not); null: no parties. */
    public static volatile @Nullable Function<ServerPlayer, Collection<UUID>> partyProvider;

    /** Players whose allies another mod shows ({@code ArenasApi.setAllyFramesHost}, 4.62.1); null: nobody. */
    public static volatile @Nullable Predicate<ServerPlayer> framesHost;

    private static final Map<UUID, Integer> LAST = new HashMap<>();

    private AllyHealthSync() {
    }

    /** One run as the sidebar sees it. */
    private record Group(Map<UUID, RunParticipant> participants, DownedSpectators.RunView view) {
    }

    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % PERIOD != 0) {
            return;
        }
        Predicate<ServerPlayer> host = framesHost;
        Map<UUID, Group> runOf = null; // built for the first viewer who needs it
        long now = server.overworld().getGameTime();
        Function<ServerPlayer, Collection<UUID>> parties = partyProvider;
        for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
            if (host != null && shownByHost(host, viewer)) {
                send(viewer, List.of()); // clears a sidebar shown before
                continue;
            }
            if (runOf == null) {
                runOf = groups(server);
            }
            List<AllyHealthPayload.Ally> allies = new ArrayList<>();
            Group group = runOf.get(viewer.getUUID());
            if (group != null) {
                for (Map.Entry<UUID, RunParticipant> entry : group.participants().entrySet()) {
                    if (!entry.getKey().equals(viewer.getUUID()) && allies.size() < AllyHealthPayload.MAX) {
                        allies.add(runAlly(server, group, entry.getValue(), now));
                    }
                }
            } else if (parties != null) {
                Collection<UUID> party;
                try {
                    party = parties.apply(viewer);
                } catch (RuntimeException e) {
                    party = List.of();
                }
                for (UUID member : party == null ? List.<UUID>of() : party) {
                    if (!member.equals(viewer.getUUID()) && allies.size() < AllyHealthPayload.MAX) {
                        ServerPlayer online = server.getPlayerList().getPlayer(member);
                        allies.add(online != null ? alive(online)
                            : new AllyHealthPayload.Ally(member, "?", 0, 0, 0, AllyHealthPayload.State.OFFLINE, -1));
                    }
                }
            }
            send(viewer, allies);
        }
        LAST.keySet().removeIf(uuid -> server.getPlayerList().getPlayer(uuid) == null);
    }

    /** A failing host shows nothing, so the sidebar stays. */
    private static boolean shownByHost(Predicate<ServerPlayer> host, ServerPlayer viewer) {
        try {
            return host.test(viewer);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Everyone still in a dungeon, raid or arena run, with their run. */
    private static Map<UUID, Group> groups(MinecraftServer server) {
        Map<UUID, Group> runOf = new HashMap<>();
        for (DungeonRun run : ArenasLdMod.DUNGEON_MANAGER.activeRuns()) {
            add(runOf, DownedSpectators.RunView.of(run));
        }
        for (RaidControllerBlockEntity.ControllerKey key : RaidControllerBlockEntity.getControllers()) {
            ServerLevel level = server.getLevel(key.dimension());
            if (level != null && level.getBlockEntity(key.pos()) instanceof RaidControllerBlockEntity controller) {
                for (RaidRun run : controller.getActiveRuns().values()) {
                    add(runOf, DownedSpectators.RunView.of(run));
                }
            }
        }
        for (ArenaControllerBlockEntity.ControllerKey key : ArenaControllerBlockEntity.getControllers()) {
            ServerLevel level = server.getLevel(key.dimension());
            if (level != null && level.getBlockEntity(key.pos()) instanceof ArenaControllerBlockEntity controller) {
                for (ArenaRun run : controller.getActiveRuns().values()) {
                    add(runOf, DownedSpectators.RunView.of(run));
                }
            }
        }
        return runOf;
    }

    /** {@link ArenasApi#runAllies}: everyone still in a run with the whole run; a run's members share one list. */
    public static Map<UUID, List<ArenasApi.RunAlly>> runAllies(MinecraftServer server) {
        long now = server.overworld().getGameTime();
        Map<Group, List<ArenasApi.RunAlly>> lists = new IdentityHashMap<>();
        Map<UUID, List<ArenasApi.RunAlly>> result = new HashMap<>();
        groups(server).forEach((player, group) -> result.put(player, lists.computeIfAbsent(group, run -> {
            List<ArenasApi.RunAlly> members = new ArrayList<>();
            for (RunParticipant participant : run.participants().values()) {
                AllyHealthPayload.Ally ally = runAlly(server, run, participant, now);
                members.add(new ArenasApi.RunAlly(ally.uuid(), ally.name(),
                    ArenasApi.AllyState.valueOf(ally.state().name()), ally.seconds()));
            }
            return List.copyOf(members);
        })));
        return result;
    }

    private static void add(Map<UUID, Group> runOf, DownedSpectators.RunView view) {
        Map<UUID, RunParticipant> participants = new LinkedHashMap<>(view.participants().get());
        Group group = new Group(participants, view);
        participants.forEach((uuid, participant) -> {
            // Who left (/exit, offline too long) is home again, maybe in another run already.
            if (participant.status() != RunParticipant.ParticipantStatus.REMOVED) {
                runOf.putIfAbsent(uuid, group);
            }
        });
    }

    private static AllyHealthPayload.Ally runAlly(MinecraftServer server, Group group, RunParticipant participant, long now) {
        UUID uuid = participant.playerUuid();
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        if (participant.status() == RunParticipant.ParticipantStatus.REMOVED) {
            return new AllyHealthPayload.Ally(uuid, participant.playerName(), 0, 0, 0, AllyHealthPayload.State.OUT, -1);
        }
        if (online == null) {
            return new AllyHealthPayload.Ally(uuid, participant.playerName(), 0, 0, 0, AllyHealthPayload.State.OFFLINE, -1);
        }
        if (group.view().downed().test(uuid)) {
            Long left = group.view().respawnLeft().apply(now, uuid);
            int seconds = left == null || left < 0 ? -1 : (int) ((left + 19) / 20);
            return new AllyHealthPayload.Ally(uuid, participant.playerName(), 0, online.getMaxHealth(), 0,
                AllyHealthPayload.State.DOWNED, seconds);
        }
        return alive(online);
    }

    private static AllyHealthPayload.Ally alive(ServerPlayer player) {
        return new AllyHealthPayload.Ally(player.getUUID(), player.getGameProfile().getName(), half(player.getHealth()),
            half(player.getMaxHealth()), half(player.getAbsorptionAmount()), AllyHealthPayload.State.ALIVE, -1);
    }

    private static float half(float value) {
        return Math.round(Math.max(0, value) * 2) / 2.0f;
    }

    private static void send(ServerPlayer viewer, List<AllyHealthPayload.Ally> allies) {
        int hash = allies.hashCode();
        Integer last = LAST.get(viewer.getUUID());
        if (allies.isEmpty() && last == null) {
            return; // never had any, nothing to clear
        }
        if (last != null && last == hash) {
            return;
        }
        ArenasNetwork.sendToPlayer(viewer, new AllyHealthPayload(List.copyOf(allies)));
        if (allies.isEmpty()) {
            LAST.remove(viewer.getUUID());
        } else {
            LAST.put(viewer.getUUID(), hash);
        }
    }

    public static void clear() {
        LAST.clear();
    }
}
