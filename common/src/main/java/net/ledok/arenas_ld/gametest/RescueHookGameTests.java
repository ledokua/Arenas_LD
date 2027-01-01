package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.arena.run.ArenaRun;
import net.ledok.arenas_ld.arena.run.ArenaRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.util.LivingEntityHooks;
import net.ledok.arenas_ld.util.RescueCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Prisms_LD's rescue module in runs ({@link RescueCompat}), with a stand-in for the module. */
public final class RescueHookGameTests {
    private RescueHookGameTests() {
    }

    /** Puts players on the ground while {@link #helped}; everything happens inside one callback, so other tests never see it. */
    private static final class StandIn implements RescueCompat.Rescue {
        final Set<UUID> down = new HashSet<>();
        boolean helped = true;
        int asked;
        @Nullable DamageSource source;

        @Override
        public boolean goDown(ServerPlayer player, @Nullable DamageSource source) {
            asked++;
            this.source = source;
            if (!helped) return false;
            player.setHealth(1.0F);
            return down.add(player.getUUID());
        }

        @Override
        public void standUp(ServerPlayer player) {
            if (down.remove(player.getUUID())) player.setHealth(player.getMaxHealth());
        }

        @Override
        public boolean isDown(ServerPlayer player) {
            return down.contains(player.getUUID());
        }

        /** Their time on the ground is over: the module lets go of them and sets their health to 0. */
        void die(ServerPlayer player) {
            down.remove(player.getUUID());
            helped = false;
            player.setHealth(0.0F);
        }
    }

    /** What Prisms_LD's effects are told about this player; other tests' runs may go on meanwhile. */
    static java.util.function.BiConsumer<ServerPlayer, String> listener(ServerPlayer player, List<String> told) {
        return (p, what) -> {
            if (p == player) told.add(what);
        };
    }

