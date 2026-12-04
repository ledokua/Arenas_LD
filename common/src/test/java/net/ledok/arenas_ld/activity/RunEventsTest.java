package net.ledok.arenas_ld.activity;

import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What run listeners receive, from a stub controller (no world needed). */
class RunEventsTest {

    private record StubHost(ArenasApi.ActivityType activityType, ResourceLocation activityId) implements ActivityHost {
        @Override public boolean loadedWithoutId() { return false; }
        @Override public void storeActivityId(ResourceLocation id) { }
        @Override public String activityName() { return ""; }
        @Override public void setActivityName(String name) { }
        @Override public void clearCopiedState(ActivityHost original) { }
        @Override public int leaderboardEntryCount() { return 0; }
        @Override public int clearLeaderboards() { return 0; }
        @Override public List<DifficultyTier> enabledTiers() { return List.of(); }
        @Override public LiveStatus liveStatus() { return new LiveStatus(List.of(), List.of(), 0, 0, 0); }
        @Override public int forceEnd(ArenasApi.InstanceRef instance) { return 0; }
        @Override public void syncViewers() { }
        @Override public java.util.List<net.ledok.arenas_ld.dungeon.lobby.Lobby> getLobbies() { return java.util.List.of(); }
        @Override public int getMaxPartySize() { return 1; }
        @Override public boolean leaveLobby(java.util.UUID player) { return false; }
        @Override public int resetCooldowns(ArenasApi.InstanceRef instance) { return 0; }
        @Override public List<String> rewardLootTables(DifficultyTier tier) { return List.of(); }
        @Override public boolean joinLobby(net.minecraft.server.level.ServerPlayer player, java.util.UUID lobbyId) { return false; }
        @Override public boolean requestJoin(net.minecraft.server.level.ServerPlayer player, java.util.UUID lobbyId) { return false; }
        @Override public boolean createLobbyFor(net.minecraft.server.level.ServerPlayer player) { return false; }
        @Override public net.minecraft.network.chat.Component applyLobbySettings(net.minecraft.server.level.ServerPlayer player,
                DifficultyTier tier, java.util.Set<String> modifiers, net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility visibility, int maxSize) { return null; }
    }

    @Test
    void listenersGetTheRunResult() {
        List<ArenasApi.RunResult> seen = new ArrayList<>();
        RunEvents.addListener(seen::add);
        RunEvents.addListener(result -> { throw new IllegalStateException("a broken listener is skipped"); });
        UUID player = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
        ResourceLocation crypt = ResourceLocation.fromNamespaceAndPath("arenas_ld", "crypt");
        ResourceLocation pit = ResourceLocation.fromNamespaceAndPath("arenas_ld", "pit");

        // fire() takes the run's participants since 4.46.0 (finishers = those not REMOVED).
        java.util.Map<UUID, net.ledok.arenas_ld.dungeon.run.RunParticipant> party = java.util.Map.of(player,
            new net.ledok.arenas_ld.dungeon.run.RunParticipant(player, "Alice",
                net.ledok.arenas_ld.dungeon.run.RunParticipant.ParticipantStatus.ACTIVE, 0L));
        RunEvents.fire(new StubHost(ArenasApi.ActivityType.DUNGEON, crypt), DifficultyTier.HARD, ArenasApi.Outcome.WIN, 100, 1300, 0, party);
        RunEvents.fire(new StubHost(ArenasApi.ActivityType.ARENA, pit), null, ArenasApi.Outcome.LOSS, 50, 40, 7, party);
        RunEvents.fire(new StubHost(ArenasApi.ActivityType.RAID, crypt), DifficultyTier.EASY, ArenasApi.Outcome.FORCED, 0, 20, 0, java.util.Map.of());

        assertEquals(new ArenasApi.RunResult(crypt, ArenasApi.ActivityType.DUNGEON, "hard", ArenasApi.Outcome.WIN, 1200, 0,
            List.of(player)), seen.get(0));
        ArenasApi.RunResult arena = seen.get(1);
        assertNull(arena.difficulty());
        assertEquals(ArenasApi.Outcome.LOSS, arena.outcome());
        assertEquals(0, arena.durationTicks(), "a clock running backwards never reports a negative duration");
        assertEquals(7, arena.wave());
        assertEquals(ArenasApi.Outcome.FORCED, seen.get(2).outcome(), "a run ended by staff is reported as forced");
    }
}
