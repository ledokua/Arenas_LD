package net.ledok.arenas_ld.gametest;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.platform.ArenasPlatform;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Gametest entry point: the platform layer smoke test and the public API ({@code ApiGameTests}). */
public final class ArenasLdGametests implements FabricGameTest {
    static {
        // Runs start at once in tests; apiRunPreparation turns the countdown on for itself (own batch).
        // Only in a game test run: this class is loaded on normal servers too (the loader reads test entrypoints),
        // and there it must not switch the start countdown off (4.29.x–4.33.x shipped that bug).
        if (System.getProperty("fabric-api.gametest") != null) {
            net.ledok.arenas_ld.util.RunPreparation.secondsOverride = 0;
        }
    }

    /**
     * {@code -Darenas_ld.gametest.skipSlow=true} (the CI run: {@code -PgametestSkipSlow=true}) passes the long boss
     * minion tests at once: the evoker one alone waits up to 1700 ticks and holds up the whole default batch.
     */
    private static final boolean SKIP_SLOW = Boolean.getBoolean("arenas_ld.gametest.skipSlow");


    /** The loader platform layer is wired in a real server: service, packets, menus, commands. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void platformLayerIsWired(GameTestHelper helper) {
        helper.assertTrue(ArenasPlatform.INSTANCE.isModLoaded("arenas_ld"), "platform service resolves the mod");
        helper.assertTrue(ArenasPlatform.INSTANCE.configDir() != null, "platform service has a config dir");
        helper.assertTrue(ArenasNetwork.c2sPayloads().size() > 50, "server-bound payloads declared");
        helper.assertTrue(!ArenasNetwork.s2cPayloads().isEmpty(), "client-bound payloads declared");
        helper.assertTrue(BuiltInRegistries.MENU.getKey(ModScreenHandlers.DUNGEON_CONTROLLER_SCREEN_HANDLER) != null,
            "extended menu types registered");
        var commands = helper.getLevel().getServer().getCommands().getDispatcher().getRoot();
        helper.assertTrue(commands.getChild("arenasld") != null, "/arenasld registered through ArenasEvents");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEventLog(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runEventLog(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runDetailsClassBook(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runDetailsClassBook(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runPlayerSafety(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runPlayerSafety(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void rewardCommands(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rewardCommands(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiActivityIndex(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.activityIndex(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiEntryGate(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.entryGate(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunModifiers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runModifiers(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiHardcoreRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hardcoreRun(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunModifierConflicts(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runModifierConflicts(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiUnregisteredPlayerRemoval(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.unregisteredPlayerRemoval(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiLobbyAutoLeave(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.lobbyAutoLeave(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiReachZoneRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.reachZoneRoom(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiCombatLogDuel(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.combatLogDuel(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunStatsCounting(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStatsCounting(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = EMPTY_STRUCTURE, batch = "rental_dungeon")
    public void apiRentalDungeonPick(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rentalDungeonPick(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = EMPTY_STRUCTURE, batch = "rental_required")
    public void apiRunSettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runSettings(helper);
    }

    // Own batch: the rental tests swap the one global rental provider.
    @GameTest(template = EMPTY_STRUCTURE, batch = "rental_builds")
    public void apiRentalBuilds(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.rentalBuilds(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "run_preparation", timeoutTicks = 500)
    public void apiDungeonPreparation(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.dungeonPreparation(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "run_preparation", timeoutTicks = 500)
    public void apiRunPreparation(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runPreparation(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiSummonSplits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.summonSplits(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "open_lobbies")
    public void apiOpenLobbies(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.openLobbiesList(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiLobbySettingsChange(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.lobbySettingsChange(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "open_lobbies")
    public void apiHubLobbyApi(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hubLobbyApi(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunStatsSave(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStatsSave(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunStates(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runStates(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRespawnShield(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.respawnShield(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiHardcoreOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.hardcoreOut(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunBlockBreaking(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runBlockBreaking(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiRunDetailsNewestRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runDetailsNewestRun(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiResetCooldowns(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.resetCooldowns(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiCopiedController(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.copiedController(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runTeams(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runTeams(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void instanceCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.instanceCheck(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dungeonFileWorldChecks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonFileGameTests.worldChecks(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void autoStart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AutoStartGameTests.autoStart(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dungeonFileTool(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonFileToolGameTests.fileTool(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dungeonExport(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.DungeonExportGameTests.export(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void fileDungeonRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.FileDungeonRunGameTests.fileDungeonRun(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400, batch = "start_button_dungeon")
    public void startButtonRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.FileDungeonRunGameTests.startButtonRun(helper);
    }

    // 4.63.0 proximity progression; own batch: their mobs and players stay in their own test spaces.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900, batch = "proximity_dungeon")
    public void proximityEncounters(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.encounters(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300, batch = "proximity_dungeon")
    public void proximityEligibility(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.eligibility(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300, batch = "proximity_dungeon")
    public void proximityBossMissing(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.bossMissing(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400, batch = "proximity_dungeon")
    public void proximityBlockedSpots(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ProximityDungeonGameTests.blockedSpots(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void fileRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.fileRaid(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void busyAfterRestart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.busyAfterRestart(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300, batch = "start_button_raid")
    public void startButtonRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.startButtonRaid(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void legacyDoorScan(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.legacyDoorScan(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void raidFileTool(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.raidFileTool(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void doorGroups(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.doorGroups(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1200)
    public void controllerChunks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.controllerChunks(helper);
    }

    // Own batch: it waits up to 200 ticks, and a neighbor test starting meanwhile clears its space (discarding these mobs).
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400, batch = "run_minions")
    public void runMinions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runMinions(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000)
    public void evokerMinions(GameTestHelper helper) {
        if (SKIP_SLOW) {
            helper.succeed();
            return;
        }
        net.ledok.arenas_ld.gametest.ApiGameTests.evokerMinions(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6200, skyAccess = true)
    public void lichMinions(GameTestHelper helper) {
        if (SKIP_SLOW) {
            helper.succeed();
            return;
        }
        net.ledok.arenas_ld.gametest.ApiGameTests.lichMinions(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminRename(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminRename(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminForget(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminForget(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminStatus(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminStatus(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminStatusUnloaded(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminStatusUnloaded(helper);
    }

    /** Fabric sends any payload to a test player's connection, so nothing to set up for it. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminScreen(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminScreen(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminTeleport(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminTeleport(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void apiAdminForceEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.adminForceEnd(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void arenaDisconnectGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaDisconnectGrace(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void controllerBrokenMidRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.controllerBrokenMidRun(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 120)
    public void arenaWaveTransitions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaWaveTransitions(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 120)
    public void practiceRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.practiceRoom(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaForfeit(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.arenaForfeit(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void downedSpectators(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.downedSpectators(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runLeftovers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runLeftovers(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runLeftoversOnLoad(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.runLeftoversOnLoad(helper);
    }

    // Own batch: it waits up to 260 ticks for a fresh chunk to generate, which other tests running beside it slow down.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400, batch = "raid_boss_chunks")
    public void raidBossChunks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ApiGameTests.raidBossChunks(helper, player -> {
        });
    }

    // ── 4.46.0 review fixes (ReviewFixGameTests) ──

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewHugeHitsStayFinite(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.hugeHitsStayFinite(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRentalAbandonedFullRewards(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.rentalAbandonedFullRewards(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRunSaveEventCache(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.runSaveEventCache(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void perfCooldownClock(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.cooldownClock(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void perfDungeonCooldownTiming(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.dungeonCooldownTiming(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void perfChunkTicketsSettled(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.chunkTicketsSettled(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void perfRaidLookupAndHud(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PerformanceGameTests.raidLookupAndHud(helper, player -> {
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewPastedRoomController(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.pastedRoomController(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewEmptyLinearRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.emptyLinearRoom(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewHardcoreNeedsSelectable(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.hardcoreNeedsSelectable(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewBusyMembersBlockStart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.busyMembersBlockStart(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRaidBusyInvites(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidBusyInvites(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRaidLeaverLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidLeaverLeavesLobby(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRaidRunBossSplitCodec(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.raidRunBossSplitCodec(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewBrokenControllerSaveKept(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.brokenControllerSaveKept(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewBrokenSaveKeepsLiveRuns(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.brokenSaveKeepsLiveRuns(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewRunResultFinishers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.runResultFinishers(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewFriendsOnlyLobbies(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.friendsOnlyLobbies(helper, player -> {});
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewLobbyCommandFarPosition(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.lobbyCommandFarPosition(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewDropsLogKeyedByTier(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.dropsLogKeyedByTier(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewScreenDataCodecs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.screenDataCodecs(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void reviewMenusWithoutBlockEntity(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ReviewFixGameTests.menusWithoutBlockEntity(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxDownedRecap(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.downedRecap(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxOwnRunHistory(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.ownRunHistory(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxTierCardData(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.tierCardData(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxLobbyNotices(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.lobbyNotices(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxQueueBadge(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.queueBadge(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxLeaderboardPlacement(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.leaderboardPlacement(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxRewardsLoot(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.rewardsLoot(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pxRunBriefing(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PlayerExperienceGameTests.runBriefing(helper, ArenasLdGametests::acceptModPayloads);
    }

    /**
     * Lets the test player's "client" receive the mod's payloads: Fabric only sends a payload to a client that
     * registered its channel, and a test player has no client to do that (the NeoForge holder does the same).
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void adminTypedSettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.typedSettings(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminSettingsPresets(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.presets(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminOpsReviewFixes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.adminOpsReviewFixes(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void startAndQueueDiagnostics(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.StartDiagnosticsGameTests.startAndQueueReasons(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminSeasonResetPreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.seasonResetPreview(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminInstanceCommandsDuringRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.instanceCommandsDuringRun(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminActivityContentCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.activityContentCheck(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminConfigCheck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.configCheck(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void adminChangeLog(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.adminChangeLog(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void adminSnapshotRestore(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.snapshotRestore(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminRewardDryRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.rewardDryRun(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminCopySettings(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.copySettings(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutDungeonWin(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.dungeonWinPays(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutRaidWin(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.raidWinPays(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutPracticeAndKeys(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.practiceAndKeys(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutRewardTable(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.rewardTablePays(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutContributionFloor(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.contributionFloor(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutRunLootCondition(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.CompletionPayoutGameTests.runLootCondition(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutCompletionSources(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.completionSources(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutPartySize(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.partySizeAndContextSources(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutPartySizeLeaversAndPoolIds(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.partySizeLeaversAndPoolIds(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutRewardClaims(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.rewardClaims(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutRunLevel(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RewardHooksGameTests.runLevel(helper);
    }

    private static void acceptModPayloads(net.minecraft.server.level.ServerPlayer player) {
        try {
            Object addon = player.connection.getClass().getMethod("getAddon").invoke(player.connection);
            java.lang.reflect.Field field = null;
            for (Class<?> c = addon.getClass(); c != null && field == null; c = c.getSuperclass()) {
                try {
                    field = c.getDeclaredField("sendableChannels");
                } catch (NoSuchFieldException ignored) {
                }
            }
            if (field == null) {
                throw new IllegalStateException("Fabric networking addon without sendableChannels");
            }
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Set<net.minecraft.resources.ResourceLocation> channels =
                (java.util.Set<net.minecraft.resources.ResourceLocation>) field.get(addon);
            for (ArenasNetwork.PayloadDecl<?> payload : ArenasNetwork.s2cPayloads()) {
                channels.add(payload.type().id());
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ── 4.47.0 restart, disconnect and run-end coverage (RestartGameTests) ──

    @GameTest(template = EMPTY_STRUCTURE)
    public void restartControllerSaveRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.controllerSaveRoundTrip(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void restartDungeonWithinGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.dungeonRestartWithinGrace(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void restartDungeonGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.dungeonGraceExpires(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void restartRaidDisconnectGrace(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.raidDisconnectGrace(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1600)
    public void restartRaidHardcoreAway(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.raidHardcoreAway(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void restartRaidGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.raidGraceExpires(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void restartArenaOfflineAtRunEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.arenaOfflineAtRunEnd(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void restartPendingRestoreStore(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.pendingRestoreStore(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void restartArenaExitMidRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.arenaExitMidRun(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void restartArenaGraceExpires(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RestartGameTests.arenaGraceExpires(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void settingsKeyed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SettingsCommandsGameTests.keyedSettings(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyCleanupSameRules(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.sameRulesEverywhere(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dungeonInviteDedupOnlineCapM2(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.dungeonInviteDedupOnlineCap(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyOtherInviteSurvives(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.otherInviteSurvivesLeaveAndKick(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyLeaveAsScreenCloses(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.leaveAsTheScreenCloses(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyBusyRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyCleanupGameTests.busyPlayersRefused(helper, ArenasLdGametests::acceptModPayloads);
    }

    // 4.61.0 audit fixes M6, M9, M10, M12 (MediumAuditGameTests).
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void auditM12LeaveQueueKeepsParty(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.leaveQueueKeepsParty(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void auditM6RaidAbsentAfterCrash(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.raidAbsentAfterCrash(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void auditM6M10ArenaAbsentLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaAbsentLeavesLobby(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void auditM10ArenaExitLeavesLobby(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaExitLeavesLobby(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 30_000, batch = "audit_m9_leash")
    public void auditM9ArenaMobLeash(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.MediumAuditGameTests.arenaMobLeash(helper, ArenasLdGametests::acceptModPayloads);
    }

    // Health multipliers without a max-health row (HealthScalingGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void healthScalingDungeonMobs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.dungeonMobs(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void healthScalingRaidBoss(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.raidBoss(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1200)
    public void healthScalingArenaMobs(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HealthScalingGameTests.arenaMobs(helper, ArenasLdGametests::acceptModPayloads);
    }

    // Low audit fixes L1, L4, L5, L7 for dungeons (LowAuditDungeonGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void auditL1DungeonStraySweep(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditDungeonGameTests.strayMobSweep(helper);
    }

    // Own batch: it swaps the global prompt provider.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200, batch = "audit_low_dungeon_start")
    public void auditL4L5L7DungeonStartAfterEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditDungeonGameTests.startButtonAfterEnd(helper);
    }

    // Audit Lows L9, L10, L11, L14 (LowAuditBGameTests).
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void auditL9RaidSpawnerBrokenEndsRun(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.raidSpawnerBrokenEndsRun(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void auditL11RaidNoDownAfterFight(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.raidNoDownAfterFight(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void auditL11ArenaNoDownAfterFight(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaNoDownAfterFight(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100, batch = "audit_l10_split")
    public void auditL10ArenaDyingSlimeLeavesNoParts(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaDyingSlimeLeavesNoParts(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void auditL14StuckInstancesFreed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.stuckInstancesFreed(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void arenaWaitsForTheJoinHandling(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditBGameTests.arenaWaitsForTheJoinHandling(helper, ArenasLdGametests::acceptModPayloads);
    }

    // Audit M11 (4.62.4): the START wait runs out. Own batch: it swaps the raid files, as startButtonRaid does.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200, batch = "start_wait_raid")
    public void startWaitRunsOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RaidFileGameTests.startWaitRunsOut(helper);
    }

    // 4.63.8: nobody teleports into a chunk that is still loading (HomeChunksGameTests).
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 450)
    public void homeChunksRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.raid(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 150)
    public void homeChunksArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.arena(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 150)
    public void homeChunksDungeon(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.dungeon(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 450)
    public void homeChunksRunOut(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.ticketsRunOut(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void startWaitsForEntrance(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.HomeChunksGameTests.startWaitsForTheEntrance(helper);
    }

    // 4.63.8: a payout that fails on the way pays nobody twice (PayoutFailureGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutFailureDungeon(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.dungeonWin(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutFailureRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.roomReward(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutFailureRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.raidWin(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payoutFailureArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.PayoutFailureGameTests.arenaEnd(helper, ArenasLdGametests::acceptModPayloads);
    }

    // 4.63.8: ways home, dead members at the start, ends of arenas and raids (RunEndGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndHomeSaved(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.homeIsSaved(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndOneStuck(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.oneStuckPlayer(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndHomeGone(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.homeDimensionGone(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndDeadMember(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.deadMember(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndArenaRecords(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.arenaRecords(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndArenaRevive(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.arenaRevive(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runEndRaidDowned(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunEndGameTests.raidDowned(helper, ArenasLdGametests::acceptModPayloads);
    }

    // 4.63.8: lobbies with offline members, the dungeon queue, two guards (LobbyOfflineGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyOfflineOwner(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.offlineOwner(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void lobbyLeaveDungeonQueue(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.leaveDungeonQueue(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void settingsScreenValues(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.screenValuesAllowed(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void configNullEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.configNullEntries(helper);
    }

    // 4.63.8: coming back to an arena, and the pay of a hardcore arena (ArenaReturnGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaReturnBetweenWaves(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.betweenWaves(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaReturnLeftWhileDown(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.leftWhileDown(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaReturnWholePartyAway(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.wholePartyAway(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaReturnLastOneStanding(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.lastOneStanding(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaReturnAfterRestart(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.afterRestart(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void arenaHardcorePaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.ArenaReturnGameTests.hardcorePaid(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void promptProviderFails(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LobbyOfflineGameTests.failingPromptProvider(helper);
    }

    // 4.62.3: Prisms_LD's rescue module in runs (RescueHookGameTests).
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void rescueHookRaid(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.raid(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void rescueHookStandsUpAtTheEnd(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.standsUpAtTheEnd(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void rescueHookArena(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RescueHookGameTests.arena(helper, ArenasLdGametests::acceptModPayloads);
    }

    // Audit Lows L17, L19 (LowAuditSaveGameTests).
    @GameTest(template = EMPTY_STRUCTURE)
    public void auditL17SaveInvokers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditSaveGameTests.saveInvokers(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void auditL19BossImmuneBlocks(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.LowAuditSaveGameTests.bossImmuneBlocks(helper);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void adminInstanceSync(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.AdminOpsGameTests.instanceSync(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runIndexArenaLookups(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunIndexGameTests.arenaLookups(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void runIndexPastedCopyNeverRoutes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RunIndexGameTests.pastedCopyNeverRoutes(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupBuilderPermissions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.builderPermissions(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupRemoteRoomEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.remoteRoomEdits(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupCopyPasteUndo(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.copyPasteUndo(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupUnloadedChunksRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.unloadedChunksRefused(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupSpawnerApplyKeepsToolPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.spawnerApplyKeepsToolPositions(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupSnapshotsOnlyToWatchers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.snapshotsOnlyToWatchers(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupToolFeedbackNamesRoom(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.toolFeedbackNamesRoom(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupToolGateAndFarSources(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.toolGateAndFarSources(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupInstanceOverview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.instanceOverview(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupOverviewGoAndBack(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewGoAndBack(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupOverviewTwoViewers(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewTwoViewers(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupOverviewPayloadRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewPayloadRoundTrip(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000000, batch = "edit_tickets")
    public void roomSetupOverviewEditTickets(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewEditTickets(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupOverviewProblemsAndGuards(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewProblemsAndGuards(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roomSetupOverviewReviewFixes(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.RoomSetupGameTests.overviewReviewFixes(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteOtherLayoutPaste(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.otherLayoutPaste(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteSameLayoutPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.sameLayoutPositions(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteSpawnerPasteKeepsPositions(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.spawnerPasteKeepsPositions(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteChangedSincePreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.changedSincePreview(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteUndoDepth(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.undoDepth(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteLivePasteAllowed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.livePasteAllowed(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteNonOpRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.nonOpRefused(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteLogoutClears(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.logoutClears(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void setupPasteAdminLogEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.adminLogEntries(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteWrongTargetsAndRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.wrongTargetsAndRoundTrip(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteUndoKeepsLaterEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.undoKeepsLaterEdits(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void setupPasteKeepsUnsanitizedTargetValues(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.SetupPasteGameTests.pasteKeepsUnsanitizedTargetValues(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditObjectiveOnlyTickedFields(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.objectiveOnlyTickedFields(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditReplaceMobUndoKeepsHandEdits(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.replaceMobUndoKeepsHandEdits(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditScaleCountsAndWaves(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.scaleCountsAndWaves(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditChangedSincePreview(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.changedSincePreview(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditClipboardOps(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.clipboardOps(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditNonOpRefused(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.nonOpRefused(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditLiveRoomAllowed(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.liveRoomAllowed(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void bulkEditAdminLogEntries(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.adminLogEntries(helper, ArenasLdGametests::acceptModPayloads);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void bulkEditLargeInstanceAndRoundTrip(GameTestHelper helper) {
        net.ledok.arenas_ld.gametest.BulkEditGameTests.largeInstanceAndRoundTrip(helper, ArenasLdGametests::acceptModPayloads);
    }
}
