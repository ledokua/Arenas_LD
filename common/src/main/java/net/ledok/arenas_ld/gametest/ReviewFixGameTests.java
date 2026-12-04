package net.ledok.arenas_ld.gametest;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.lobby.LobbyStatus;
import net.ledok.arenas_ld.dungeon.lobby.LobbyVisibility;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.stats.PlayerCounters;
import net.ledok.arenas_ld.stats.RunStats;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.BusyStateCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Regression gametests for the 4.46.0 fixes from the 2026-11-28 review (wave 1), shared by the Fabric and NeoForge
 * gametest holders. Each test does its global changes (config, hooks, busy marks) and undoes them within one tick,
 * so the tests running beside it never see them.
 */
public final class ReviewFixGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);
    private static final BlockPos RAID = new BlockPos(3, 1, 1);
    private static final BlockPos ARENA = new BlockPos(5, 1, 1);
    private static final String BUSY = "arenas_ld:gt_busy";
    private static final List<ArenasApi.RunResult> RUN_RESULTS = new CopyOnWriteArrayList<>();
    private static boolean listenerAdded;

    private ReviewFixGameTests() {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static boolean isKey(Component message, String key) {
        return message != null && message.getContents() instanceof TranslatableContents t && t.getKey().equals(key);
    }

    private static boolean finite(float... values) {
        for (float v : values) {
            if (!Float.isFinite(v)) {
                return false;
            }
        }
        return true;
    }

    private static ServerPlayer player(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, List<ServerPlayer> made) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        made.add(player);
        moddedClient.accept(player);
        return player;
    }

    private static void removeAll(GameTestHelper helper, List<ServerPlayer> made) {
        for (ServerPlayer player : made) {
            BusyStateCompat.clearBusy(player.getUUID(), BUSY);
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
    }

    /** Marks {@code player} busy; false when BusyLib isn't loaded (then the busy checks can't be tested). */
    private static boolean busy(ServerPlayer player) {
        BusyStateCompat.setBusy(player.getUUID(), BUSY);
        return BusyStateCompat.isBusy(player.getUUID());
    }

    private static RunStats runStats(GameTestHelper helper, ServerPlayer player) {
        ServerLevel level = helper.getLevel();
        var participants = new LinkedHashMap<UUID, RunParticipant>();
        participants.put(player.getUUID(), new RunParticipant(player.getUUID(), player.getScoreboardName(),
            RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
        var view = new net.ledok.arenas_ld.util.DownedSpectators.RunView(new Object(), () -> participants, () -> false,
            uuid -> false, (time, uuid) -> -1L);
        return new RunStats(view, () -> new net.ledok.arenas_ld.stats.RunDetailsSource(
            null, Component.literal("Test"), "dungeon", DifficultyTier.NORMAL,
            new ArenasApi.InstanceRef(level.dimension(), BlockPos.ZERO), false, List.of(), level.getGameTime(), 100, 50, ""));
    }

    // ── stats ────────────────────────────────────────────────────────────────

    /**
     * H1: Float.MAX_VALUE hits (/kill, LivingEntity.kill) no longer push the run's totals to Infinity, which Gson can't
     * write: the totals stay finite and the run's save is valid JSON.
     */
    public static void hugeHitsStayFinite(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        ServerLevel level = helper.getLevel();
        try {
            RunStats stats = runStats(helper, player);
            PlayerCounters counters = stats.counters(player.getUUID(), player.getScoreboardName());
            ((net.ledok.arenas_ld.stats.RunStatsHolder) player).arenasLd$setRunStats(counters);
            for (int i = 0; i < 2; i++) {
                var zombie = EntityType.ZOMBIE.create(level);
                zombie.moveTo(helper.absoluteVec(new net.minecraft.world.phys.Vec3(2 + i * 2, 2, 2)));
                level.addFreshEntity(zombie);
                RunStats.during(stats, () -> net.ledok.arenas_ld.util.EntityEquipmentHelper.markRunMob(zombie));
                zombie.hurt(level.damageSources().playerAttack(player), Float.MAX_VALUE);
                helper.assertTrue(!zombie.isAlive(), "a Float.MAX_VALUE hit kills");
                zombie.discard();
            }
            helper.assertTrue(counters.dealt > 0 && finite(counters.dealt, counters.overkill),
                "credited totals stay finite: dealt " + counters.dealt + ", overkill " + counters.overkill);
            helper.assertTrue(counters.overkill > 0, "the overkill is still counted: " + counters.overkill);

            // The player's side (a /kill on a run player, twice): every taken/blocked total stays finite.
            for (int i = 0; i < 2; i++) {
                RunStats.onHurt(player, counters, level.damageSources().genericKill(), Float.MAX_VALUE, 20,
                    Float.POSITIVE_INFINITY, Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, Float.NaN);
                RunStats.onShieldBlocked(counters, Float.MAX_VALUE);
            }
            helper.assertTrue(finite(counters.taken, counters.takenRaw, counters.blockedArmor, counters.blockedResistance,
                    counters.blockedEnchant, counters.blockedAbsorption, counters.blockedShield),
                "taken and blocked totals stay finite: raw " + counters.takenRaw + ", shield " + counters.blockedShield);

            String json = stats.saveTotals();
            helper.assertTrue(!json.contains("Infinity") && !json.contains("NaN"), "the save holds no special floats");
            helper.assertTrue(com.google.gson.JsonParser.parseString(json).isJsonObject(), "the save is a JSON object");
        } catch (RuntimeException e) {
            helper.fail("the run's totals didn't save: " + e);
        } finally {
            level.getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    /**
     * M14: an optional renter whose kit couldn't be restored keeps full rewards (no rental cut), the flag survives the
     * run's save, and a successful re-equip (flag cleared) brings the cut back.
     */
    public static void rentalAbandonedFullRewards(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        try {
            RunStats stats = runStats(helper, player);
            PlayerCounters counters = stats.counters(player.getUUID(), player.getScoreboardName());
            counters.loadoutId = "gt_kit";
            helper.assertTrue(!net.ledok.arenas_ld.util.RunRentals.rewardModifiers(stats, player.getUUID()).isEmpty(),
                "a renter in an optional-rental run gets the cut");
            counters.rentalAbandoned = true;
            helper.assertTrue(net.ledok.arenas_ld.util.RunRentals.rewardModifiers(stats, player.getUUID()).isEmpty(),
                "an abandoned rental: full rewards");

            RunStats reloaded = runStats(helper, player);
            reloaded.load(stats.saveTotals());
            PlayerCounters back = reloaded.players().get(player.getUUID());
            helper.assertTrue(back != null && back.rentalAbandoned && "gt_kit".equals(back.loadoutId),
                "the flag and the kit survive the run's save");
            helper.assertTrue(net.ledok.arenas_ld.util.RunRentals.rewardModifiers(reloaded, player.getUUID()).isEmpty(),
                "still full rewards after a reload");
            back.rentalAbandoned = false; // what a successful re-equip does
            helper.assertTrue(!net.ledok.arenas_ld.util.RunRentals.rewardModifiers(reloaded, player.getUUID()).isEmpty(),
                "back in the kit: the cut applies again");
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    /**
     * 4.47.0: the run's save keeps settled events as cached JSON. The saved text matches a full serialization at every
     * save, a swap that merges after a save still shows its final item, and the save loads back.
     */
    public static void runSaveEventCache(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        try {
            // A run that started 200 ticks ago, with an older event from its save (settled: cached at the first save).
            ServerLevel level = helper.getLevel();
            var participants = new LinkedHashMap<UUID, RunParticipant>();
            participants.put(player.getUUID(), new RunParticipant(player.getUUID(), player.getScoreboardName(),
                RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
            var view = new net.ledok.arenas_ld.util.DownedSpectators.RunView(new Object(), () -> participants, () -> false,
                uuid -> false, (time, uuid) -> -1L);
            long start = level.getGameTime() - 200;
            RunStats stats = new RunStats(view, () -> new net.ledok.arenas_ld.stats.RunDetailsSource(
                null, Component.literal("Test"), "dungeon", DifficultyTier.NORMAL,
                new ArenasApi.InstanceRef(level.dimension(), BlockPos.ZERO), false, List.of(), start, 100, 50, ""));
            stats.load("{\"players\":[{\"uuid\":\"" + player.getUUID() + "\",\"name\":\"" + player.getScoreboardName()
                + "\",\"events\":[[5,\"swap\",\"head\",\"\",\"minecraft:iron_helmet\"]]}]}");
            PlayerCounters counters = stats.counters(player.getUUID(), player.getScoreboardName());
            ((net.ledok.arenas_ld.stats.RunStatsHolder) player).arenasLd$setRunStats(counters);
            com.google.gson.Gson gson = new com.google.gson.GsonBuilder().serializeSpecialFloatingPointValues().create();
            java.util.function.Supplier<Boolean> same = () -> com.google.gson.JsonParser.parseString(stats.saveTotals())
                .getAsJsonObject().get("players").getAsJsonArray().get(0).getAsJsonObject()
                .equals(com.google.gson.JsonParser.parseString(gson.toJson(counters.toRecord(0, ""))));

            net.ledok.arenas_ld.stats.RunEvents.swap(player, "mainhand", new ItemStack(Items.STONE), new ItemStack(Items.DIRT));
            helper.assertTrue(same.get(), "first save matches a full serialization");
            helper.assertTrue(same.get(), "a save from the cache matches too");
            // Same tick: merges into the swap above, which the last save must not have frozen.
            net.ledok.arenas_ld.stats.RunEvents.swap(player, "mainhand", new ItemStack(Items.DIRT), new ItemStack(Items.SAND));
            net.ledok.arenas_ld.stats.RunEvents.swap(player, "offhand", ItemStack.EMPTY, new ItemStack(Items.SHIELD));
            helper.assertTrue(same.get(), "a merged swap after a save is saved with its final item");
            helper.assertTrue(stats.saveTotals().contains("minecraft:sand") && same.get(), "saving twice gives the same text");

            RunStats reloaded = runStats(helper, player);
            reloaded.load(stats.saveTotals());
            PlayerCounters back = reloaded.players().get(player.getUUID());
            helper.assertTrue(back != null && com.google.gson.JsonParser.parseString(gson.toJson(back.toRecord(0, "")))
                .getAsJsonObject().get("events").getAsJsonArray().size() == 3, "the events load back");

            // A long log fills several cache chunks (500 events each) plus a partial one; it still saves as the full
            // serialization, and so does a save after the run ended (the cache is dropped then).
            StringBuilder longLog = new StringBuilder("{\"players\":[{\"uuid\":\"" + player.getUUID() + "\",\"name\":\""
                + player.getScoreboardName() + "\",\"events\":[");
            for (int i = 0; i < 1203; i++) {
                longLog.append(i == 0 ? "" : ",").append("[").append(i).append(",\"swap\",\"head\",\"\",\"minecraft:iron_helmet\"]");
            }
            RunStats longRun = runStats(helper, player);
            longRun.load(longLog.append("]}]}").toString());
            PlayerCounters longCounters = longRun.players().get(player.getUUID());
            java.util.function.Supplier<Boolean> longSame = () -> com.google.gson.JsonParser.parseString(longRun.saveTotals())
                .getAsJsonObject().get("players").getAsJsonArray().get(0).getAsJsonObject()
                .equals(com.google.gson.JsonParser.parseString(gson.toJson(longCounters.toRecord(0, ""))));
            helper.assertTrue(longSame.get() && longSame.get(), "a log over several cache chunks saves in full");
            longRun.end(level.getServer());
            helper.assertTrue(longSame.get() && com.google.gson.JsonParser.parseString(longRun.saveTotals()).getAsJsonObject()
                .get("players").getAsJsonArray().get(0).getAsJsonObject().get("events").getAsJsonArray().size() == 1203,
                "a save after the run ended still has every event");
        } finally {
            ((net.ledok.arenas_ld.stats.RunStatsHolder) player).arenasLd$setRunStats(null);
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }

    // ── dungeon ──────────────────────────────────────────────────────────────

    /**
     * M1: a pasted room (its save loaded at another position) starts idle instead of keeping the source room's live
     * mobs, and a reset never despawns or unregisters a mob that belongs to another instance's run.
     */
    public static void pastedRoomController(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos sourceRel = new BlockPos(1, 1, 1);
        BlockPos copyRel = new BlockPos(5, 1, 5);
        helper.setBlock(sourceRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(copyRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        RoomControllerBlockEntity source = helper.getBlockEntity(sourceRel);
        RoomControllerBlockEntity copy = helper.getBlockEntity(copyRel);

        var zombie = EntityType.ZOMBIE.create(level);
        zombie.moveTo(helper.absoluteVec(new net.minecraft.world.phys.Vec3(3, 2, 3)));
        zombie.setNoAi(true);
        level.addFreshEntity(zombie);
        // Run A lives at a spawner position with no boss spawner: neither room belongs to it.
        var runA = new net.ledok.arenas_ld.dungeon.run.DungeonRun(DifficultyTier.NORMAL,
            TierConfig.defaultFor(DifficultyTier.NORMAL), false, helper.absolutePos(new BlockPos(7, 1, 1)),
            level.dimension(), level.getGameTime(), "gt");
        ArenasLdMod.DUNGEON_MANAGER.registerMob(zombie.getUUID(), runA);
        try {
            source.trackSpawnedMob(zombie.getUUID());
            var registries = level.registryAccess();
            CompoundTag saved = source.saveWithoutMetadata(registries);
            saved.getCompound("State").putBoolean("activated", true);

            source.loadWithComponents(saved.copy(), registries);
            helper.assertTrue(source.isActivated() && source.getAliveMobs().contains(zombie.getUUID()),
                "loaded where it was saved, the room keeps its state");

            copy.loadWithComponents(saved.copy(), registries);
            helper.assertTrue(!copy.isActivated() && copy.getAliveMobs().isEmpty(),
                "a pasted copy starts idle: activated " + copy.isActivated() + ", mobs " + copy.getAliveMobs());

            // A room (here the source, as an older paste would have been) whose mob belongs to another run's instance.
            source.reset(level);
            helper.assertTrue(zombie.isAlive() && !zombie.isRemoved(), "the other run's mob isn't discarded");
            helper.assertTrue(ArenasLdMod.DUNGEON_MANAGER.getRunForEntity(zombie.getUUID()) == runA,
                "and stays registered to its run");
            copy.reset(level);
            helper.assertTrue(zombie.isAlive(), "resetting the copy leaves it alone too");
        } finally {
            ArenasLdMod.DUNGEON_MANAGER.unregisterMob(zombie.getUUID());
            zombie.discard();
        }
        helper.succeed();
    }

    /**
     * M4: a linear room that can never spawn a mob (no spawners, or spawners whose mob id doesn't exist) clears so its
     * door opens; a link to a position without a spawner still defers.
     */
    public static void emptyLinearRoom(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        TierConfig tier = TierConfig.defaultFor(DifficultyTier.NORMAL);
        helper.setBlock(new BlockPos(1, 1, 1), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        RoomControllerBlockEntity empty = helper.getBlockEntity(new BlockPos(1, 1, 1));
        helper.assertTrue(empty.activateOrClearIfEmpty(level, tier, 1.0) == 0, "nothing spawns");
        helper.assertTrue(empty.isActivated() && empty.isCleared(), "a room with no spawners clears");

        helper.setBlock(new BlockPos(3, 1, 1), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(new BlockPos(3, 1, 3), BlockRegistry.MOB_SPAWNER_BLOCK);
        RoomControllerBlockEntity badMob = helper.getBlockEntity(new BlockPos(3, 1, 1));
        MobSpawnerBlockEntity spawner = helper.getBlockEntity(new BlockPos(3, 1, 3));
        spawner.setEntityDefinition(spawner.getEntityDefinition().withMobId("arenas_ld:gt_no_such_mob").withSpawnCount(1));
        helper.assertTrue(badMob.toggleSpawner(helper.absolutePos(new BlockPos(3, 1, 3))), "spawner linked");
        badMob.activateOrClearIfEmpty(level, tier, 1.0);
        helper.assertTrue(badMob.isActivated() && badMob.isCleared() && badMob.getAliveMobs().isEmpty(),
            "a room whose spawners yield no mob clears");

        helper.setBlock(new BlockPos(5, 1, 1), BlockRegistry.ROOM_CONTROLLER_BLOCK);
        RoomControllerBlockEntity broken = helper.getBlockEntity(new BlockPos(5, 1, 1));
        helper.assertTrue(broken.toggleSpawner(helper.absolutePos(new BlockPos(5, 1, 4))), "link to air");
        broken.activateOrClearIfEmpty(level, tier, 1.0);
        helper.assertTrue(!broken.isActivated() && !broken.isCleared(), "a broken link (no spawner there) still defers");
        helper.succeed();
    }

    /**
     * M2 (and the raid/arena halves): hardcore goes through the modifier checks, so a hardcore_run the config makes
     * unselectable can't be switched on through the old hardcore switch.
     */
    public static void hardcoreNeedsSelectable(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            String hardcore = net.ledok.arenas_ld.rewards.RunModifierCatalog.HARDCORE;
            var defs = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance().run_modifiers;
            var def = defs.get(hardcore);
            helper.assertTrue(def != null, "hardcore_run is in the config");
            boolean wasSelectable = def.selectable;
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer a = player(helper, moddedClient, made);
                ServerPlayer b = player(helper, moddedClient, made);
                ServerPlayer c = player(helper, moddedClient, made);
                helper.assertTrue(dungeon.createLobby(a).isPresent() && raid.createLobby(b) && arena.createLobby(c), "lobbies made");
                def.selectable = false;
                helper.assertFalse(dungeon.setLobbyHardcore(a, true), "dungeon: unselectable hardcore refused");
                helper.assertFalse(raid.setHardcore(b, true), "raid: unselectable hardcore refused");
                helper.assertFalse(arena.setHardcore(c, true), "arena: unselectable hardcore refused");
                helper.assertTrue(dungeon.getLobbies().stream().filter(l -> l.isOwner(a.getUUID())).findFirst().orElseThrow()
                    .modifiers().stream().noneMatch(hardcore::equals), "the dungeon lobby has no hardcore_run");
                helper.assertTrue(!raid.getLobbyByMember(b.getUUID()).modifiers().contains(hardcore)
                    && !arena.getLobbyByMember(c.getUUID()).modifiers().contains(hardcore), "nor the raid or arena lobby");
                def.selectable = wasSelectable;
                if (wasSelectable) {
                    helper.assertTrue(dungeon.setLobbyHardcore(a, true) && raid.setHardcore(b, true) && arena.setHardcore(c, true),
                        "selectable again: the switch works");
                    helper.assertTrue(raid.getLobbyByMember(b.getUUID()).modifiers().contains(hardcore), "raid lobby is hardcore");
                }
            } finally {
                def.selectable = wasSelectable;
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * M3/M8 and the arena half: a start with a busy member (or, for raids, an unready one) is refused before it queues or
     * holds an instance; a lobby that is fine queues (these controllers have no instances).
     */
    public static void busyMembersBlockStart(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                // Raid: unready members can't be pulled in (the client only hid the button).
                ServerPlayer raidOwner = player(helper, moddedClient, made);
                ServerPlayer raidMate = player(helper, moddedClient, made);
                helper.assertTrue(raid.createLobby(raidOwner), "raid lobby made");
                UUID raidLobby = raid.getLobbyByMember(raidOwner.getUUID()).lobbyId();
                helper.assertTrue(raid.joinLobby(raidMate, raidLobby), "mate joins the raid lobby");
                helper.assertTrue(raid.toggleReady(raidOwner), "owner ready");
                helper.assertFalse(raid.startRaid(raidOwner), "raid start refused while a member isn't ready");
                helper.assertFalse(raid.getQueuedLobbyIds().contains(raidLobby), "the refused raid isn't queued");

                ServerPlayer dungeonOwner = player(helper, moddedClient, made);
                ServerPlayer dungeonMate = player(helper, moddedClient, made);
                UUID dungeonLobby = dungeon.createLobby(dungeonOwner).orElseThrow();
                helper.assertTrue(dungeon.joinLobby(dungeonMate, dungeonLobby), "mate joins the dungeon lobby");
                dungeon.toggleReady(dungeonOwner);
                dungeon.toggleReady(dungeonMate);

                ServerPlayer arenaOwner = player(helper, moddedClient, made);
                ServerPlayer arenaMate = player(helper, moddedClient, made);
                helper.assertTrue(arena.createLobby(arenaOwner), "arena lobby made");
                UUID arenaLobby = arena.getLobbyByMember(arenaOwner.getUUID()).lobbyId();
                helper.assertTrue(arena.joinLobby(arenaMate, arenaLobby), "mate joins the arena lobby");
                arena.toggleReady(arenaOwner);
                arena.toggleReady(arenaMate);

                raid.toggleReady(raidMate);
                if (busy(raidMate) && busy(dungeonMate) && busy(arenaMate)) {
                    helper.assertFalse(raid.startRaid(raidOwner), "raid start refused with a busy member");
                    helper.assertFalse(raid.getQueuedLobbyIds().contains(raidLobby), "not queued");
                    helper.assertTrue(dungeon.startRun(dungeonOwner).isEmpty(), "dungeon start refused with a busy member");
                    helper.assertFalse(dungeon.getQueuedLobbyIds().contains(dungeonLobby), "not queued");
                    helper.assertFalse(arena.startRun(arenaOwner), "arena start refused with a busy member");
                    helper.assertFalse(arena.getQueuedLobbyIds().contains(arenaLobby), "not queued");

                    // The countdown's check (RunPreparation) cancels for a member who got busy during it.
                    Lobby lobby = dungeon.getLobbies().stream().filter(l -> l.lobbyId().equals(dungeonLobby)).findFirst().orElseThrow();
                    Set<UUID> party = Set.copyOf(lobby.members());
                    helper.assertTrue(isKey(net.ledok.arenas_ld.util.RunPreparation.partyProblem(helper.getLevel().getServer(),
                        lobby, party, false), "message.arenas_ld.run.prepare.busy"), "a busy member stops the countdown");
                    BusyStateCompat.clearBusy(raidMate.getUUID(), BUSY);
                    BusyStateCompat.clearBusy(dungeonMate.getUUID(), BUSY);
                    BusyStateCompat.clearBusy(arenaMate.getUUID(), BUSY);
                    helper.assertTrue(net.ledok.arenas_ld.util.RunPreparation.partyProblem(helper.getLevel().getServer(),
                        lobby, party, true) == null, "no problem once nobody is busy");
                }
                // Raid countdown needs everyone ready (needReady = true since 4.46.0): the shared check sees it.
                Lobby raidNow = raid.getLobbyById(raidLobby);
                Lobby unready = raidNow.withUnready(raidMate.getUUID());
                helper.assertTrue(isKey(net.ledok.arenas_ld.util.RunPreparation.partyProblem(helper.getLevel().getServer(),
                    unready, Set.copyOf(unready.members()), true), "message.arenas_ld.run.prepare.unready"), "an unready member stops it");

                helper.assertFalse(raid.startRaid(raidOwner), "no instance: the raid start queues");
                helper.assertTrue(raid.getQueuedLobbyIds().contains(raidLobby), "a ready, free party is queued");
                helper.assertTrue(dungeon.startRun(dungeonOwner).isEmpty() && dungeon.getQueuedLobbyIds().contains(dungeonLobby),
                    "a ready, free dungeon party is queued");
                arena.startRun(arenaOwner);
                helper.assertTrue(arena.getQueuedLobbyIds().contains(arenaLobby), "a ready, free arena party is queued");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── raid ─────────────────────────────────────────────────────────────────

    /** M8: a busy player can't be invited into a raid lobby, accept an invite, or be accepted from a join request. */
    public static void raidBusyInvites(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer owner = player(helper, moddedClient, made);
                ServerPlayer guest = player(helper, moddedClient, made);
                ServerPlayer asker = player(helper, moddedClient, made);
                helper.assertTrue(raid.createLobby(owner), "raid lobby made");
                UUID lobbyId = raid.getLobbyByMember(owner.getUUID()).lobbyId();
                if (!busy(guest)) {
                    helper.succeed(); // BusyLib missing: nothing to check
                    return;
                }
                helper.assertFalse(raid.invitePlayer(owner, guest.getUUID()), "a busy player can't be invited");
                BusyStateCompat.clearBusy(guest.getUUID(), BUSY);
                helper.assertTrue(raid.invitePlayer(owner, guest.getUUID()), "free again: the invite goes");
                busy(guest);
                helper.assertFalse(raid.acceptInvite(guest, lobbyId), "a busy player can't accept");
                helper.assertFalse(raid.getLobbyById(lobbyId).isMember(guest.getUUID()), "and isn't in the lobby");
                BusyStateCompat.clearBusy(guest.getUUID(), BUSY);
                helper.assertTrue(raid.acceptInvite(guest, lobbyId), "free again: accepted");

                helper.assertTrue(raid.setVisibility(owner, LobbyVisibility.FRIENDS), "friends-only");
                ArenasApi.setPlayerRelations((viewer, other) -> other.equals(asker.getUUID()) || other.equals(owner.getUUID())
                    ? ArenasApi.PlayerRelation.FRIEND : ArenasApi.PlayerRelation.NONE);
                helper.assertTrue(raid.requestJoin(asker, lobbyId), "a friend asks to join");
                busy(asker);
                helper.assertFalse(raid.acceptJoinRequest(owner, asker.getUUID()), "a requester who got busy isn't let in");
                helper.assertFalse(raid.getLobbyById(lobbyId).isMember(asker.getUUID()), "not a member");
            } finally {
                ArenasApi.setPlayerRelations(null);
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * M9: a player out of a running raid for good leaves its lobby (ownership moves to someone still in the run) and
     * can make another lobby at once; the last member is never dropped.
     */
    public static void raidLeaverLeavesLobby(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer owner = player(helper, moddedClient, made);
                ServerPlayer mate = player(helper, moddedClient, made);
                helper.assertTrue(raid.createLobby(owner), "raid lobby made");
                UUID lobbyId = raid.getLobbyByMember(owner.getUUID()).lobbyId();
                helper.assertTrue(raid.joinLobby(mate, lobbyId), "mate joins");

                RaidRun run = new RaidRun(lobbyId, owner.getScoreboardName(), DifficultyTier.NORMAL,
                    raid.getTierConfig(DifficultyTier.NORMAL), false, helper.absolutePos(new BlockPos(6, 1, 6)),
                    level.dimension(), level.getGameTime());
                var add = RaidRun.class.getDeclaredMethod("addParticipant", RunParticipant.class);
                add.setAccessible(true);
                add.invoke(run, new RunParticipant(owner.getUUID(), "owner", RunParticipant.ParticipantStatus.REMOVED, 0L, 0));
                add.invoke(run, new RunParticipant(mate.getUUID(), "mate", RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));

                raid.dropFromRunningLobby(run, owner.getUUID());
                Lobby after = raid.getLobbyById(lobbyId);
                helper.assertTrue(after != null && !after.isMember(owner.getUUID()) && after.isOwner(mate.getUUID()),
                    "the leaver is out and the mate, still in the run, owns the lobby");
                helper.assertTrue(raid.getLobbyByMember(owner.getUUID()) == null, "the leaver has no raid lobby");
                helper.assertTrue(dungeon.createLobby(owner).isPresent(), "the leaver can make a dungeon lobby at once");

                raid.dropFromRunningLobby(run, mate.getUUID());
                helper.assertTrue(raid.getLobbyById(lobbyId).isMember(mate.getUUID()), "the last member is kept");
            } catch (ReflectiveOperationException e) {
                helper.fail("couldn't add run participants: " + e);
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /** M7: the run's bossSplit flag is saved, and a save from before it (parts, no flag) loads as split. */
    public static void raidRunBossSplitCodec(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        RaidRun run = new RaidRun(UUID.randomUUID(), "gt", DifficultyTier.NORMAL,
            net.ledok.arenas_ld.raid.run.RaidTierConfig.NORMAL_DEFAULT, false, BlockPos.ZERO, level.dimension(), 0L);
        CompoundTag tag = (CompoundTag) RaidRun.CODEC.encodeStart(NbtOps.INSTANCE, run).getOrThrow();
        helper.assertTrue(!RaidRun.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow().bossSplit(), "a fresh run hasn't split");

        tag.putBoolean("bossSplit", true);
        RaidRun split = RaidRun.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
        CompoundTag again = (CompoundTag) RaidRun.CODEC.encodeStart(NbtOps.INSTANCE, split).getOrThrow();
        helper.assertTrue(split.bossSplit() && RaidRun.CODEC.parse(NbtOps.INSTANCE, again).getOrThrow().bossSplit(),
            "bossSplit survives a round trip");

        CompoundTag old = tag.copy();
        old.remove("bossSplit");
        ListTag parts = new ListTag();
        parts.add(StringTag.valueOf(UUID.randomUUID().toString()));
        old.put("bossParts", parts);
        RaidRun legacy = RaidRun.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
        helper.assertTrue(legacy.bossSplit() && legacy.bossParts().size() == 1, "an old save with parts loads as split");
        helper.succeed();
    }

    /**
     * 4.47.0 fail-safe persistence: a controller whose State fails to parse writes the original back unchanged (not
     * its defaults over the good data), says so, and saves what it holds again once the kept save is dropped. A bad
     * number knob alone falls back to its default without failing the State.
     */
    public static void brokenControllerSaveKept(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        BlockPos pos = helper.absolutePos(DUNGEON);
        var blockState = BlockRegistry.DUNGEON_CONTROLLER_BLOCK.defaultBlockState();
        DungeonControllerBlockEntity source = new DungeonControllerBlockEntity(pos, blockState);
        CompoundTag good = source.saveWithoutMetadata(registries);
        helper.assertTrue(good.get("State") instanceof CompoundTag, "a controller saves a State compound");

        // A lenient knob: a string where a number belongs is dropped, the rest loads.
        CompoundTag knob = good.copy();
        CompoundTag lifecycle = new CompoundTag();
        lifecycle.putString("respawnTimeTicks", "not a number");
        knob.getCompound("State").put("lifecycle", lifecycle);
        DungeonControllerBlockEntity knobbed = new DungeonControllerBlockEntity(pos, blockState);
        knobbed.loadWithComponents(knob, registries);
        helper.assertTrue(!knobbed.brokenSave().has() && !knobbed.settingsLoadFailed(), "a bad number knob doesn't fail the State");

        // A broken list entry fails the State: the original goes back to disk unchanged.
        CompoundTag broken = good.copy();
        ListTag instances = new ListTag();
        CompoundTag badEntry = new CompoundTag();
        badEntry.putString("dimension", "minecraft:overworld"); // no "pos"
        instances.add(badEntry);
        broken.getCompound("State").put("instances", instances);
        CompoundTag brokenState = broken.getCompound("State").copy();
        DungeonControllerBlockEntity loaded = new DungeonControllerBlockEntity(pos, blockState);
        loaded.loadWithComponents(broken, registries);
        helper.assertTrue(loaded.brokenSave().has() && loaded.settingsLoadFailed(), "the failed load is flagged");
        helper.assertTrue(!loaded.brokenSave().error().isEmpty(), "the codec error is kept for the check");
        CompoundTag resaved = loaded.saveWithoutMetadata(registries);
        helper.assertTrue(brokenState.equals(resaved.get("State")), "the original State is written back unchanged");
        CompoundTag update = loaded.getUpdateTag(registries);
        CompoundTag again = loaded.saveWithoutMetadata(registries);
        helper.assertTrue(update != null && brokenState.equals(again.get("State")),
            "building the update tag doesn't touch the kept original");

        // The client copy (allowlist, ControllerSyncTag): only the instance list and the name, and it still parses.
        CompoundTag clientTag = source.getUpdateTag(registries);
        CompoundTag clientState = clientTag.getCompound("State");
        helper.assertTrue(clientState.contains("instances") && clientState.getList("lobbies", 10).isEmpty()
                && clientState.getList("activeRuns", 10).isEmpty() && clientState.getCompound("tierConfigs").isEmpty()
                && clientState.getCompound("leaderboards").isEmpty(),
            "the update tag carries the instances and no runs, lobbies, tier configs or leaderboards");
        DungeonControllerBlockEntity clientCopy = new DungeonControllerBlockEntity(pos, blockState);
        clientCopy.loadWithComponents(clientTag, registries);
        helper.assertTrue(!clientCopy.brokenSave().has() && !clientCopy.settingsLoadFailed(),
            "the update tag parses with the save codec");

        // Dropping it (accept_loaded, or a restore) saves what the controller holds now.
        loaded.clearSettingsLoadFailed();
        helper.assertTrue(!loaded.brokenSave().has(), "a restore drops the kept save");
        CompoundTag accepted = loaded.saveWithoutMetadata(registries);
        helper.assertTrue(!brokenState.equals(accepted.get("State")), "after that the controller saves its own State");
        helper.succeed();
    }

    /**
     * A kept broken save freezes settings only: a controller's runs are still saved from memory, so a run that ended
     * after the broken load isn't restored at the next boot and one started since is saved. A raid instance entry
     * that didn't decode comes back FREE, not RUNNING for a run that isn't saved.
     */
    public static void brokenSaveKeepsLiveRuns(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        BlockPos pos = helper.absolutePos(DUNGEON);
        BlockPos first = helper.absolutePos(new BlockPos(6, 1, 6));
        BlockPos second = helper.absolutePos(new BlockPos(8, 1, 8));
        var blockState = BlockRegistry.DUNGEON_CONTROLLER_BLOCK.defaultBlockState();
        // Detached (no level), and runs without participants: nothing registers with the run manager.
        DungeonControllerBlockEntity source = new DungeonControllerBlockEntity(pos, blockState);
        source.addInstance(first, level.dimension());
        source.addInstance(second, level.dimension());
        source.startRun(first, new net.ledok.arenas_ld.dungeon.run.DungeonRun(DifficultyTier.NORMAL,
            TierConfig.NORMAL_DEFAULT, false, first, level.dimension(), 0L, "gt"));
        CompoundTag saved = source.saveWithoutMetadata(registries);

        // One tier entry with an unknown tier fails the State; the rest (the run included) still loads.
        CompoundTag tiers = saved.getCompound("State").getCompound("tierConfigs");
        helper.assertTrue(!tiers.isEmpty(), "the controller saves its tier configs");
        tiers.put("gt_not_a_tier", tiers.get(tiers.getAllKeys().iterator().next()).copy());
        DungeonControllerBlockEntity loaded = new DungeonControllerBlockEntity(pos, blockState);
        loaded.loadWithComponents(saved, registries);
        helper.assertTrue(loaded.brokenSave().has(), "the bad tier entry keeps the save");
        helper.assertTrue(loaded.getActiveRuns().containsKey(first), "the run in the save is loaded");

        // The run ends and another starts while the save is kept.
        loaded.removeRun(first);
        loaded.startRun(second, new net.ledok.arenas_ld.dungeon.run.DungeonRun(DifficultyTier.NORMAL,
            TierConfig.NORMAL_DEFAULT, false, second, level.dimension(), 0L, "gt"));
        CompoundTag resaved = loaded.saveWithoutMetadata(registries);
        helper.assertTrue(resaved.getCompound("State").getCompound("tierConfigs").contains("gt_not_a_tier"),
            "the settings are still written back as they were");
        helper.assertTrue(resaved.getCompound("State").getList("activeRuns", 10).size() == 1,
            "only the run going now is saved");

        DungeonControllerBlockEntity rebooted = new DungeonControllerBlockEntity(pos, blockState);
        rebooted.loadWithComponents(resaved, registries);
        helper.assertTrue(rebooted.brokenSave().has(), "still kept until the cause is fixed");
        helper.assertTrue(!rebooted.getActiveRuns().containsKey(first), "the ended run is not restored");
        helper.assertTrue(rebooted.getActiveRuns().containsKey(second), "the run started since is restored");

        // Raid: an instance entry that doesn't decode loses its saved RUNNING status.
        var raidState = BlockRegistry.RAID_CONTROLLER_BLOCK.defaultBlockState();
        RaidControllerBlockEntity raid = new RaidControllerBlockEntity(helper.absolutePos(RAID), raidState);
        raid.addInstance(first, level.dimension());
        CompoundTag raidSaved = raid.saveWithoutMetadata(registries);
        ListTag raidInstances = raidSaved.getCompound("State").getList("instances", 10);
        helper.assertTrue(raidInstances.size() == 1, "the raid saves its instance");
        CompoundTag badInstance = raidInstances.getCompound(0).copy();
        badInstance.putString("spawnerPos", "not a position");
        badInstance.putString("status", "RUNNING");
        raidInstances.add(badInstance);
        RaidControllerBlockEntity raidLoaded = new RaidControllerBlockEntity(helper.absolutePos(RAID), raidState);
        raidLoaded.loadWithComponents(raidSaved, registries);
        helper.assertTrue(raidLoaded.brokenSave().has() && raidLoaded.getInstances().size() == 1,
            "the bad instance entry keeps the raid save; the good one loads");
        ListTag raidResaved = raidLoaded.saveWithoutMetadata(registries).getCompound("State").getList("instances", 10);
        helper.assertTrue(raidResaved.size() == 2, "the kept instance list goes back whole");
        helper.assertTrue("FREE".equals(raidResaved.getCompound(1).getString("status")),
            "the entry with no loaded twin is written back FREE");
        helper.assertTrue("not a position".equals(raidResaved.getCompound(1).getString("spawnerPos")),
            "its settings stay as saved");
        helper.succeed();
    }

    // ── shared ───────────────────────────────────────────────────────────────

    /**
     * RunResult.finishers: a player who left (REMOVED) is not a finisher, a hardcore-dead one (DOWNED) is, and players
     * lists everyone. The old 7-argument constructor makes everyone a finisher.
     */
    public static void runResultFinishers(GameTestHelper helper) {
        if (!listenerAdded) {
            listenerAdded = true;
            ArenasApi.addRunListener(RUN_RESULTS::add);
        }
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_finish_" + suffix());
            helper.assertTrue(net.ledok.arenas_ld.activity.ActivityRegistry.changeId(dungeon, id.toString()) == null, "test id set");
            UUID stayer = UUID.randomUUID();
            UUID leaver = UUID.randomUUID();
            UUID dead = UUID.randomUUID();
            Map<UUID, RunParticipant> participants = new LinkedHashMap<>();
            participants.put(stayer, new RunParticipant(stayer, "stayer", RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
            participants.put(leaver, new RunParticipant(leaver, "leaver", RunParticipant.ParticipantStatus.REMOVED, 0L, 0));
            participants.put(dead, new RunParticipant(dead, "dead", RunParticipant.ParticipantStatus.DOWNED, 0L, 0));
            net.ledok.arenas_ld.activity.RunEvents.fire(dungeon, DifficultyTier.NORMAL, ArenasApi.Outcome.WIN, 0L, 100L, 0,
                participants);
            ArenasApi.RunResult result = RUN_RESULTS.stream().filter(r -> r.activity().equals(id)).findFirst().orElse(null);
            helper.assertTrue(result != null, "the run result was reported");
            helper.assertTrue(Set.copyOf(result.players()).equals(Set.of(stayer, leaver, dead)), "players lists everyone");
            helper.assertTrue(Set.copyOf(result.finishers()).equals(Set.of(stayer, dead)),
                "finishers: the stayer and the hardcore-dead player, not the leaver: " + result.finishers());

            var old = new ArenasApi.RunResult(id, ArenasApi.ActivityType.ARENA, null, ArenasApi.Outcome.LOSS, 10L, 3,
                List.of(stayer, leaver));
            helper.assertTrue(old.finishers().equals(old.players()), "the old constructor: everyone finishes");
            helper.succeed();
        });
    }

    /**
     * Friends-only lobbies (Eden finding 66): with no relations provider a stranger can't see or ask to join one, an
     * invited player still can, and a friend of the owner may ask. Checked for dungeon, raid and arena controllers.
     */
    public static void friendsOnlyLobbies(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                friendsOnly(helper, moddedClient, made, "dungeon", dungeon.activityId(),
                    p -> dungeon.createLobby(p).orElseThrow(),
                    p -> dungeon.setLobbyVisibility(p, LobbyVisibility.FRIENDS),
                    dungeon::requestJoin, (owner, uuid) -> dungeon.invitePlayer(owner, uuid), dungeon::acceptInvite,
                    p -> dungeon.getScreenOpeningData(p).visibleLobbies());
                friendsOnly(helper, moddedClient, made, "raid", raid.activityId(),
                    p -> raid.createLobby(p) ? raid.getLobbyByMember(p.getUUID()).lobbyId() : null,
                    p -> raid.setVisibility(p, LobbyVisibility.FRIENDS),
                    raid::requestJoin, (owner, uuid) -> raid.invitePlayer(owner, uuid), raid::acceptInvite,
                    p -> raid.getScreenOpeningData(p).visibleLobbies());
                friendsOnly(helper, moddedClient, made, "arena", arena.activityId(),
                    p -> arena.createLobby(p) ? arena.getLobbyByMember(p.getUUID()).lobbyId() : null,
                    p -> arena.setVisibility(p, LobbyVisibility.FRIENDS),
                    arena::requestJoin, (owner, uuid) -> arena.invitePlayer(owner, uuid), arena::acceptInvite,
                    p -> arena.getScreenOpeningData(p).lobbies());

                // An offline owner: the provider is asked from the requester's side.
                ServerPlayer asker = player(helper, moddedClient, made);
                UUID offlineOwner = UUID.randomUUID();
                Lobby offline = new Lobby(UUID.randomUUID(), offlineOwner, "gone", Set.of(offlineOwner),
                    Map.of(offlineOwner, "gone"), Set.of(), DifficultyTier.NORMAL, false, LobbyVisibility.FRIENDS,
                    LobbyStatus.FORMING, 0L);
                List<String> asked = new ArrayList<>();
                ArenasApi.setPlayerRelations((viewer, other) -> {
                    asked.add(viewer.getUUID() + ">" + other);
                    return ArenasApi.PlayerRelation.FRIEND;
                });
                helper.assertTrue(net.ledok.arenas_ld.util.InviteCandidates.friendsLobbyAdmits(asker, offline, List.of()),
                    "a friend of an offline owner is admitted");
                helper.assertTrue(asked.equals(List.of(asker.getUUID() + ">" + offlineOwner)),
                    "the provider was asked relation(requester, owner): " + asked);
            } finally {
                ArenasApi.setPlayerRelations(null);
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    private interface JoinCall {
        boolean apply(ServerPlayer player, UUID lobbyId);
    }

    private static void friendsOnly(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, List<ServerPlayer> made,
                                    String what, ResourceLocation activity, Function<ServerPlayer, UUID> create,
                                    java.util.function.Predicate<ServerPlayer> friendsOnly, JoinCall requestJoin,
                                    BiPredicate<ServerPlayer, UUID> invite, JoinCall accept,
                                    Function<ServerPlayer, List<Lobby>> visible) {
        ServerPlayer owner = player(helper, moddedClient, made);
        ServerPlayer stranger = player(helper, moddedClient, made);
        ServerPlayer guest = player(helper, moddedClient, made);
        ArenasApi.setPlayerRelations(null);
        UUID lobbyId = create.apply(owner);
        helper.assertTrue(lobbyId != null, what + ": lobby made");
        helper.assertTrue(friendsOnly.test(owner), what + ": friends-only");

        helper.assertFalse(requestJoin.apply(stranger, lobbyId), what + ": a stranger can't ask to join");
        helper.assertTrue(visible.apply(stranger).stream().noneMatch(l -> l.lobbyId().equals(lobbyId)),
            what + ": a stranger doesn't see it");
        Component refusal = ArenasApi.joinOpenLobby(stranger, activity, lobbyId);
        helper.assertTrue(isKey(refusal, "message.arenas_ld.open_lobbies.friends_only"),
            what + ": joinOpenLobby says friends only: " + refusal);

        helper.assertTrue(invite.test(owner, guest.getUUID()), what + ": the owner invites a guest");
        helper.assertTrue(visible.apply(guest).stream().anyMatch(l -> l.lobbyId().equals(lobbyId)),
            what + ": an invited player sees it");
        helper.assertTrue(accept.apply(guest, lobbyId), what + ": and accepts");

        ArenasApi.setPlayerRelations((viewer, other) -> viewer == owner && other.equals(stranger.getUUID())
            ? ArenasApi.PlayerRelation.FRIEND : ArenasApi.PlayerRelation.NONE);
        helper.assertTrue(visible.apply(stranger).stream().anyMatch(l -> l.lobbyId().equals(lobbyId)),
            what + ": the owner's friend sees it");
        helper.assertTrue(requestJoin.apply(stranger, lobbyId), what + ": the owner's friend may ask");
        ArenasApi.setPlayerRelations(null);
    }

    // ── misc ─────────────────────────────────────────────────────────────────

    /**
     * M6: the permission-free /arenasld lobby actions don't load or generate a chunk at a typed position, and still
     * work on a loaded controller (the chat buttons).
     */
    public static void lobbyCommandFarPosition(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            try {
                var source = player.createCommandSourceStack().withPermission(0).withSuppressedOutput();
                var dispatcher = server.getCommands().getDispatcher();
                String dim = level.dimension().location().toString();
                int far = 2_900_000;
                helper.assertFalse(level.getChunkSource().hasChunk(far >> 4, far >> 4), "the far chunk starts unloaded");
                int result = dispatcher.execute("arenasld lobby ready " + dim + " " + far + " 64 " + far, source);
                helper.assertTrue(result == 0, "a far position is refused");
                helper.assertFalse(level.getChunkSource().hasChunk(far >> 4, far >> 4), "and its chunk stays unloaded");

                BlockPos at = helper.absolutePos(DUNGEON);
                int near = dispatcher.execute("arenasld lobby ready " + dim + " " + at.getX() + " " + at.getY() + " " + at.getZ(),
                    source);
                helper.assertTrue(near == 1, "a loaded controller still takes the action");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                helper.fail("the command didn't parse: " + e.getMessage());
            } finally {
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    /** LobbyCreation.drops logs (and remembers) a missing table per resolved tier, never per raw client string. */
    public static void dropsLogKeyedByTier(GameTestHelper helper) {
        helper.setBlock(ARENA, BlockRegistry.ARENA_CONTROLLER_BLOCK);
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            ArenaControllerBlockEntity arena = helper.getBlockEntity(ARENA);
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            try {
                var field = net.ledok.arenas_ld.activity.LobbyCreation.class.getDeclaredField("NO_TABLES_LOGGED");
                field.setAccessible(true);
                @SuppressWarnings("unchecked")
                Set<String> logged = (Set<String>) field.get(null);
                for (int i = 0; i < 50; i++) {
                    String junk = "gt_" + suffix();
                    net.ledok.arenas_ld.activity.LobbyCreation.drops(server, arena.activityId(), junk);
                    net.ledok.arenas_ld.activity.LobbyCreation.drops(server, dungeon.activityId(), junk);
                }
                long arenaKeys = logged.stream().filter(k -> k.startsWith(arena.activityId() + "/")).count();
                long dungeonKeys = logged.stream().filter(k -> k.startsWith(dungeon.activityId() + "/")).count();
                helper.assertTrue(arenaKeys <= 1, "one entry at most for the tier-less arena, got " + arenaKeys);
                helper.assertTrue(dungeonKeys <= DifficultyTier.values().length, "one entry at most per tier, got " + dungeonKeys);
                helper.assertTrue(logged.stream().noneMatch(k -> k.contains("/gt_")), "no raw string is kept");
            } catch (ReflectiveOperationException e) {
                helper.fail("couldn't read the logged set: " + e);
            }
            helper.succeed();
        });
    }

    /** M12/M13 and the spawner menus: the menu data stream codecs keep everything, attributes included. */
    public static void screenDataCodecs(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(registries.registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
            .getHolderOrThrow(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS), 3);
        int slots = net.ledok.arenas_ld.util.EquipmentData.SLOT_COUNT;
        ItemStack[] items = new ItemStack[slots];
        int[] chances = new int[slots];
        for (int i = 0; i < slots; i++) {
            items[i] = i == 0 ? sword : i == 1 ? new ItemStack(Items.IRON_HELMET) : ItemStack.EMPTY;
            chances[i] = 10 + i;
        }
        var equipment = new net.ledok.arenas_ld.util.EquipmentData(items, chances, true);
        BlockPos pos = new BlockPos(12, 64, -7);

        var buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        net.ledok.arenas_ld.screen.EquipmentScreenData.STREAM_CODEC.encode(buf, new net.ledok.arenas_ld.screen.EquipmentScreenData(pos, equipment));
        var back = net.ledok.arenas_ld.screen.EquipmentScreenData.STREAM_CODEC.decode(buf);
        helper.assertTrue(back.pos().equals(pos) && back.equipment().dropChance, "position and drop chance");
        for (int i = 0; i < slots; i++) {
            helper.assertTrue(ItemStack.matches(back.equipment().items[i], items[i]) && back.equipment().chances[i] == chances[i],
                "slot " + i + " comes back the same: " + back.equipment().items[i]);
        }

        List<AttributeData> attributes = List.of(new AttributeData("minecraft:generic.max_health", 40.0),
            new AttributeData("minecraft:generic.armor", 5.5, 30.0));
        var mob = new net.ledok.arenas_ld.dungeon.screen.MobSpawnerData(pos, "minecraft:zombie", 3, 2,
            List.of(new BlockPos(1, 0, 1)), "Spawner", attributes);
        buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        net.ledok.arenas_ld.dungeon.screen.MobSpawnerData.STREAM_CODEC.encode(buf, mob);
        helper.assertTrue(net.ledok.arenas_ld.dungeon.screen.MobSpawnerData.STREAM_CODEC.decode(buf).equals(mob),
            "mob spawner data round trip");

        var boss = new net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerData(pos, "minecraft:husk", 1,
            List.of(new BlockPos(3, 0, 3)), List.of("Hall"), Optional.of(new BlockPos(3, 0, 3)), Optional.empty(), attributes);
        buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerData.STREAM_CODEC.encode(buf, boss);
        helper.assertTrue(net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerData.STREAM_CODEC.decode(buf).equals(boss),
            "dungeon boss spawner data round trip");

        var raidBoss = new net.ledok.arenas_ld.raid.screen.RaidBossSpawnerData(pos, "minecraft:ravager", 4, attributes);
        buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        net.ledok.arenas_ld.raid.screen.RaidBossSpawnerData.CODEC.encode(buf, raidBoss);
        var raidBack = net.ledok.arenas_ld.raid.screen.RaidBossSpawnerData.CODEC.decode(buf);
        helper.assertTrue(raidBack.equals(raidBoss) && raidBack.attributes().get(0).maxValue() == Double.MAX_VALUE,
            "raid boss spawner data round trip (an unbounded max stays Double.MAX_VALUE)");
        helper.succeed();
    }

    /**
     * M12/M13: the client-side menu constructors don't read a block entity that isn't there: the equipment editor uses
     * the opening data and the attribute editor comes up empty and unavailable instead of throwing.
     */
    public static void menusWithoutBlockEntity(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        try {
            BlockPos air = helper.absolutePos(new BlockPos(4, 1, 4));
            helper.getLevel().setBlockAndUpdate(air, Blocks.AIR.defaultBlockState());
            int slots = net.ledok.arenas_ld.util.EquipmentData.SLOT_COUNT;
            ItemStack[] items = new ItemStack[slots];
            int[] chances = new int[slots];
            for (int i = 0; i < slots; i++) {
                items[i] = i == 2 ? new ItemStack(Items.GOLDEN_CHESTPLATE) : ItemStack.EMPTY;
                chances[i] = 100;
            }
            var data = new net.ledok.arenas_ld.screen.EquipmentScreenData(air,
                new net.ledok.arenas_ld.util.EquipmentData(items, chances, false));
            var equipmentMenu = new net.ledok.arenas_ld.screen.EquipmentScreenHandler(1, player.getInventory(), data);
            helper.assertTrue(equipmentMenu.equipmentProvider == null && equipmentMenu.blockEntity == null, "no provider");
            for (int i = 0; i < slots; i++) {
                helper.assertTrue(ItemStack.matches(equipmentMenu.equipmentContainer.getItem(i), items[i]),
                    "ghost slot " + i + " holds the data's item");
            }

            var attributesMenu = new net.ledok.arenas_ld.screen.MobAttributesScreenHandler(2, player.getInventory(),
                new net.ledok.arenas_ld.screen.MobAttributesData(air));
            helper.assertTrue(attributesMenu.attributes.isEmpty() && !attributesMenu.available()
                && attributesMenu.attributeProvider == null, "no provider: empty and not available");
            var fromData = new net.ledok.arenas_ld.screen.MobAttributesScreenHandler(3, air,
                List.of(new AttributeData("minecraft:generic.max_health", 30.0)));
            helper.assertTrue(fromData.available() && fromData.attributes.size() == 1, "built from server data: editable");
        } catch (RuntimeException e) {
            helper.fail("a menu threw without a block entity: " + e);
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        helper.succeed();
    }
}