    /** A raider on the ground costs the raid nothing; when their time is over they are out until a win, for no time. */
    public static void raid(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            StandIn rescue = new StandIn();
            RescueCompat.Rescue before = RescueCompat.replaceForTest(rescue);
            List<String> told = new ArrayList<>();
            var effectsBefore = RescueCompat.replaceEffectsForTest(listener(player, told));
            RaidRun run = null;
            try {
                run = LowAuditBGameTests.startRaid(helper, controller, spawnerRel, player, "gt_rescue_raid_");
                int timer = run.timerTicks();
                DamageSource source = player.damageSources().lava();
                helper.assertTrue(LivingEntityHooks.handlePlayerLethal(player, source), "the lethal hit is taken");
                helper.assertTrue(rescue.source == source, "the module gets the hit");
                helper.assertFalse(LowAuditBGameTests.spectator(player), "on the ground, not a spectator");
                helper.assertFalse(run.downedPlayers().containsKey(uuid), "not downed for the raid");
                helper.assertTrue(run.participants().get(uuid).status() == ParticipantStatus.ACTIVE
                    && run.participants().get(uuid).deaths() == 0, "no death counted: " + run.participants().get(uuid));
                helper.assertTrue(run.timerTicks() == timer, "no time penalty");
                helper.assertTrue(told.isEmpty(), "on the ground is no death for the effects: " + told);

                rescue.die(player);
                helper.assertTrue(told.equals(List.of("death")), "the effects hear of the death, once: " + told);
                helper.assertTrue(LowAuditBGameTests.spectator(player) && run.downedPlayers().containsKey(uuid)
                    && run.downedPlayers().get(uuid).isOut(), "their time is over: out, no respawn: " + run.downedPlayers().get(uuid));
                helper.assertTrue(!run.hardcoreEnabled() && run.oneLife(), "one life without hardcore");
                helper.assertTrue(run.timerTicks() == timer, "a death takes no time off either");
                String hardcore = net.ledok.arenas_ld.rewards.RunModifierCatalog.HARDCORE;
                helper.assertTrue(!net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("raid").containsKey(hardcore)
                    && !net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("dungeon").containsKey(hardcore)
                    && net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("arena").containsKey(hardcore),
                    "hardcore is a choice in arenas only");
                RescueCompat.replaceForTest(before);
                helper.assertTrue(!run.oneLife() && net.ledok.arenas_ld.rewards.RunModifierCatalog.selectable("raid")
                    .containsKey(hardcore), "without the module: respawns and the hardcore choice, as before");
                RescueCompat.replaceForTest(rescue);
                helper.assertTrue(run.participants().get(uuid).deaths() == 1, "one death: " + run.participants().get(uuid));
                helper.assertTrue(rescue.asked == 2, "asked for the hit and for the end: " + rescue.asked);
            } finally {
                if (run != null) RaidRunLifecycle.forceEnd(server, controller, run);
                RescueCompat.replaceEffectsForTest(effectsBefore);
                RescueCompat.replaceForTest(before);
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /** The end of a raid, and going home, stand a player up; after the fight the module isn't asked any more. */
    public static void standsUpAtTheEnd(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RaidControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            StandIn rescue = new StandIn();
            RescueCompat.Rescue before = RescueCompat.replaceForTest(rescue);
            int[] refills = new int[1];
            var refillBefore = RescueCompat.replaceRefillForTest(p -> refills[0]++);
            List<String> told = new ArrayList<>();
            var effectsBefore = RescueCompat.replaceEffectsForTest(listener(player, told));
            RaidRun run = null;
            try {
                run = LowAuditBGameTests.startRaid(helper, controller, spawnerRel, player, "gt_rescue_end_");
                LivingEntityHooks.handlePlayerLethal(player, null);
                helper.assertTrue(rescue.isDown(player), "on the ground");
                RaidRunLifecycle.forceEnd(server, controller, run);
                helper.assertFalse(rescue.isDown(player), "the fight is over: standing");
                int asked = rescue.asked;
                LivingEntityHooks.handlePlayerLethal(player, null);
                helper.assertTrue(rescue.asked == asked, "not asked after the fight");
                helper.assertTrue(told.isEmpty(), "a lethal hit after the fight is no death for the effects: " + told);

                rescue.down.add(player.getUUID()); // e.g. logged in on the ground, with the way home still open
                helper.assertTrue(refills[0] == 0, "no relic charges back before the way home: " + refills[0]);
                RaidRunLifecycle.forceEnd(server, controller, run);
                helper.assertFalse(rescue.isDown(player), "at home nobody lies on the ground");
                helper.assertTrue(refills[0] == 1, "relic charges back at home: " + refills[0]);
                helper.assertTrue(told.equals(List.of("run_over")), "the effects hear of the end at home: " + told);
            } finally {
                RescueCompat.replaceEffectsForTest(effectsBefore);
                RescueCompat.replaceRefillForTest(refillBefore);
                if (run != null) RaidRunLifecycle.forceEnd(server, controller, run);
                RescueCompat.replaceForTest(before);
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /** In an arena too; the party's last one down for good is a wipe only then. */
    public static void arena(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos controllerRel = new BlockPos(1, 1, 1);
        BlockPos spawnerRel = new BlockPos(5, 1, 5);
        helper.setBlock(controllerRel, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(spawnerRel, BlockRegistry.ARENA_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ArenaControllerBlockEntity controller = helper.getBlockEntity(controllerRel);
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            moddedClient.accept(player);
            UUID uuid = player.getUUID();
            StandIn rescue = new StandIn();
            RescueCompat.Rescue before = RescueCompat.replaceForTest(rescue);
            List<String> told = new ArrayList<>();
            var effectsBefore = RescueCompat.replaceEffectsForTest(listener(player, told));
            ArenaRun run = null;
            try {
                run = LowAuditBGameTests.startArena(helper, controller, spawnerRel, player, "gt_rescue_arena_");
                helper.assertTrue(LivingEntityHooks.handlePlayerLethal(player, null), "the lethal hit is taken");
                helper.assertTrue(run.activeParticipantUuids().contains(uuid) && !run.downedPlayers().containsKey(uuid),
                    "on the ground, still in the wave: " + run.participants().get(uuid));
                rescue.die(player);
                helper.assertTrue(run.activeParticipantUuids().isEmpty() && run.downedPlayers().containsKey(uuid),
                    "their time is over: downed as ever, " + run.participants().get(uuid));
                helper.assertTrue(told.equals(List.of("death")), "the effects hear of the death, once: " + told);
            } finally {
                RescueCompat.replaceEffectsForTest(effectsBefore);
                if (run != null) ArenaRunLifecycle.forceEnd(helper.getLevel(), controller, run);
                RescueCompat.replaceForTest(before);
                helper.getLevel().getServer().getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }
}
