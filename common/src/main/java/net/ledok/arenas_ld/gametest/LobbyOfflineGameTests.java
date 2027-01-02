package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityHost;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.SettingsCommands;
import net.ledok.arenas_ld.activity.SettingsPreset;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.RunPrompts;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Audit 2027-01-02: lobbies whose members go offline (M1, L1), leaving the queue (L2), and two guards (M11, M12). */
public final class LobbyOfflineGameTests {
    private LobbyOfflineGameTests() {
    }

    /** Owner and one member offline past the timeout: both go at once, and the one who is online owns the lobby. */
    public static void offlineOwner(GameTestHelper helper) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(new BlockPos(3, 1, 1), BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(new BlockPos(5, 1, 1), BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(new BlockPos(1, 1, 1));
            RaidControllerBlockEntity raid = helper.getBlockEntity(new BlockPos(3, 1, 1));
            ArenaControllerBlockEntity arena = helper.getBlockEntity(new BlockPos(5, 1, 1));
            for (ActivityHost host : List.of(dungeon, raid, arena)) {
                ActivityRegistry.changeId(host, "arenas_ld:gt_offline_" + UUID.randomUUID().toString().substring(0, 8));
                List<ServerPlayer> made = new ArrayList<>();
                try {
                    for (int i = 0; i < 4; i++) {
                        made.add(helper.makeMockServerPlayerInLevel());
                    }
                    ServerPlayer owner = made.get(0);
                    boolean created = host == dungeon ? dungeon.createLobby(owner).isPresent() && dungeon.setLobbyVisibility(owner, LobbyVisibility.PUBLIC)
                        : host == raid ? raid.createLobby(owner) && raid.setVisibility(owner, LobbyVisibility.PUBLIC)
                        : arena.createLobby(owner) && arena.setVisibility(owner, LobbyVisibility.PUBLIC);
                    helper.assertTrue(created, "a public lobby");
                    UUID lobby = lobby(host, owner).lobbyId();
                    for (ServerPlayer member : made.subList(1, 4)) {
                        helper.assertTrue(host == dungeon ? dungeon.joinLobby(member, lobby) : host == raid
                            ? raid.joinLobby(member, lobby) : arena.joinLobby(member, lobby), "joined");
                    }
                    for (ServerPlayer gone : made.subList(0, 2)) {
                        level.getServer().getPlayerList().remove(gone);
                    }
                    set(host, "lobbyOfflineTimeoutTicks", 0);
                    tick(host, level);
                    Lobby now = lobby(host, made.get(2));
                    String what = host.getClass().getSimpleName() + ": ";
                    helper.assertTrue(Set.copyOf(now.members()).equals(Set.of(made.get(2).getUUID(), made.get(3).getUUID())),
                        what + "both offline members are out: " + now.members());
                    helper.assertTrue(!now.isOwner(owner.getUUID()) && now.isMember(now.ownerUuid()), what + "an online owner");

                    // The next owner leaves while the last but one is offline: the lobby goes to who is there.
                    set(host, "lobbyOfflineTimeoutTicks", 6000);
                    ServerPlayer second = made.get(2).getUUID().equals(now.ownerUuid()) ? made.get(2) : made.get(3);
                    ServerPlayer third = second == made.get(2) ? made.get(3) : made.get(2);
                    ServerPlayer fourth = helper.makeMockServerPlayerInLevel();
                    made.add(fourth);
                    helper.assertTrue(host == dungeon ? dungeon.joinLobby(fourth, lobby) : host == raid
                        ? raid.joinLobby(fourth, lobby) : arena.joinLobby(fourth, lobby), "joined late");
                    level.getServer().getPlayerList().remove(third);
                    host.leaveLobby(second.getUUID());
                    helper.assertTrue(lobby(host, fourth).isOwner(fourth.getUUID()), what + "the online member owns it");
                    host.leaveLobby(fourth.getUUID());
                    host.leaveLobby(third.getUUID());
                } finally {
                    made.forEach(level.getServer().getPlayerList()::remove);
                }
            }
            helper.succeed();
        });
    }

    /** L2: a queued dungeon party that is no longer ready leaves the queue. */
    public static void leaveDungeonQueue(GameTestHelper helper) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos dbsRel = new BlockPos(1, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(dbsRel, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ActivityRegistry.changeId(controller, "arenas_ld:gt_queue_" + UUID.randomUUID().toString().substring(0, 8));
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            try {
                helper.assertTrue(controller.createLobby(player).isPresent() && controller.toggleReady(player), "a ready lobby");
                controller.startRun(player); // no instance: it waits
                List<?> queue = (List<?>) get(controller, "queuedLobbyIds");
                helper.assertTrue(queue.size() == 1, "queued: " + queue);
                controller.toggleReady(player);
                helper.assertTrue(queue.isEmpty() && !lobby(controller, player).allReady(), "not ready, not queued: " + queue);
                controller.leaveLobby(player);
            } finally {
                level.getServer().getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /** M11: a restore takes what the admin screen can save (a multiplier of 0, a raid without a time limit); typed it stays refused. */
    public static void screenValuesAllowed(GameTestHelper helper) {
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity raid = helper.getBlockEntity(new BlockPos(1, 1, 1));
            String id = "arenas_ld:gt_zero_" + UUID.randomUUID().toString().substring(0, 8);
            helper.assertTrue(ActivityRegistry.changeId(raid, id) == null, "test id set");
            var preset = com.google.gson.JsonParser.parseString(
                "{'type': 'raid', 'tiers': {'hard': {'damage_multiplier': 0, 'time_seconds': 0}}}").getAsJsonObject();
            helper.assertTrue(SettingsPreset.plan(server, raid, preset, "gt").problems().size() == 2, "an import refuses both");
            var applied = SettingsCommands.restoring(() -> SettingsPreset.apply(server,
                SettingsPreset.plan(server, raid, preset, "gt"), "gt", "restore"));
            var hard = raid.getTierConfig(net.ledok.arenas_ld.dungeon.run.DifficultyTier.HARD);
            helper.assertTrue(applied.refusal() == null && hard.damageMultiplier() == 0 && hard.raidTimeSeconds() == 0,
                "a restore takes them: " + applied + " " + hard);
            helper.succeed();
        });
    }

    /** M12: a prompt provider that fails counts as none, and stops nothing. */
    public static void failingPromptProvider(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        var old = RunPrompts.provider;
        try {
            RunPrompts.provider = new ArenasApi.PromptProvider() {
                @Override
                public boolean isSupported(ServerPlayer p) {
                    throw new AbstractMethodError("game test");
                }

                @Override
                public boolean show(ServerPlayer p, ArenasApi.Prompt prompt) {
                    throw new IllegalStateException("game test");
                }

                @Override
                public void hide(ServerPlayer p, ResourceLocation id) {
                    throw new AbstractMethodError("game test");
                }
            };
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_prompt");
            RunPrompts.hide(player, id);
            helper.assertFalse(RunPrompts.supported(player), "a provider that throws can't show prompts");
            helper.assertFalse(RunPrompts.show(player, ArenasApi.Prompt.of(id, Component.literal("START"))), "so the chat line is used");
        } finally {
            RunPrompts.provider = old;
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    private static Lobby lobby(ActivityHost host, ServerPlayer member) {
        return ((List<?>) get(host, "lobbies")).stream().map(Lobby.class::cast).filter(l -> l.isMember(member.getUUID()))
            .findFirst().orElseThrow(() -> new IllegalStateException("no lobby in " + host.getClass().getSimpleName()));
    }

    private static void tick(ActivityHost host, ServerLevel level) {
        try {
            if (host instanceof DungeonControllerBlockEntity) {
                var method = host.getClass().getDeclaredMethod("tickLobbyTimeouts", ServerLevel.class, long.class);
                method.setAccessible(true); // the controllers' own tick calls these
                method.invoke(host, level, level.getGameTime());
            } else {
                var method = host.getClass().getDeclaredMethod("tickLobbies", ServerLevel.class);
                method.setAccessible(true);
                method.invoke(host, level);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(String.valueOf(e.getCause()), e);
        }
    }

    private static Object get(Object target, String name) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }

    private static void set(Object target, String name, int value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.setInt(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(name, e);
        }
    }

    /** L27: {@code ["a", ]} in the config is read as a list with a null, which threw where the list is used. */
    public static void configNullEntries(GameTestHelper helper) {
        var config = new net.ledok.arenas_ld.config.ArenasLdConfig();
        config.run_blocked_use_blocks = new java.util.ArrayList<>(java.util.Arrays.asList("minecraft:chest", null));
        config.reward_events = new java.util.ArrayList<>(java.util.Arrays.asList(
            (net.ledok.arenas_ld.config.ArenasLdConfig.RewardEvent) null));
        config.activity_modifiers.put("arenas_ld:test", new java.util.ArrayList<>(java.util.Arrays.asList(null, "double")));
        config.activity_modifiers.put("arenas_ld:none", null);
        try {
            var sanitize = config.getClass().getDeclaredMethod("sanitize");
            sanitize.setAccessible(true);
            sanitize.invoke(config);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("sanitize: " + e.getCause(), e);
        }
        helper.assertTrue(config.run_blocked_use_blocks.equals(java.util.List.of("minecraft:chest"))
            && config.reward_events.isEmpty() && !config.activity_modifiers.containsKey("arenas_ld:none")
            && config.activity_modifiers.get("arenas_ld:test").equals(java.util.List.of("double")), "only the empty entries are gone: "
            + config.run_blocked_use_blocks + config.reward_events + config.activity_modifiers);
        helper.succeed();
    }
}
