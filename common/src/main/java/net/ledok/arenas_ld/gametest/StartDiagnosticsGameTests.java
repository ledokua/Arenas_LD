package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.activity.ActivityAdmin;
import net.ledok.arenas_ld.activity.StartDiagnostics;
import net.ledok.arenas_ld.activity.StartDiagnostics.Slot;
import net.ledok.arenas_ld.activity.StartDiagnostics.Wait;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyStatus;
import net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Start and queue diagnostics (4.47.0): a refused start is remembered with its reason, the queue's
 * wait reason follows the instances, and the status read works. Shared by the Fabric and NeoForge holders.
 */
public final class StartDiagnosticsGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);

    private StartDiagnosticsGameTests() {
    }

    private static boolean hasKey(Component component, String key) {
        return component != null && component.getContents() instanceof TranslatableContents t && t.getKey().equals(key);
    }

    public static void startAndQueueReasons(GameTestHelper helper) {
        // The reason picked from the instances: a free one beats everything, then cooldown, then held.
        helper.assertTrue(StartDiagnostics.waitReason(List.of()) == Wait.NO_INSTANCES, "no instances");
        helper.assertTrue(StartDiagnostics.waitReason(List.of(Slot.REMOVING)) == Wait.NO_INSTANCES, "only removals");
        helper.assertTrue(StartDiagnostics.waitReason(List.of(Slot.RUNNING, Slot.RUNNING)) == Wait.ALL_RUNNING, "all running");
        helper.assertTrue(StartDiagnostics.waitReason(List.of(Slot.RUNNING, Slot.COOLDOWN, Slot.HELD)) == Wait.COOLDOWN, "cooldown");
        helper.assertTrue(StartDiagnostics.waitReason(List.of(Slot.HELD, Slot.RUNNING)) == Wait.HELD, "held");
        helper.assertTrue(StartDiagnostics.waitReason(List.of(Slot.COOLDOWN, Slot.FREE)) == Wait.FRONT_TURN, "free");

        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = dungeon.activityId();
            helper.assertTrue(id != null, "controller has an id");

            // No boss spawner at the instance: the start is refused with a reason, not quietly.
            BlockPos nowhere = helper.absolutePos(new BlockPos(4, 1, 4));
            helper.assertTrue(DungeonRunLifecycle.startRun(helper.getLevel(), dungeon, nowhere, List.of(),
                DifficultyTier.NORMAL, false, "gt", List.of(), null) == null, "no run without a spawner");
            helper.assertTrue(hasKey(StartDiagnostics.snapshot(server, id).lastRefusal(),
                "message.arenas_ld.start.refused.spawner_missing"), "spawner_missing kept");

            // The queue: the first reason is remembered, a change is followed, an empty queue clears it.
            UUID member = UUID.randomUUID(); // offline: the chat reaches nobody
            Lobby lobby = new Lobby(UUID.randomUUID(), member, "gt", Set.of(member), Map.of(member, "gt"), Set.of(member),
                DifficultyTier.NORMAL, false, LobbyVisibility.PUBLIC, LobbyStatus.READY, 0L);
            StartDiagnostics.queueTick(dungeon, helper.getLevel(), List.of(lobby), List.of(Slot.RUNNING));
            helper.assertTrue(StartDiagnostics.snapshot(server, id).queueWait() == Wait.ALL_RUNNING, "first reason kept");
            StartDiagnostics.queueTick(dungeon, helper.getLevel(), List.of(lobby), List.of(Slot.COOLDOWN));
            helper.assertTrue(StartDiagnostics.snapshot(server, id).queueWait() == Wait.COOLDOWN, "reason follows");
            StartDiagnostics.queueTick(dungeon, helper.getLevel(), List.of(), List.of(Slot.COOLDOWN));
            helper.assertTrue(StartDiagnostics.snapshot(server, id).queueWait() == null, "empty queue clears");

            // The status read the command renders.
            helper.assertTrue(ActivityAdmin.status(server, id).isPresent(), "status of a loaded controller");
            helper.succeed();
        });
    }
}
