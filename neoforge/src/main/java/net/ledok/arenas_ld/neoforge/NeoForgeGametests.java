package net.ledok.arenas_ld.neoforge;

import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.AdvancedOpenScreenPayload;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

import java.util.Set;

/**
 * Smoke test of the platform layer on NeoForge and the shared API tests ({@code ApiGameTests}),
 * mirroring the Fabric gametests. NeoForge picks it up from the holder annotation only when
 * GameTests are enabled (the gameTestServer dev run), so it never runs in production. The template
 * is run-gametest/gameteststructures/empty.snbt.
 */
@GameTestHolder("arenas_ld")
@PrefixGameTestTemplate(false)
public final class NeoForgeGametests {
    static {
        // Runs start at once in tests; apiRunPreparation turns the countdown on for itself (own batch).
        // Only in a game test run: this class is loaded on normal servers too (the loader reads test entrypoints),
        // and there it must not switch the start countdown off (4.29.x–4.33.x shipped that bug).
        if (System.getProperty("neoforge.enabledGameTestNamespaces") != null) {
            net.ledok.arenas_ld.util.RunPreparation.secondsOverride = 0;
        }
    }

    private NeoForgeGametests() {}

    @GameTest(template = "empty")
    public static void platformLayerIsWired(GameTestHelper helper) {
        helper.assertTrue(ArenasPlatform.INSTANCE instanceof NeoForgeArenasPlatform, "NeoForge platform service resolves");
        helper.assertTrue(ArenasPlatform.INSTANCE.isModLoaded("arenas_ld"), "platform service resolves the mod");
        helper.assertTrue(!ArenasPlatform.INSTANCE.isModLoaded("fabric_api"), "no Fabric API present");
        helper.assertTrue(ArenasNetwork.c2sPayloads().size() > 50, "server-bound payloads declared");
        helper.assertTrue(!ArenasNetwork.s2cPayloads().isEmpty(), "client-bound payloads declared");
        helper.assertTrue(BuiltInRegistries.MENU.getKey(ModScreenHandlers.DUNGEON_CONTROLLER_SCREEN_HANDLER) != null,
            "extended menu types registered");
        var commands = helper.getLevel().getServer().getCommands().getDispatcher().getRoot();
        helper.assertTrue(commands.getChild("arenasld") != null, "/arenasld registered through ArenasEvents");
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void runEventLog(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runEventLog(helper);
    }

    @GameTest(template = "empty")
    public static void runDetailsClassBook(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runDetailsClassBook(helper);
    }

    @GameTest(template = "empty")
    public static void runPlayerSafety(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runPlayerSafety(helper);
    }

    @GameTest(template = "empty")
    public static void rewardCommands(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rewardCommands(helper);
    }

    @GameTest(template = "empty")
    public static void apiActivityIndex(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.activityIndex(helper);
    }

    @GameTest(template = "empty")
    public static void apiEntryGate(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.entryGate(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunModifiers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runModifiers(helper);
    }

    @GameTest(template = "empty")
    public static void apiHardcoreRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hardcoreRun(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunModifierConflicts(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runModifierConflicts(helper);
    }

    @GameTest(template = "empty")
    public static void apiUnregisteredPlayerRemoval(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.unregisteredPlayerRemoval(helper);
    }

    @GameTest(template = "empty")
    public static void apiLobbyAutoLeave(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.lobbyAutoLeave(helper);
    }

    @GameTest(template = "empty")
    public static void apiReachZoneRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.reachZoneRoom(helper);
    }

    @GameTest(template = "empty")
    public static void apiCombatLogDuel(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.combatLogDuel(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunStatsCounting(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStatsCounting(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = "empty", batch = "rental_dungeon")
    public static void apiRentalDungeonPick(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rentalDungeonPick(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = "empty", batch = "rental_required")
    public static void apiRunSettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runSettings(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = "empty", batch = "rental_builds")
    public static void apiRentalBuilds(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rentalBuilds(helper);
    }

    @GameTest(template = "empty", batch = "run_preparation", timeoutTicks = 500)
    public static void apiDungeonPreparation(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.dungeonPreparation(helper);
    }

    @GameTest(template = "empty", batch = "run_preparation", timeoutTicks = 500)
    public static void apiRunPreparation(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runPreparation(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void apiSummonSplits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.summonSplits(helper);
    }

    @GameTest(template = "empty", batch = "open_lobbies")
    public static void apiOpenLobbies(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.openLobbiesList(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void apiLobbySettingsChange(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.lobbySettingsChange(helper);
    }

    @GameTest(template = "empty", batch = "open_lobbies")
    public static void apiHubLobbyApi(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hubLobbyApi(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void apiRunStatsSave(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStatsSave(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunStates(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStates(helper);
    }

    @GameTest(template = "empty")
    public static void apiRespawnShield(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.respawnShield(helper);
    }

    @GameTest(template = "empty")
    public static void apiHardcoreOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hardcoreOut(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunBlockBreaking(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runBlockBreaking(helper);
    }

    @GameTest(template = "empty")
    public static void apiRunDetailsNewestRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runDetailsNewestRun(helper);
    }

    @GameTest(template = "empty")
    public static void apiResetCooldowns(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.resetCooldowns(helper);
    }

    @GameTest(template = "empty")
    public static void apiCopiedController(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.copiedController(helper);
    }

    @GameTest(template = "empty")
    public static void runTeams(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runTeams(helper);
    }

    @GameTest(template = "empty")
    public static void instanceCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.instanceCheck(helper);
    }

    @GameTest(template = "empty")
    public static void dungeonFileWorldChecks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonFileGameTests.worldChecks(helper);
    }

    @GameTest(template = "empty")
    public static void autoStart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AutoStartGameTests.autoStart(helper);
    }

    @GameTest(template = "empty")
    public static void dungeonFileTool(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonFileToolGameTests.fileTool(helper);
    }

    @GameTest(template = "empty")
    public static void dungeonExport(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonExportGameTests.export(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void fileDungeonRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.FileDungeonRunGameTests.fileDungeonRun(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = "empty", timeoutTicks = 400, batch = "start_button_dungeon")
    public static void startButtonRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.FileDungeonRunGameTests.startButtonRun(helper);
    }

    // 4.63.0 proximity progression; own batch: their mobs and players stay in their own test spaces.
    @GameTest(template = "empty", timeoutTicks = 900, batch = "proximity_dungeon")
    public static void proximityEncounters(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.encounters(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "proximity_dungeon")
    public static void proximityEligibility(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.eligibility(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 300, batch = "proximity_dungeon")
    public static void proximityBossMissing(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.bossMissing(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "proximity_dungeon")
    public static void proximityBlockedSpots(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.blockedSpots(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void fileRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.fileRaid(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void busyAfterRestart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.busyAfterRestart(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = "empty", timeoutTicks = 300, batch = "start_button_raid")
    public static void startButtonRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.startButtonRaid(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void legacyDoorScan(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.legacyDoorScan(helper);
    }

    @GameTest(template = "empty")
    public static void raidFileTool(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.raidFileTool(helper);
    }

    @GameTest(template = "empty")
    public static void doorGroups(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.doorGroups(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void controllerChunks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.controllerChunks(helper);
    }

    // Own batch: it waits up to 200 ticks, and a neighbor test starting meanwhile clears its space (discarding these mobs).
    @GameTest(template = "empty", timeoutTicks = 400, batch = "run_minions")
    public static void runMinions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runMinions(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 2000)
    public static void evokerMinions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.evokerMinions(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 6200, skyAccess = true)
    public static void lichMinions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.lichMinions(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminRename(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminRename(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminForget(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminForget(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminStatus(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminStatus(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminStatusUnloaded(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminStatusUnloaded(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminScreen(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminScreen(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void apiAdminTeleport(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminTeleport(helper);
    }

    @GameTest(template = "empty")
    public static void apiAdminForceEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminForceEnd(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void arenaDisconnectGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaDisconnectGrace(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void controllerBrokenMidRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.controllerBrokenMidRun(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 120)
    public static void arenaWaveTransitions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaWaveTransitions(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 120)
    public static void practiceRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.practiceRoom(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void arenaForfeit(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaForfeit(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void downedSpectators(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.downedSpectators(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runLeftovers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runLeftovers(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runLeftoversOnLoad(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runLeftoversOnLoad(helper);
    }

    // Own batch: it waits up to 260 ticks for a fresh chunk to generate, which other tests running beside it slow down.
    @GameTest(template = "empty", timeoutTicks = 400, batch = "raid_boss_chunks")
    public static void raidBossChunks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.raidBossChunks(helper, NeoForgeGametests::acceptModPayloads);
    }

    /**
     * NeoForge refuses to send a payload to a client that never registered it (it throws), and a
     * test player's connection negotiated nothing: let it take Arenas_LD's payloads and the
     * extended menu opening, as a modded client would.
     */
    // ── 4.46.0 review fixes (ReviewFixGameTests) ──

    @GameTest(template = "empty")
    public static void reviewHugeHitsStayFinite(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.hugeHitsStayFinite(helper);
    }

    @GameTest(template = "empty")
    public static void reviewRentalAbandonedFullRewards(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.rentalAbandonedFullRewards(helper);
    }

    @GameTest(template = "empty")
    public static void reviewRunSaveEventCache(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.runSaveEventCache(helper);
    }

    @GameTest(template = "empty")
    public static void perfCooldownClock(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.cooldownClock(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void perfDungeonCooldownTiming(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.dungeonCooldownTiming(helper);
    }

    @GameTest(template = "empty")
    public static void perfChunkTicketsSettled(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.chunkTicketsSettled(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void perfRaidLookupAndHud(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.raidLookupAndHud(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewPastedRoomController(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.pastedRoomController(helper);
    }

    @GameTest(template = "empty")
    public static void reviewEmptyLinearRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.emptyLinearRoom(helper);
    }

    @GameTest(template = "empty")
    public static void reviewHardcoreNeedsSelectable(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.hardcoreNeedsSelectable(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewBusyMembersBlockStart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.busyMembersBlockStart(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewRaidBusyInvites(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidBusyInvites(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewRaidLeaverLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidLeaverLeavesLobby(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewRaidRunBossSplitCodec(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidRunBossSplitCodec(helper);
    }

    @GameTest(template = "empty")
    public static void reviewBrokenControllerSaveKept(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.brokenControllerSaveKept(helper);
    }

    @GameTest(template = "empty")
    public static void reviewBrokenSaveKeepsLiveRuns(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.brokenSaveKeepsLiveRuns(helper);
    }

    @GameTest(template = "empty")
    public static void reviewRunResultFinishers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.runResultFinishers(helper);
    }

    @GameTest(template = "empty")
    public static void reviewFriendsOnlyLobbies(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.friendsOnlyLobbies(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void reviewLobbyCommandFarPosition(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.lobbyCommandFarPosition(helper);
    }

    @GameTest(template = "empty")
    public static void reviewDropsLogKeyedByTier(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.dropsLogKeyedByTier(helper);
    }

    @GameTest(template = "empty")
    public static void reviewScreenDataCodecs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.screenDataCodecs(helper);
    }

    @GameTest(template = "empty")
    public static void reviewMenusWithoutBlockEntity(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.menusWithoutBlockEntity(helper);
    }

    @GameTest(template = "empty")
    public static void pxDownedRecap(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.downedRecap(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void pxOwnRunHistory(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.ownRunHistory(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void pxTierCardData(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.tierCardData(helper);
    }

    @GameTest(template = "empty")
    public static void pxLobbyNotices(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.lobbyNotices(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void pxQueueBadge(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.queueBadge(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void pxLeaderboardPlacement(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.leaderboardPlacement(helper);
    }

    @GameTest(template = "empty")
    public static void pxRewardsLoot(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.rewardsLoot(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void pxRunBriefing(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.runBriefing(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void adminTypedSettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.typedSettings(helper);
    }

    @GameTest(template = "empty")
    public static void adminSettingsPresets(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.presets(helper);
    }

    @GameTest(template = "empty")
    public static void adminOpsReviewFixes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.adminOpsReviewFixes(helper);
    }

    @GameTest(template = "empty")
    public static void startAndQueueDiagnostics(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.StartDiagnosticsGameTests.startAndQueueReasons(helper);
    }

    @GameTest(template = "empty")
    public static void adminSeasonResetPreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.seasonResetPreview(helper);
    }

    @GameTest(template = "empty")
    public static void adminInstanceCommandsDuringRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.instanceCommandsDuringRun(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void adminActivityContentCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.activityContentCheck(helper);
    }

    @GameTest(template = "empty")
    public static void adminConfigCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.configCheck(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void adminChangeLog(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.adminChangeLog(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void adminSnapshotRestore(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.snapshotRestore(helper);
    }

    @GameTest(template = "empty")
    public static void adminRewardDryRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.rewardDryRun(helper);
    }

    @GameTest(template = "empty")
    public static void adminCopySettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.copySettings(helper);
    }

    @GameTest(template = "empty")
    public static void payoutDungeonWin(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.dungeonWinPays(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutRaidWin(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.raidWinPays(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutPracticeAndKeys(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.practiceAndKeys(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutRewardTable(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.rewardTablePays(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutContributionFloor(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.contributionFloor(helper);
    }

    @GameTest(template = "empty")
    public static void payoutRunLootCondition(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.runLootCondition(helper);
    }

    @GameTest(template = "empty")
    public static void payoutCompletionSources(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.completionSources(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutPartySize(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.partySizeAndContextSources(helper);
    }

    @GameTest(template = "empty")
    public static void payoutPartySizeLeaversAndPoolIds(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.partySizeLeaversAndPoolIds(helper);
    }

    @GameTest(template = "empty")
    public static void payoutRewardClaims(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.rewardClaims(helper);
    }

    @GameTest(template = "empty")
    public static void payoutRunLevel(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.runLevel(helper);
    }

    // ── 4.47.0 restart, disconnect and run-end coverage (RestartGameTests) ──

    @GameTest(template = "empty")
    public static void restartControllerSaveRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::controllerSaveRoundTrip);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void restartDungeonWithinGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::dungeonRestartWithinGrace);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void restartDungeonGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::dungeonGraceExpires);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void restartRaidDisconnectGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::raidDisconnectGrace);
    }

    @GameTest(template = "empty", timeoutTicks = 1600)
    public static void restartRaidHardcoreAway(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::raidHardcoreAway);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void restartRaidGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::raidGraceExpires);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void restartArenaOfflineAtRunEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::arenaOfflineAtRunEnd);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void restartArenaExitMidRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::arenaExitMidRun);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void restartArenaGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::arenaGraceExpires);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void restartPendingRestoreStore(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.withPayloads(helper, NeoForgeGametests::acceptModPayloads,
            net.ledok.arenas_ld.gametest.RestartGameTests::pendingRestoreStore);
    }

    @GameTest(template = "empty")
    public static void settingsKeyed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.keyedSettings(helper);
    }

    @GameTest(template = "empty")
    public static void lobbyCleanupSameRules(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.sameRulesEverywhere(helper, NeoForgeGametests::acceptModPayloads);
    }

    private static void acceptModPayloads(ServerPlayer player) {
        Set<ResourceLocation> channels = ChannelAttributes.getOrCreateAdHocChannels(player.connection.getConnection());
        channels.add(AdvancedOpenScreenPayload.TYPE.id());
        for (ArenasNetwork.PayloadDecl<?> payload : ArenasNetwork.s2cPayloads()) {
            channels.add(payload.type().id());
        }
    }

    @GameTest(template = "empty")
    public static void dungeonInviteDedupOnlineCapM2(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.dungeonInviteDedupOnlineCap(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void lobbyOtherInviteSurvives(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.otherInviteSurvivesLeaveAndKick(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void lobbyLeaveAsScreenCloses(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.leaveAsTheScreenCloses(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void lobbyBusyRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.busyPlayersRefused(helper, NeoForgeGametests::acceptModPayloads);
    }

    // 4.61.0 audit fixes M6, M9, M10, M12 (MediumAuditGameTests).
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void auditM12LeaveQueueKeepsParty(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.leaveQueueKeepsParty(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void auditM6RaidAbsentAfterCrash(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.raidAbsentAfterCrash(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void auditM6M10ArenaAbsentLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaAbsentLeavesLobby(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void auditM10ArenaExitLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaExitLeavesLobby(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 30_000, batch = "audit_m9_leash")
    public static void auditM9ArenaMobLeash(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaMobLeash(helper, NeoForgeGametests::acceptModPayloads);
    }

    // Health multipliers without a max-health row (HealthScalingGameTests).
    @GameTest(template = "empty")
    public static void healthScalingDungeonMobs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.dungeonMobs(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void healthScalingRaidBoss(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.raidBoss(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void healthScalingArenaMobs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.arenaMobs(helper, NeoForgeGametests::acceptModPayloads);
    }

    // Low audit fixes L1, L4, L5, L7 for dungeons (LowAuditDungeonGameTests).
    @GameTest(template = "empty")
    public static void auditL1DungeonStraySweep(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditDungeonGameTests.strayMobSweep(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = "empty", timeoutTicks = 200, batch = "audit_low_dungeon_start")
    public static void auditL4L5L7DungeonStartAfterEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditDungeonGameTests.startButtonAfterEnd(helper);
    }

    // Audit Lows L9, L10, L11, L14 (LowAuditBGameTests).
    @GameTest(template = "empty", timeoutTicks = 200)
    public static void auditL9RaidSpawnerBrokenEndsRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.raidSpawnerBrokenEndsRun(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void auditL11RaidNoDownAfterFight(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.raidNoDownAfterFight(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void auditL11ArenaNoDownAfterFight(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaNoDownAfterFight(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100, batch = "audit_l10_split")
    public static void auditL10ArenaDyingSlimeLeavesNoParts(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaDyingSlimeLeavesNoParts(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void auditL14StuckInstancesFreed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.stuckInstancesFreed(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void arenaWaitsForTheJoinHandling(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaWaitsForTheJoinHandling(helper, NeoForgeGametests::acceptModPayloads);
    }

    // Audit M11 (4.62.4): the START wait runs out. Own batch: it swaps the raid files, as startButtonRaid does.
    @GameTest(template = "empty", timeoutTicks = 200, batch = "start_wait_raid")
    public static void startWaitRunsOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.startWaitRunsOut(helper);
    }

    // 4.63.8: nobody teleports into a chunk that is still loading (HomeChunksGameTests).
    @GameTest(template = "empty", timeoutTicks = 450)
    public static void homeChunksRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.raid(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 150)
    public static void homeChunksArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.arena(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 150)
    public static void homeChunksDungeon(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.dungeon(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 450)
    public static void homeChunksRunOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.ticketsRunOut(helper);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void startWaitsForEntrance(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.startWaitsForTheEntrance(helper);
    }

    // 4.63.8: a payout that fails on the way pays nobody twice (PayoutFailureGameTests).
    @GameTest(template = "empty")
    public static void payoutFailureDungeon(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.dungeonWin(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutFailureRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.roomReward(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutFailureRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.raidWin(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void payoutFailureArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.arenaEnd(helper, NeoForgeGametests::acceptModPayloads);
    }

    // 4.63.8: ways home, dead members at the start, ends of arenas and raids (RunEndGameTests).
    @GameTest(template = "empty")
    public static void runEndHomeSaved(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.homeIsSaved(helper);
    }

    @GameTest(template = "empty")
    public static void runEndOneStuck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.oneStuckPlayer(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runEndHomeGone(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.homeDimensionGone(helper);
    }

    @GameTest(template = "empty")
    public static void runEndDeadMember(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.deadMember(helper);
    }

    @GameTest(template = "empty")
    public static void runEndArenaRecords(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.arenaRecords(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runEndArenaRevive(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.arenaRevive(helper);
    }

    @GameTest(template = "empty")
    public static void runEndRaidDowned(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.raidDowned(helper, NeoForgeGametests::acceptModPayloads);
    }

    // 4.63.8: lobbies with offline members, the dungeon queue, two guards (LobbyOfflineGameTests).
    @GameTest(template = "empty")
    public static void lobbyOfflineOwner(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.offlineOwner(helper);
    }

    @GameTest(template = "empty")
    public static void lobbyLeaveDungeonQueue(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.leaveDungeonQueue(helper);
    }

    @GameTest(template = "empty")
    public static void settingsScreenValues(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.screenValuesAllowed(helper);
    }

    @GameTest(template = "empty")
    public static void configNullEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.configNullEntries(helper);
    }

    // 4.63.8: coming back to an arena, and the pay of a hardcore arena (ArenaReturnGameTests).
    @GameTest(template = "empty")
    public static void arenaReturnBetweenWaves(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.betweenWaves(helper);
    }

    @GameTest(template = "empty")
    public static void arenaReturnLeftWhileDown(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.leftWhileDown(helper);
    }

    @GameTest(template = "empty")
    public static void arenaReturnWholePartyAway(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.wholePartyAway(helper);
    }

    @GameTest(template = "empty")
    public static void arenaReturnLastOneStanding(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.lastOneStanding(helper);
    }

    @GameTest(template = "empty")
    public static void arenaReturnAfterRestart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.afterRestart(helper);
    }

    @GameTest(template = "empty")
    public static void arenaHardcorePaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.hardcorePaid(helper);
    }

    @GameTest(template = "empty")
    public static void promptProviderFails(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.failingPromptProvider(helper);
    }

    // 4.62.3: Prisms_LD's rescue module in runs (RescueHookGameTests).
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void rescueHookRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.raid(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void rescueHookStandsUpAtTheEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.standsUpAtTheEnd(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void rescueHookArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.arena(helper, NeoForgeGametests::acceptModPayloads);
    }

    // Audit Lows L17, L19 (LowAuditSaveGameTests).
    @GameTest(template = "empty")
    public static void auditL17SaveInvokers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditSaveGameTests.saveInvokers(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void auditL19BossImmuneBlocks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditSaveGameTests.bossImmuneBlocks(helper);
    }

    @GameTest(template = "empty")
    public static void adminInstanceSync(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.instanceSync(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runIndexArenaLookups(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunIndexGameTests.arenaLookups(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void runIndexPastedCopyNeverRoutes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunIndexGameTests.pastedCopyNeverRoutes(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupBuilderPermissions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.builderPermissions(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupRemoteRoomEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.remoteRoomEdits(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupCopyPasteUndo(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.copyPasteUndo(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupUnloadedChunksRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.unloadedChunksRefused(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupSpawnerApplyKeepsToolPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.spawnerApplyKeepsToolPositions(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupSnapshotsOnlyToWatchers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.snapshotsOnlyToWatchers(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupToolFeedbackNamesRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.toolFeedbackNamesRoom(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupToolGateAndFarSources(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.toolGateAndFarSources(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupInstanceOverview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.instanceOverview(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupOverviewGoAndBack(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewGoAndBack(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupOverviewTwoViewers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewTwoViewers(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupOverviewPayloadRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewPayloadRoundTrip(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 2000000, batch = "edit_tickets")
    public static void roomSetupOverviewEditTickets(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewEditTickets(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupOverviewProblemsAndGuards(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewProblemsAndGuards(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void roomSetupOverviewReviewFixes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewReviewFixes(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteOtherLayoutPaste(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.otherLayoutPaste(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteSameLayoutPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.sameLayoutPositions(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteSpawnerPasteKeepsPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.spawnerPasteKeepsPositions(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteChangedSincePreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.changedSincePreview(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteUndoDepth(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.undoDepth(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteLivePasteAllowed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.livePasteAllowed(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteNonOpRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.nonOpRefused(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteLogoutClears(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.logoutClears(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void setupPasteAdminLogEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.adminLogEntries(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteWrongTargetsAndRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.wrongTargetsAndRoundTrip(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteUndoKeepsLaterEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.undoKeepsLaterEdits(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void setupPasteKeepsUnsanitizedTargetValues(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.pasteKeepsUnsanitizedTargetValues(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditObjectiveOnlyTickedFields(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.objectiveOnlyTickedFields(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditReplaceMobUndoKeepsHandEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.replaceMobUndoKeepsHandEdits(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditScaleCountsAndWaves(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.scaleCountsAndWaves(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditChangedSincePreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.changedSincePreview(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditClipboardOps(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.clipboardOps(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditNonOpRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.nonOpRefused(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditLiveRoomAllowed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.liveRoomAllowed(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void bulkEditAdminLogEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.adminLogEntries(helper, NeoForgeGametests::acceptModPayloads);
    }

    @GameTest(template = "empty")
    public static void bulkEditLargeInstanceAndRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.largeInstanceAndRoundTrip(helper, NeoForgeGametests::acceptModPayloads);
    }
}
