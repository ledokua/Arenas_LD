package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.LobbyMenuBase;
import net.ledok.arenas_ld.activity.LobbyScreens;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.packet.ArenaLobbyActionPayload;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyStatus;
import net.ledok.arenas_ld.dungeon.packet.LeaveLobbyPayload;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.packet.RaidLeaveLobbyPayload;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The lobby flow follows the same rules on the dungeon, raid and arena controllers (the first step toward one lobby
 * implementation): joining drops the player's invites, the READY badge follows who is in the lobby, and a kicked
 * player can't walk back in on an old invite. One scenario runs against all three controllers.
 */
public final class LobbyCleanupGameTests {
    private LobbyCleanupGameTests() {
    }

    /** The per-controller calls the scenario needs that {@link ActivityHost} doesn't carry. */
    private record Ops(String name, ActivityHost host, Predicate<ServerPlayer> ready,
                       BiPredicate<ServerPlayer, UUID> invite, BiPredicate<ServerPlayer, UUID> kick,
                       BiPredicate<ServerPlayer, UUID> acceptInvite) {
    }

    public static void sameRulesEverywhere(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos raidRel = new BlockPos(3, 1, 1);
        BlockPos arenaRel = new BlockPos(5, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            List<Ops> all = List.of(
                new Ops("dungeon", dungeon, dungeon::toggleReady, dungeon::invitePlayer, dungeon::kickFromLobby, dungeon::acceptInvite),
                new Ops("raid", raid, raid::toggleReady, raid::invitePlayer, raid::kickFromLobby, raid::acceptInvite),
                new Ops("arena", arena, arena::toggleReady, arena::invitePlayer, arena::kickFromLobby, arena::acceptInvite));
            for (Ops ops : all) {
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                    "gt_lobby_" + ops.name() + "_" + UUID.randomUUID().toString().substring(0, 8));
                helper.assertTrue(ActivityRegistry.changeId(ops.host(), id.toString()) == null, ops.name() + ": test id set");
                ServerPlayer owner = helper.makeMockServerPlayerInLevel();
                ServerPlayer guest = helper.makeMockServerPlayerInLevel();
                moddedClient.accept(owner);
                moddedClient.accept(guest);
                try {
                    run(helper, ops, owner, guest);
                } finally {
                    ops.host().leaveLobby(guest.getUUID());
                    ops.host().leaveLobby(owner.getUUID());
                    owner.server.getPlayerList().remove(guest);
                    owner.server.getPlayerList().remove(owner);
                }
            }
            helper.succeed();
        });
    }

    private static void run(GameTestHelper helper, Ops ops, ServerPlayer owner, ServerPlayer guest) {
        String n = ops.name() + ": ";
        ActivityHost host = ops.host();
        helper.assertTrue(host.createLobbyFor(owner), n + "the owner makes a lobby");
        Lobby lobby = lobbyOf(host, owner.getUUID());
        helper.assertTrue(lobby != null, n + "the owner is in it");
        UUID lobbyId = lobby.lobbyId();
        helper.assertTrue(ops.ready().test(owner), n + "the owner gets ready");
        helper.assertTrue(lobbyOf(host, owner.getUUID()).status() == LobbyStatus.READY, n + "a lone ready owner is READY");

        // An invite, then a public join: the invite goes with the join.
        helper.assertTrue(ops.invite().test(owner, guest.getUUID()), n + "the owner invites the guest");
        helper.assertTrue(invitesFor(host, guest.getUUID()) == 1, n + "the invite is pending");
        helper.assertTrue(host.joinLobby(guest, lobbyId), n + "the guest joins publicly");
        helper.assertTrue(invitesFor(host, guest.getUUID()) == 0, n + "joining drops the guest's invites");
        helper.assertTrue(lobbyOf(host, owner.getUUID()).status() == LobbyStatus.FORMING,
            n + "an unready newcomer makes the lobby FORMING");

        // The kick: the guest is out, the rest is ready again, and nothing lets them straight back in.
        helper.assertTrue(ops.kick().test(owner, guest.getUUID()), n + "the owner kicks the guest");
        Lobby after = lobbyOf(host, owner.getUUID());
        helper.assertTrue(after != null && !after.isMember(guest.getUUID()), n + "the guest is out");
        helper.assertTrue(after.status() == LobbyStatus.READY, n + "the ready owner alone is READY again");
        helper.assertTrue(invitesFor(host, guest.getUUID()) == 0, n + "no invite is left for the kicked guest");
        helper.assertFalse(ops.acceptInvite().test(guest, lobbyId), n + "the kicked guest can't accept their way back");
    }

    /**
     * Leaving or being kicked drops only that lobby's invite: a dungeon player who holds another party's invite
     * can still take it afterwards (before 4.47.0 the dungeon dropped all of their invites on leave and kick).
     */
    public static void otherInviteSurvivesLeaveAndKick(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_lobby_keep_" + UUID.randomUUID().toString().substring(0, 8));
            helper.assertTrue(ActivityRegistry.changeId(dungeon, id.toString()) == null, "test id set");
            ServerPlayer ownerX = helper.makeMockServerPlayerInLevel();
            ServerPlayer ownerY = helper.makeMockServerPlayerInLevel();
            ServerPlayer guest = helper.makeMockServerPlayerInLevel();
            List<ServerPlayer> made = List.of(ownerX, ownerY, guest);
            made.forEach(moddedClient);
            try {
                helper.assertTrue(dungeon.createLobbyFor(ownerX) && dungeon.createLobbyFor(ownerY), "two lobbies");
                UUID x = lobbyOf(dungeon, ownerX.getUUID()).lobbyId();
                UUID y = lobbyOf(dungeon, ownerY.getUUID()).lobbyId();

                // Leave: the guest joined X, holds Y's invite, leaves X, then takes Y's invite.
                helper.assertTrue(dungeon.joinLobby(guest, x), "the guest joins X");
                helper.assertTrue(dungeon.invitePlayer(ownerY, guest.getUUID()), "Y invites the guest");
                helper.assertTrue(dungeon.leaveLobby(guest.getUUID()), "the guest leaves X");
                helper.assertTrue(invitesFor(dungeon, guest.getUUID()) == 1, "Y's invite survives the leave");
                helper.assertTrue(dungeon.acceptInvite(guest, y), "the guest accepts Y's invite");
                helper.assertTrue(lobbyOf(dungeon, guest.getUUID()).lobbyId().equals(y), "the guest is in Y");
                helper.assertTrue(dungeon.leaveLobby(guest.getUUID()), "the guest leaves Y");

                // Kick: the same with X kicking the guest out.
                helper.assertTrue(dungeon.joinLobby(guest, x), "the guest joins X again");
                helper.assertTrue(dungeon.invitePlayer(ownerY, guest.getUUID()), "Y invites the guest again");
                helper.assertTrue(dungeon.kickFromLobby(ownerX, guest.getUUID()), "X kicks the guest");
                helper.assertTrue(invitesFor(dungeon, guest.getUUID()) == 1, "Y's invite survives the kick");
                helper.assertTrue(dungeon.acceptInvite(guest, y), "the kicked guest accepts Y's invite");
                helper.assertTrue(invitesFor(dungeon, guest.getUUID()) == 0, "joining drops what is left");
            } finally {
                for (ServerPlayer player : made) {
                    dungeon.leaveLobby(player.getUUID());
                }
                for (ServerPlayer player : made) {
                    guest.server.getPlayerList().remove(player);
                }
            }
            helper.succeed();
        });
    }

    /**
     * A player busy elsewhere (a duel, the tutorial) can't join a raid or arena lobby publicly, be invited to an
     * arena, or accept an invite they got before. Skipped (passes) when BusyLib isn't loaded.
     */
    public static void busyPlayersRefused(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos raidRel = new BlockPos(1, 1, 1);
        BlockPos arenaRel = new BlockPos(3, 1, 1);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            RaidControllerBlockEntity raid = helper.getBlockEntity(raidRel);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(arenaRel);
            List<Ops> all = List.of(
                new Ops("raid", raid, raid::toggleReady, raid::invitePlayer, raid::kickFromLobby, raid::acceptInvite),
                new Ops("arena", arena, arena::toggleReady, arena::invitePlayer, arena::kickFromLobby, arena::acceptInvite));
            String reason = "arenas_ld:gametest_busy";
            for (Ops ops : all) {
                String n = ops.name() + ": ";
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                    "gt_lobby_busy_" + ops.name() + "_" + UUID.randomUUID().toString().substring(0, 8));
                helper.assertTrue(ActivityRegistry.changeId(ops.host(), id.toString()) == null, n + "test id set");
                ServerPlayer owner = helper.makeMockServerPlayerInLevel();
                ServerPlayer guest = helper.makeMockServerPlayerInLevel();
                moddedClient.accept(owner);
                moddedClient.accept(guest);
                try {
                    helper.assertTrue(ops.host().createLobbyFor(owner), n + "the owner makes a lobby");
                    UUID lobbyId = lobbyOf(ops.host(), owner.getUUID()).lobbyId();
                    helper.assertTrue(ops.invite().test(owner, guest.getUUID()), n + "invited while free");
                    BusyStateCompat.setBusy(guest.getUUID(), reason);
                    if (!BusyStateCompat.isBusy(guest.getUUID())) {
                        continue; // no BusyLib in this run: nothing to check
                    }
                    helper.assertFalse(ops.host().joinLobby(guest, lobbyId), n + "a busy player can't join publicly");
                    helper.assertFalse(ops.acceptInvite().test(guest, lobbyId), n + "a busy player can't accept");
                    helper.assertFalse(lobbyOf(ops.host(), owner.getUUID()).isMember(guest.getUUID()), n + "not a member");
                    if (ops.name().equals("arena")) {
                        ops.host().leaveLobby(owner.getUUID());
                        helper.assertTrue(ops.host().createLobbyFor(owner), n + "a new lobby");
                        helper.assertFalse(ops.invite().test(owner, guest.getUUID()), n + "a busy player can't be invited");
                    }
                    BusyStateCompat.clearBusy(guest.getUUID(), reason);
                    UUID current = lobbyOf(ops.host(), owner.getUUID()).lobbyId();
                    helper.assertTrue(ops.host().joinLobby(guest, current), n + "free again, the guest can join");
                } finally {
                    BusyStateCompat.clearBusy(guest.getUUID(), reason);
                    ops.host().leaveLobby(guest.getUUID());
                    ops.host().leaveLobby(owner.getUUID());
                    owner.server.getPlayerList().remove(guest);
                    owner.server.getPlayerList().remove(owner);
                }
            }
            helper.succeed();
        });
    }

    /**
     * 4.61.0 (audit M2): a dungeon invite goes only to an online player, a repeat while one is pending is refused
     * (no second pair of chat lines), and one lobby holds at most 16 pending invites, as raids and arenas refuse.
     */
    public static void dungeonInviteDedupOnlineCap(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(dungeonRel);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                "gt_invite_m2_" + UUID.randomUUID().toString().substring(0, 8));
            helper.assertTrue(ActivityRegistry.changeId(dungeon, id.toString()) == null, "test id set");
            List<ServerPlayer> made = new java.util.ArrayList<>();
            try {
                ServerPlayer owner = helper.makeMockServerPlayerInLevel();
                made.add(owner);
                moddedClient.accept(owner);
                helper.assertTrue(dungeon.createLobbyFor(owner), "the owner makes a lobby");
                helper.assertFalse(dungeon.invitePlayer(owner, UUID.randomUUID()), "an offline UUID gets no invite");
                helper.assertTrue(dungeon.getPendingInvites().isEmpty(), "nothing was saved for it");

                for (int i = 0; i < 17; i++) {
                    ServerPlayer guest = helper.makeMockServerPlayerInLevel();
                    made.add(guest);
                    moddedClient.accept(guest);
                }
                ServerPlayer first = made.get(1);
                helper.assertTrue(dungeon.invitePlayer(owner, first.getUUID()), "the first invite goes");
                helper.assertFalse(dungeon.invitePlayer(owner, first.getUUID()), "a repeat while pending is refused");
                helper.assertTrue(invitesFor(dungeon, first.getUUID()) == 1, "still one invite");
                for (int i = 2; i < 17; i++) {
                    helper.assertTrue(dungeon.invitePlayer(owner, made.get(i).getUUID()), "invite " + i + " goes");
                }
                helper.assertTrue(dungeon.getPendingInvites().size() == 16, "16 pending, got " + dungeon.getPendingInvites().size());
                helper.assertFalse(dungeon.invitePlayer(owner, made.get(17).getUUID()), "the 17th is over the cap");
            } finally {
                for (ServerPlayer player : made) {
                    dungeon.leaveLobby(player.getUUID());
                }
                for (ServerPlayer player : made) {
                    player.server.getPlayerList().remove(player);
                }
            }
            helper.succeed();
        });
    }

    /**
     * 4.62.6 / 4.63.6: "Leave" works from another dimension when the screen closes right behind it, as in a hub. Replays the
     * server's order on Fabric: the leave packet's task, the close packet's task, then the leave packet's body.
     */
    public static void leaveAsTheScreenCloses(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos dungeonRel = new BlockPos(1, 1, 1);
        BlockPos raidRel = new BlockPos(3, 1, 1);
        BlockPos arenaRel = new BlockPos(5, 1, 1);
        helper.setBlock(dungeonRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(raidRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(arenaRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            BlockPos dungeonPos = helper.absolutePos(dungeonRel);
            BlockPos raidPos = helper.absolutePos(raidRel);
            BlockPos arenaPos = helper.absolutePos(arenaRel);
            Map<ActivityHost, CustomPacketPayload> leaves = new LinkedHashMap<>();
            leaves.put(helper.<DungeonControllerBlockEntity>getBlockEntity(dungeonRel), new LeaveLobbyPayload(dungeonPos));
            leaves.put(helper.<RaidControllerBlockEntity>getBlockEntity(raidRel), new RaidLeaveLobbyPayload(raidPos));
            leaves.put(helper.<ArenaControllerBlockEntity>getBlockEntity(arenaRel), new ArenaLobbyActionPayload(arenaPos, "leave"));
            leaves.forEach((host, leave) -> {
                String n = host.activityType() + ": ";
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld",
                    "gt_lobby_leave_" + UUID.randomUUID().toString().substring(0, 8));
                helper.assertTrue(ActivityRegistry.changeId(host, id.toString()) == null, n + "test id set");
                ServerPlayer owner = helper.makeMockServerPlayerInLevel();
                ServerPlayer guest = helper.makeMockServerPlayerInLevel();
                moddedClient.accept(owner);
                moddedClient.accept(guest);
                ServerLevel home = owner.serverLevel();
                ServerLevel nether = owner.server.getLevel(Level.NETHER);
                try {
                    helper.assertTrue(host.createLobbyFor(owner), n + "the owner makes a lobby");
                    UUID lobbyId = lobbyOf(host, owner.getUUID()).lobbyId();
                    helper.assertTrue(host.joinLobby(guest, lobbyId), n + "the guest joins");
                    owner.setServerLevel(nether);
                    guest.setServerLevel(nether);

                    helper.assertTrue(LobbyScreens.open(owner, host.asBlockEntity(), true), n + "the owner's screen opens");
                    helper.assertTrue(owner.containerMenu instanceof LobbyMenuBase, n + "it is the lobby screen");
                    leaveThenClose(owner, leave);
                    helper.assertTrue(owner.containerMenu == owner.inventoryMenu, n + "the screen is closed");
                    helper.assertTrue(lobbyOf(host, owner.getUUID()) == null, n + "the owner left from another dimension");
                    Lobby left = lobbyOf(host, guest.getUUID());
                    helper.assertTrue(left != null && left.lobbyId().equals(lobbyId) && left.isOwner(guest.getUUID()),
                        n + "the guest keeps the lobby and owns it now");

                    // Someone who is in no lobby changes nothing with the same packet.
                    ArenasNetwork.dispatchServer(leave, owner);
                    helper.assertTrue(lobbyOf(host, guest.getUUID()) != null, n + "a stranger's leave touches nobody");

                    helper.assertTrue(LobbyScreens.open(guest, host.asBlockEntity(), true), n + "the guest's screen opens");
                    leaveThenClose(guest, leave);
                    helper.assertTrue(host.getLobbies().isEmpty(), n + "the last one out closes the lobby");
                } finally {
                    owner.setServerLevel(home);
                    guest.setServerLevel(home);
                    host.leaveLobby(guest.getUUID());
                    host.leaveLobby(owner.getUUID());
                    owner.server.getPlayerList().remove(guest);
                    owner.server.getPlayerList().remove(owner);
                }
            });
            helper.succeed();
        });
    }

    /** Both packets wait as server tasks, as when a client sends them together; returns when the last body has run. */
    private static void leaveThenClose(ServerPlayer player, CustomPacketPayload leave) {
        MinecraftServer server = player.server;
        AtomicBoolean done = new AtomicBoolean();
        server.tell(new TickTask(0, () -> ArenasNetwork.dispatchServer(leave, player)));
        server.tell(new TickTask(0, player::doCloseContainer));
        server.tell(new TickTask(0, () -> server.execute(() -> done.set(true))));
        server.managedBlock(done::get);
    }

    private static Lobby lobbyOf(ActivityHost host, UUID member) {
        for (Lobby lobby : host.getLobbies()) {
            if (lobby.isMember(member)) {
                return lobby;
            }
        }
        return null;
    }

    private static long invitesFor(ActivityHost host, UUID player) {
        return host.pendingInvites().stream().filter(invite -> invite.invitedUuid().equals(player)).count();
    }
}
