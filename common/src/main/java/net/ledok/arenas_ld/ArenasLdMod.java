package net.ledok.arenas_ld;

import net.ledok.arenas_ld.config.ArenasLdConfig;
import net.ledok.arenas_ld.dungeon.manager.DungeonManager;
import net.ledok.arenas_ld.dungeon.run.DungeonConnectionListener;
import net.ledok.arenas_ld.raid.manager.RaidBossManager;
import net.ledok.arenas_ld.networking.ModPackets;
import net.ledok.arenas_ld.registry.*;
import net.ledok.arenas_ld.screen.ModScreenHandlers;
import net.ledok.arenas_ld.util.BossDataComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.ledok.arenas_ld.platform.ArenasEvents;

public class ArenasLdMod {
    public static final String MOD_ID = "arenas_ld";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static final RaidBossManager RAID_BOSS_MANAGER = new RaidBossManager();
    public static final DungeonManager DUNGEON_MANAGER = new DungeonManager();
    /** @deprecated Snapshot taken at class init; it goes stale on {@code /arenasld reload}.
     *  Use {@link ArenasLdConfig#getInstance()}. */
    @Deprecated
    public static final ArenasLdConfig CONFIG = ArenasLdConfig.getInstance();

    /** Full Fabric-style init: content registration plus runtime wiring. Loader events and packets
     *  are only recorded here (ArenasEvents, ArenasNetwork); the loader glue wires them. */
    public static void init() {
        registerContent();
        initRuntime();
    }

    /**
     * Class-loads the content classes, running their registrations through
     * {@link RegistryBridge}. On NeoForge this must NOT run during mod
     * construction: vanilla Item/Block constructors create intrusive registry
     * holders, which are only legal while registries are unfrozen — i.e. during
     * the RegisterEvent phase.
     */
    public static void registerContent() {
        ItemRegistry.initialize();
        BlockRegistry.initialize();
        BlockEntitiesRegistry.initialize();
        DataComponentRegistry.initialize();
        net.ledok.arenas_ld.rewards.RunLootCondition.initialize();
        ModCreativeModeTabs.initialize();
        ModScreenHandlers.initialize();
        BossDataComponent.initialize();
    }

    /** Packet, command, and event wiring; safe to run during mod construction. */
    public static void initRuntime() {
        LOGGER.info("Arenas_LD has been initialized!");
        ModPackets.registerC2SPackets();
        ModPackets.registerS2CPackets();
        CommandRegistry.initialize();
        net.ledok.arenas_ld.util.ServerTaskScheduler.register();
        RAID_BOSS_MANAGER.initialize();
        // STOPPED, not STOPPING: players are disconnected in between, and the dungeon's disconnect
        // handling needs the manager to record them (their grace then carries over the restart).
        ArenasEvents.SERVER_STOPPED.add(server -> DUNGEON_MANAGER.clearForServerStop());
        // Same reason: raid and arena disconnects during the stop look their run up in the index.
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunIndex.clear());
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.util.RunIndex::tick);
        ArenasEvents.PLAYER_JOIN.add((player, server) -> net.ledok.arenas_ld.util.RunPartyTeams.leaveMobTeamOnLogin(player));
        ArenasEvents.PLAYER_JOIN.add((player, server) -> net.ledok.arenas_ld.util.RunEffects.onJoin(player));
        DungeonConnectionListener.register();
        net.ledok.arenas_ld.arena.run.ArenaConnectionListener.register();
        // After the connection listeners: queued reward commands run once their restore teleports have.
        net.ledok.arenas_ld.util.RewardCommands.register();
        net.ledok.arenas_ld.util.RunItemRestrictions.register();
        net.ledok.arenas_ld.util.RunEffectRestrictions.register();
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.block.entity.PhaseBlockEntity::tickLegacyMains);
        ArenasEvents.SERVER_STARTED.add(net.ledok.arenas_ld.util.ControllerChunks::holdKnown);
        // The config's id checks need the registries and the activity index, so they wait for the server.
        ArenasEvents.SERVER_STARTED.add(net.ledok.arenas_ld.config.ConfigCheck::logOnStart);
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunChunkTickets.clear());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.HomeChunks.clear());
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.util.RunMinions::endTick);
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.util.RunPreparation::tick);
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.util.HomeChunks::endTick);
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.activity.OpenLobbies::tick);
        ArenasEvents.SERVER_TICK_END.add(net.ledok.arenas_ld.util.AllyHealthSync::tick);
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.AllyHealthSync.clear());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.activity.OpenLobbies.clear());
        net.ledok.arenas_ld.util.RunSplits.LISTENERS.add(net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle::onSplitPart);
        net.ledok.arenas_ld.util.RunSplits.LISTENERS.add(net.ledok.arenas_ld.arena.run.ArenaRunLifecycle::onSplitPart);
        net.ledok.arenas_ld.util.RunSplits.LISTENERS.add(net.ledok.arenas_ld.raid.run.RaidRunLifecycle::onSplitPart);
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunSplits.clear());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunPreparation.clear());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunMinions.clear());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.dungeon.proximity.ProximityDeaths.clear());
        // Audit L22: controllers mark their runs unsaved only on changes and once a minute; the stop saves the last tick.
        ArenasEvents.SERVER_STOPPING.add(net.ledok.arenas_ld.util.RunSaveCadence::onStopping);
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.util.RunSaveCadence.clear());
        // Audit L22: static state that held entities or registry holders across a singleplayer world switch.
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.stats.RunStats.clearForServerStop());
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.raid.file.RaidLegacyDoors.clearForServerStop());
        // Audit L22: the per-player lobby packet limit.
        ArenasEvents.PLAYER_DISCONNECT.add((player, server) -> net.ledok.arenas_ld.activity.LobbyScreens.forgetActions(player.getUUID()));
        ArenasEvents.SERVER_STOPPED.add(server -> net.ledok.arenas_ld.activity.LobbyScreens.forgetActions(null));
        net.ledok.arenas_ld.util.RunLeftovers.register();
        net.ledok.arenas_ld.util.DownedSpectators.register();
        net.ledok.arenas_ld.util.RunEffects.register();
        net.ledok.arenas_ld.util.RunBlockBreaking.register();
        net.ledok.arenas_ld.util.RespawnShield.register();
        net.ledok.arenas_ld.util.RunRentals.register();
        // Data-driven completion rewards (4.47.0): data/<ns>/arenas_ld/reward_tables/*.json.
        net.ledok.arenas_ld.rewards.RewardTables.register();
        net.ledok.arenas_ld.dungeon.file.DungeonFiles.register();
        net.ledok.arenas_ld.raid.file.RaidFiles.FILES.register(); // 4.56.0 raid files
        net.ledok.arenas_ld.activity.LobbyBadges.register();
        net.ledok.arenas_ld.activity.AdminLog.register();
        // Instance Overview + edit chunk tickets (4.48.0).
        net.ledok.arenas_ld.activity.InstanceOverview.register();
        // Room/spawner clipboard, paste plans and undo: dropped on logout and server stop (4.48.0).
        net.ledok.arenas_ld.dungeon.setup.BuilderSetup.register();
        net.ledok.arenas_ld.activity.SettingsSnapshots.register();
        net.ledok.arenas_ld.stats.RunDetails.register();
        net.ledok.arenas_ld.stats.CombatSessions.register();
    }
}
