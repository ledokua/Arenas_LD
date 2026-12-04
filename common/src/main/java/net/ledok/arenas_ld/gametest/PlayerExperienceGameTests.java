package net.ledok.arenas_ld.gametest;

import com.mojang.authlib.GameProfile;
import net.ledok.arenas_ld.api.ArenasApi;
import net.ledok.arenas_ld.activity.ActivityRegistry;
import net.ledok.arenas_ld.activity.TierSummary;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.run.DifficultyTier;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.run.LeaderboardEntry;
import net.ledok.arenas_ld.dungeon.run.LeaderboardPlacement;
import net.ledok.arenas_ld.dungeon.run.RunParticipant;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.packet.LobbyBadgePayload;
import net.ledok.arenas_ld.packet.LobbyNoticePayload;
import net.ledok.arenas_ld.packet.RunDetailsPayload;
import net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity;
import net.ledok.arenas_ld.raid.run.RaidDifficulty;
import net.ledok.arenas_ld.raid.screen.RaidControllerData;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.stats.PlayerCounters;
import net.ledok.arenas_ld.stats.RunDetails;
import net.ledok.arenas_ld.stats.RunDetailsSource;
import net.ledok.arenas_ld.stats.RunEvents;
import net.ledok.arenas_ld.stats.RunRecord;
import net.ledok.arenas_ld.stats.RunRecords;
import net.ledok.arenas_ld.stats.RunStats;
import net.ledok.arenas_ld.stats.RunStatsHolder;
import net.ledok.arenas_ld.util.DownedRecap;
import net.ledok.arenas_ld.util.DownedSpectators;
import net.ledok.arenas_ld.util.PlayerStatsStore;
import net.ledok.arenas_ld.util.RunBriefing;
import net.ledok.arenas_ld.util.RunSettings;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Regression gametests for the 4.47.0 player-experience batch (downed recap, own run history, difficulty card data,
 * lobby notices, queue badge, leaderboard placement, Rewards tab loot, run briefing), shared by the Fabric and
 * NeoForge gametest holders. The players here are joined on an in-memory channel the test reads back, so what the
 * server sent them (chat lines, payloads) can be checked; the loader holder makes their client "accept" the mod's
 * payloads ({@code moddedClient}). Every test removes its players and puts back what it changed.
 */
public final class PlayerExperienceGameTests {
    private static final BlockPos DUNGEON = new BlockPos(1, 1, 1);
    private static final BlockPos RAID = new BlockPos(3, 1, 1);
    private static final BlockPos DBS = new BlockPos(5, 1, 1);
    /** Players the test gate refuses in {@code gt_pxgate_*} activities. */
    private static final Set<UUID> GATED = ConcurrentHashMap.newKeySet();
    private static boolean gateRegistered;

    private PlayerExperienceGameTests() {
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** A non-op survival player on an in-memory connection whose sent packets the test can read ({@link #drain}). */
    private static ServerPlayer join(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, List<ServerPlayer> made) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "ald_px_" + suffix()), false);
        ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        made.add(player);
        moddedClient.accept(player);
        player.setGameMode(GameType.SURVIVAL);
        BlockPos at = helper.absolutePos(new BlockPos(2, 1, 3));
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        drain(player);
        return player;
    }

    private static void removeAll(GameTestHelper helper, List<ServerPlayer> made) {
        for (ServerPlayer player : made) {
            DownedSpectators.release(player);
            RunDetails.closed(player);
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
    }

    private static @Nullable Object fieldOfType(Object owner, Class<?> type) {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (type.isAssignableFrom(field.getType()) && !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    try {
                        field.setAccessible(true);
                        return field.get(owner);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
        return null;
    }

    /** Everything sent to {@code player} since the last call (the in-memory channel keeps it as packet objects). */
    private static List<Object> drain(ServerPlayer player) {
        Connection connection = (Connection) fieldOfType(player.connection, Connection.class);
        var channel = connection == null ? null : (io.netty.channel.embedded.EmbeddedChannel) fieldOfType(connection,
            io.netty.channel.Channel.class);
        List<Object> out = new ArrayList<>();
        if (channel == null) {
            return out;
        }
        Object message;
        while ((message = channel.outboundMessages().poll()) != null) {
            out.add(message);
        }
        return out;
    }

    private static List<Component> chat(List<Object> sent) {
        List<Component> out = new ArrayList<>();
        for (Object packet : sent) {
            if (packet instanceof ClientboundSystemChatPacket chat && !chat.overlay()) {
                out.add(chat.content());
            }
        }
        return out;
    }

    private static <T extends CustomPacketPayload> List<T> payloads(List<Object> sent, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Object packet : sent) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && type.isInstance(custom.payload())) {
                out.add(type.cast(custom.payload()));
            }
        }
        return out;
    }

    /** The first component in {@code root} (itself, its siblings, translation args) that translates {@code key}. */
    private static @Nullable Component find(@Nullable Component root, String key) {
        if (root == null) {
            return null;
        }
        if (root.getContents() instanceof TranslatableContents t) {
            if (t.getKey().equals(key)) {
                return root;
            }
            for (Object arg : t.getArgs()) {
                Component found = arg instanceof Component c ? find(c, key) : null;
                if (found != null) {
                    return found;
                }
            }
        }
        for (Component sibling : root.getSiblings()) {
            Component found = find(sibling, key);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static @Nullable Component findIn(List<Component> lines, String key) {
        for (Component line : lines) {
            Component found = find(line, key);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Object arg(Component translatable, int index) {
        return ((TranslatableContents) translatable.getContents()).getArgs()[index];
    }

    private static boolean isKey(@Nullable Object component, String key) {
        return component instanceof Component c && c.getContents() instanceof TranslatableContents t && t.getKey().equals(key);
    }

    private static int run(ServerPlayer player, String command) {
        return run(player.createCommandSourceStack(), command);
    }

    private static int run(CommandSourceStack source, String command) {
        try {
            return source.getServer().getCommands().getDispatcher().execute(command, source);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            return -1; // unknown or not allowed
        }
    }

    private static void whenTrue(GameTestHelper helper, int ticks, BooleanSupplier ready, String what, Runnable then) {
        if (ready.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            helper.fail("timed out waiting: " + what);
        } else {
            helper.runAfterDelay(1, () -> whenTrue(helper, ticks - 1, ready, what, then));
        }
    }

    /** A run's stats with these players in it, outside any controller. */
    private static RunStats looseRun(GameTestHelper helper, List<ServerPlayer> players) {
        ServerLevel level = helper.getLevel();
        var participants = new LinkedHashMap<UUID, RunParticipant>();
        for (ServerPlayer p : players) {
            participants.put(p.getUUID(), new RunParticipant(p.getUUID(), p.getScoreboardName(),
                RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
        }
        var view = new DownedSpectators.RunView(new Object(), () -> participants, () -> false, uuid -> false, (time, uuid) -> -1L);
        RunStats stats = new RunStats(view, () -> new RunDetailsSource(null, Component.literal("PX run"), "dungeon",
            DifficultyTier.NORMAL, new ArenasApi.InstanceRef(level.dimension(), BlockPos.ZERO), false, List.of(),
            level.getGameTime(), 0, 0, "win"));
        for (ServerPlayer p : players) {
            stats.counters(p.getUUID(), p.getScoreboardName());
        }
        return stats;
    }

    private static void mark(ServerPlayer player, RunStats stats) {
        PlayerCounters counters = stats.counters(player.getUUID(), player.getScoreboardName());
        ((RunStatsHolder) player).arenasLd$setRunStats(counters);
    }

    private static void addParticipant(DungeonRun run, ServerPlayer player) {
        try {
            var add = DungeonRun.class.getDeclaredMethod("addParticipant", RunParticipant.class);
            add.setAccessible(true); // package-private: runs get their players from the lobby
            add.invoke(run, new RunParticipant(player.getUUID(), player.getScoreboardName(),
                RunParticipant.ParticipantStatus.ACTIVE, 0L, 0));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setTimer(DungeonRun run, int ticks) {
        try {
            var set = DungeonRun.class.getDeclaredMethod("setDungeonTimerTicks", int.class);
            set.setAccessible(true);
            set.invoke(run, ticks);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void noSpawnProtection(ServerPlayer player) {
        try { // a player who just joined is spawn-protected for 3 s (dev names: the field is private)
            var protection = ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");
            protection.setAccessible(true);
            protection.setInt(player, 0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<List<Object>> events(RunStats stats, MinecraftServer server, UUID player, String type) {
        return stats.snapshot(server).players.stream().filter(p -> p.uuid.equals(player.toString())).findFirst()
            .map(p -> p.events.stream().filter(e -> type.equals(e.get(1))).toList()).orElse(List.of());
    }

    // ── downed recap ─────────────────────────────────────────────────────────

    /**
     * Downed recap: the line names the lethal hit's attacker (not the hit before it, which the Timeline's "downed"
     * event named until 4.47.0), what really came off the timer and when the player is back, with the [Timeline]
     * link; an untimed run has no penalty part; without a cause (no run stats) the old line comes; hardcore keeps its
     * own message. The named damage types, a player attacker and an unmapped damage type are checked on the line.
     */
    public static void downedRecap(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            DungeonControllerBlockEntity controller = helper.getBlockEntity(DUNGEON);
            var difficulty = level.getDifficulty();
            server.setDifficulty(net.minecraft.world.Difficulty.NORMAL, true); // peaceful zeroes mob hits on players
            List<ServerPlayer> made = new ArrayList<>();
            List<RunStats> runs = new ArrayList<>();
            var skeleton = EntityType.SKELETON.create(level);
            var zombie = EntityType.ZOMBIE.create(level);
            try {
                ServerPlayer timed = join(helper, moddedClient, made);
                ServerPlayer untimed = join(helper, moddedClient, made);
                ServerPlayer noStats = join(helper, moddedClient, made);
                ServerPlayer hardcore = join(helper, moddedClient, made);
                ServerPlayer attacker = join(helper, moddedClient, made);
                helper.assertTrue(controller.setDeathTimePenaltyTicks(600), "a 30 s death penalty");
                BlockPos dbs = helper.absolutePos(DBS);

                DungeonRun run = new DungeonRun(DifficultyTier.NORMAL, TierConfig.NORMAL_DEFAULT, false, dbs,
                    level.dimension(), level.getGameTime(), timed.getScoreboardName());
                for (ServerPlayer p : List.of(timed, untimed, noStats)) {
                    addParticipant(run, p);
                }
                RunStats stats = controller.runStats(run);
                runs.add(stats);
                mark(timed, stats);
                mark(untimed, stats);

                // A skeleton's hit lands first: it is the last landed hit, but not what downs them.
                skeleton.moveTo(helper.absoluteVec(new net.minecraft.world.phys.Vec3(4, 2, 3)));
                zombie.moveTo(helper.absoluteVec(new net.minecraft.world.phys.Vec3(4, 2, 4)));
                timed.removeAllEffects();
                timed.setHealth(20);
                noSpawnProtection(timed);
                timed.invulnerableTime = 0;
                timed.hurt(level.damageSources().mobAttack(skeleton), 2);
                RunEvents.Cause before = RunEvents.currentCause(timed);
                helper.assertTrue(before != null && "minecraft:skeleton".equals(before.attacker()),
                    "the landed skeleton hit is the last cause: " + before);

                // The lethal zombie hit: the down handling runs inside ServerPlayer.hurt, while the hit is still open.
                setTimer(run, 6000);
                drain(timed);
                timed.invulnerableTime = 0;
                RunEvents.hurtStart(timed, level.damageSources().mobAttack(zombie), 100);
                RunEvents.Cause during = RunEvents.currentCause(timed);
                helper.assertTrue(during != null && "minecraft:zombie".equals(during.attacker()),
                    "inside the open hit the cause is that hit: " + during);
                DungeonRunLifecycle.handlePlayerDown(level, controller, run, timed);
                RunEvents.hurtEnd(timed);
                int backTicks = run.downedPlayers().get(timed.getUUID()).ticksRemaining();
                helper.assertTrue(run.dungeonTimerTicks() == 5400, "the timer lost the penalty: " + run.dungeonTimerTicks());

                List<Component> lines = chat(drain(timed));
                Component by = findIn(lines, "message.arenas_ld.run.downed_by");
                helper.assertTrue(by != null && isKey(arg(by, 0), "entity.minecraft.zombie"),
                    "the line names the zombie: " + lines);
                Component penalty = findIn(lines, "message.arenas_ld.run.downed_penalty");
                helper.assertTrue(penalty != null && "30".equals(String.valueOf(arg(penalty, 0))),
                    "the timer cost, 30 s: " + lines);
                Component back = findIn(lines, "message.arenas_ld.run.downed_back_in");
                helper.assertTrue(back != null && String.valueOf((backTicks + 19) / 20).equals(String.valueOf(arg(back, 0))),
                    "back in " + (backTicks + 19) / 20 + " s: " + lines);
                Component timeline = findIn(lines, "message.arenas_ld.run.downed_timeline");
                ClickEvent click = timeline == null ? null : timeline.getStyle().getClickEvent();
                helper.assertTrue(click != null && click.getAction() == ClickEvent.Action.RUN_COMMAND
                        && "/arenasld run details".equals(click.getValue()), "the [Timeline] link opens the run details");
                helper.assertTrue(findIn(lines, "message.arenas_ld.dungeon.you_are_downed") == null, "no old line beside it");

                var downed = events(stats, server, timed.getUUID(), "downed");
                helper.assertTrue(downed.size() == 1 && String.valueOf(downed.get(0).get(2)).contains("minecraft:zombie")
                        && !String.valueOf(downed.get(0).get(2)).contains("skeleton"),
                    "the Timeline's downed event names the lethal hit: " + downed);

                // An untimed run: the penalty takes nothing off, so the line has no penalty part.
                setTimer(run, 0);
                drain(untimed);
                RunEvents.hurtStart(untimed, level.damageSources().mobAttack(zombie), 100);
                DungeonRunLifecycle.handlePlayerDown(level, controller, run, untimed);
                RunEvents.hurtEnd(untimed);
                lines = chat(drain(untimed));
                helper.assertTrue(findIn(lines, "message.arenas_ld.run.downed_by") != null
                        && findIn(lines, "message.arenas_ld.run.downed_penalty") == null,
                    "untimed: the recap without a penalty part: " + lines);

                // No run stats for this player: no cause, the old plain line.
                drain(noStats);
                DungeonRunLifecycle.handlePlayerDown(level, controller, run, noStats);
                lines = chat(drain(noStats));
                helper.assertTrue(findIn(lines, "message.arenas_ld.dungeon.you_are_downed") != null
                        && findIn(lines, "message.arenas_ld.run.downed_by") == null, "no cause: the old line: " + lines);

                // Hardcore: still only the hardcore-out message, even with a cause known.
                DungeonRun hardcoreRun = new DungeonRun(DifficultyTier.NORMAL, TierConfig.NORMAL_DEFAULT, true, dbs,
                    level.dimension(), level.getGameTime(), hardcore.getScoreboardName());
                addParticipant(hardcoreRun, hardcore);
                RunStats hardcoreStats = controller.runStats(hardcoreRun);
                runs.add(hardcoreStats);
                mark(hardcore, hardcoreStats);
                drain(hardcore);
                RunEvents.hurtStart(hardcore, level.damageSources().mobAttack(zombie), 100);
                DungeonRunLifecycle.handlePlayerDown(level, controller, hardcoreRun, hardcore);
                RunEvents.hurtEnd(hardcore);
                lines = chat(drain(hardcore));
                helper.assertTrue(findIn(lines, "message.arenas_ld.run.hardcore_out") != null
                        && findIn(lines, "message.arenas_ld.run.downed_by") == null, "hardcore: no recap: " + lines);

                // The line's other causes (timed still carries the run's counters).
                Component fallback = Component.translatable("message.arenas_ld.dungeon.you_are_downed");
                RunEvents.hurtStart(timed, level.damageSources().fellOutOfWorld(), 4);
                Component voidLine = DownedRecap.line(timed, fallback, 0, -1, false);
                RunEvents.hurtEnd(timed);
                helper.assertTrue(isKey(voidLine, "message.arenas_ld.run.downed_by")
                        && isKey(arg(voidLine, 0), "message.arenas_ld.run.cause.void")
                        && find(voidLine, "message.arenas_ld.run.downed_penalty") == null
                        && find(voidLine, "message.arenas_ld.run.downed_next_wave") != null
                        && find(voidLine, "message.arenas_ld.run.downed_timeline") == null,
                    "the void, no penalty, back with the next wave, no link: " + voidLine);
                RunEvents.hurtStart(timed, level.damageSources().lava(), 4);
                Component lavaLine = DownedRecap.line(timed, fallback, 0, 40, false);
                RunEvents.hurtEnd(timed);
                helper.assertTrue(isKey(arg(lavaLine, 0), "message.arenas_ld.run.cause.lava"), "lava is named: " + lavaLine);
                RunEvents.hurtStart(timed, level.damageSources().magic(), 4);
                Component magicLine = DownedRecap.line(timed, fallback, 600, 40, true);
                RunEvents.hurtEnd(timed);
                helper.assertTrue(isKey(magicLine, "message.arenas_ld.run.downed")
                        && find(magicLine, "message.arenas_ld.run.downed_by") == null
                        && find(magicLine, "message.arenas_ld.run.downed_penalty") != null
                        && find(magicLine, "message.arenas_ld.run.downed_back_in") != null
                        && find(magicLine, "message.arenas_ld.run.downed_timeline") != null,
                    "an unmapped damage type without an attacker: the recap without 'by X': " + magicLine);
                RunEvents.hurtStart(timed, level.damageSources().playerAttack(attacker), 4);
                Component pvpLine = DownedRecap.line(timed, fallback, 0, 40, false);
                RunEvents.hurtEnd(timed);
                helper.assertTrue(attacker.getScoreboardName().equals(((Component) arg(pvpLine, 0)).getString()),
                    "a player attacker by name: " + pvpLine);
                helper.assertTrue(DownedRecap.line(attacker, fallback, 600, 40, true) == fallback,
                    "a player in no counted run: the old line");
            } finally {
                for (RunStats stats : runs) {
                    stats.discard(server);
                }
                skeleton.discard();
                zombie.discard();
                server.setDifficulty(difficulty, true);
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── own run history ──────────────────────────────────────────────────────

    /**
     * {@code /arenasld run mine} and {@code open-own}: a player with no runs gets only the empty line; with runs, the
     * header and their own runs whose [Open] runs open-own; open-own opens the player view (no staff numbers), and
     * gives the same refusal for someone else's run and a made-up id; a run no longer in the memory cache opens from
     * its file. Staff history still links {@code run open} (staff view), and players can't use it.
     */
    public static void ownRunHistory(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        MinecraftServer server = helper.getLevel().getServer();
        List<ServerPlayer> made = new ArrayList<>();
        String mine;
        ServerPlayer player;
        try {
            player = join(helper, moddedClient, made);
            ServerPlayer other = join(helper, moddedClient, made);

            helper.assertTrue(run(player, "arenasld run mine") == 0, "no runs: nothing listed");
            List<Component> lines = chat(drain(player));
            helper.assertTrue(findIn(lines, "message.arenas_ld.run_stats.mine_empty") != null
                    && findIn(lines, "message.arenas_ld.run_stats.mine_header") == null,
                "no runs: only the empty line, no header: " + lines);

            looseRun(helper, List.of(player)).end(server);
            looseRun(helper, List.of(other)).end(server);
            mine = ArenasApi.runHistory(server, null, player.getUUID(), 1).get(0).runId();
            String theirs = ArenasApi.runHistory(server, null, other.getUUID(), 1).get(0).runId();
            drain(player);

            helper.assertTrue(run(player, "arenasld run mine") == 1, "one run listed");
            lines = chat(drain(player));
            helper.assertTrue(findIn(lines, "message.arenas_ld.run_stats.mine_header") != null, "the header: " + lines);
            Component open = findIn(lines, "message.arenas_ld.run_stats.open");
            ClickEvent click = open == null ? null : open.getStyle().getClickEvent();
            helper.assertTrue(click != null && ("/arenasld run open-own " + mine).equals(click.getValue()),
                "[Open] runs open-own on the player's run: " + (click == null ? null : click.getValue()));
            helper.assertTrue(lines.stream().noneMatch(l -> l.getString().contains(other.getScoreboardName())),
                "another player's run isn't listed");

            helper.assertTrue(run(player, "arenasld run open-own " + mine) == 1, "open-own opens the own run");
            List<RunDetailsPayload> opened = payloads(drain(player), RunDetailsPayload.class);
            helper.assertTrue(opened.size() == 1 && !opened.get(0).staff(), "the player view, no staff numbers");

            for (String id : List.of(theirs, "1764000000000-made-up-run")) {
                helper.assertTrue(run(player, "arenasld run open-own " + id) == 0, "refused: " + id);
                List<Object> sent = drain(player);
                Component refusal = findIn(chat(sent), "message.arenas_ld.run_stats.not_yours");
                helper.assertTrue(refusal != null && id.equals(String.valueOf(arg(refusal, 0)))
                        && payloads(sent, RunDetailsPayload.class).isEmpty(),
                    "the same 'not in your history' for someone else's run and a made-up id: " + id);
            }

            helper.assertTrue(run(player, "arenasld run history") == -1, "players can't use the staff history");
            CommandSourceStack staff = player.createCommandSourceStack().withPermission(2);
            // (The player filter takes a game profile, which the test server has no cache for: the full list.)
            helper.assertTrue(run(staff, "arenasld run history") >= 1, "staff history lists");
            Component staffOpen = findIn(chat(drain(player)), "message.arenas_ld.run_stats.open");
            helper.assertTrue(staffOpen != null && staffOpen.getStyle().getClickEvent().getValue().startsWith("/arenasld run open ")
                    && !staffOpen.getStyle().getClickEvent().getValue().contains("open-own"),
                "staff history still links run open");
            helper.assertTrue(run(staff, "arenasld run open " + mine) == 1, "staff open");
            opened = payloads(drain(player), RunDetailsPayload.class);
            helper.assertTrue(opened.size() == 1 && opened.get(0).staff(), "run open is the staff view");
        } catch (RuntimeException | Error e) {
            removeAll(helper, made);
            throw e;
        }
        // Out of the memory cache: open-own reads the run file (written off the server thread) and opens it later.
        ServerPlayer viewer = player;
        String runId = mine;
        helper.runAfterDelay(20, () -> {
            try {
                Field recentField = RunRecords.class.getDeclaredField("RECENT");
                recentField.setAccessible(true);
                ((Map<?, ?>) recentField.get(null)).remove(runId);
            } catch (ReflectiveOperationException e) {
                removeAll(helper, made);
                throw new IllegalStateException(e);
            }
            drain(viewer);
            if (run(viewer, "arenasld run open-own " + runId) != 1) {
                removeAll(helper, made);
                helper.fail("open-own refused a run that is only in its file");
                return;
            }
            List<Object> later = new ArrayList<>();
            whenTrue(helper, 100, () -> {
                later.addAll(drain(viewer));
                return !payloads(later, RunDetailsPayload.class).isEmpty()
                    || findIn(chat(later), "message.arenas_ld.run_stats.unreadable") != null;
            }, "the run read from its file", () -> {
                try {
                    List<RunDetailsPayload> opened = payloads(later, RunDetailsPayload.class);
                    helper.assertTrue(opened.size() == 1 && !opened.get(0).staff(), "opened from the file, player view: "
                        + chat(later));
                } finally {
                    removeAll(helper, made);
                }
                helper.succeed();
            });
        });
    }

    // ── difficulty card data ─────────────────────────────────────────────────

    /**
     * The difficulty card's data: a tier summary reads the run level from a {@code level_N} loot table (-1 without),
     * hiding the health drops the per-player part too; old RunSettings saves show the health line; the
     * {@code tier_health} command flips it and the dungeon snapshot carries it and the "mob HP per extra player"; the
     * raid snapshot carries a summary for every tier with its per-player HP, through the packet codec.
     */
    public static void tierCardData(GameTestHelper helper) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            ServerPlayer player = helper.makeMockServerPlayerInLevel();
            try {
                TierConfig leveled = new TierConfig(2.5, 1.5, "arenas_ld:dungeon/level_40", 600, true, 0, 0, List.of());
                TierSummary summary = TierSummary.of(leveled, 0.25);
                helper.assertTrue(summary.healthMultiplier() == 2.5 && summary.damageMultiplier() == 1.5
                        && summary.timeSeconds() == 600 && summary.runLevel() == 40 && summary.hpPerPlayer() == 0.25,
                    "the tier's numbers and its run level: " + summary);
                helper.assertTrue(TierSummary.of(new TierConfig(1, 1, "minecraft:chests/simple_dungeon", 0, true, 0, 0,
                    List.of()), -1).runLevel() == -1, "no level_N table: no run level");
                TierSummary hidden = summary.withoutHealth();
                helper.assertTrue(!hidden.showsHealth() && hidden.hpPerPlayer() == 0 && hidden.runLevel() == 40,
                    "hiding the health drops the per-player part, the rest stays");

                CompoundTag old = new CompoundTag();
                old.putString("rentalMode", RunSettings.REQUIRED);
                old.putDouble("baseLootRolls", 2.0);
                RunSettings loaded = RunSettings.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow();
                helper.assertTrue(loaded.rentalRequired() && loaded.baseLootRolls() == 2.0 && loaded.showTierHealth(),
                    "a save from before 4.47.0 keeps its settings and shows the health line: " + loaded);

                DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_pxcard_" + suffix());
                helper.assertTrue(ActivityRegistry.changeId(dungeon, id.toString()) == null, "test id set");
                CommandSourceStack staff = server.createCommandSourceStack().withPermission(4).withSuppressedOutput();
                helper.assertTrue(run(staff, "arenasld activity settings " + id + " tier_health hide") > 0, "hide command");
                helper.assertTrue(!RunSettings.of(dungeon).showTierHealth(), "the health line is hidden");
                helper.assertTrue(dungeon.setHpScalePerPlayer(0.2), "mob HP per extra player set");
                var registries = level.registryAccess();
                var buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
                net.ledok.arenas_ld.dungeon.screen.DungeonControllerData.STREAM_CODEC.encode(buf, dungeon.getScreenOpeningData(player));
                var dungeonBack = net.ledok.arenas_ld.dungeon.screen.DungeonControllerData.STREAM_CODEC.decode(buf);
                helper.assertTrue(!dungeonBack.runSettings().showTierHealth() && dungeonBack.hpScalePerPlayer() == 0.2,
                    "the dungeon snapshot carries the hidden line and the per-player HP");
                helper.assertTrue(run(staff, "arenasld activity settings " + id + " tier_health show") > 0
                    && RunSettings.of(dungeon).showTierHealth(), "show turns it back on");

                RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
                buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
                RaidControllerData.STREAM_CODEC.encode(buf, raid.getScreenOpeningData(player));
                RaidControllerData raidBack = RaidControllerData.STREAM_CODEC.decode(buf);
                for (DifficultyTier tier : DifficultyTier.values()) {
                    TierSummary sent = raidBack.tierSummaries().get(tier);
                    var config = raid.getTierConfig(tier);
                    helper.assertTrue(sent != null && sent.healthMultiplier() == config.healthMultiplier()
                            && sent.hpPerPlayer() == config.hpScalePerPlayer()
                            && sent.timeSeconds() == config.raidTimeSeconds(),
                        "the raid snapshot's " + tier + " summary: " + sent);
                }
            } finally {
                server.getPlayerList().remove(player);
            }
            helper.succeed();
        });
    }

    // ── lobby notices and the queue badge ────────────────────────────────────

    private static void registerGateOnce() {
        if (gateRegistered) {
            return;
        }
        gateRegistered = true;
        ArenasApi.registerEntryGate((player, activity, difficulty) ->
            activity.getPath().startsWith("gt_pxgate_") && GATED.contains(player.getUUID()) ? Component.literal("Lv 30+") : null);
    }

    /**
     * Lobby notices: a refused Start (entry gate) reaches every member's lobby footer as an error next to the chat
     * line, a rental-only Ready refusal only the player who clicked, and a notice for one lobby never reaches another
     * lobby on the same controller.
     */
    public static void lobbyNotices(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        registerGateOnce();
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ResourceLocation id = ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_pxgate_" + suffix());
                helper.assertTrue(ActivityRegistry.changeId(dungeon, id.toString()) == null, "test id set");
                ServerPlayer owner = join(helper, moddedClient, made);
                ServerPlayer mate = join(helper, moddedClient, made);
                ServerPlayer stranger = join(helper, moddedClient, made);
                UUID lobbyId = dungeon.createLobby(owner).orElseThrow();
                UUID otherLobby = dungeon.createLobby(stranger).orElseThrow();
                helper.assertTrue(dungeon.joinLobby(mate, lobbyId), "the mate joins");
                dungeon.toggleReady(owner);
                dungeon.toggleReady(mate);
                GATED.add(mate.getUUID());
                for (ServerPlayer p : made) {
                    drain(p);
                }
                helper.assertTrue(dungeon.startRun(owner).isEmpty(), "the gate refuses the start");
                for (ServerPlayer member : List.of(owner, mate)) {
                    List<Object> sent = drain(member);
                    List<LobbyNoticePayload> notices = payloads(sent, LobbyNoticePayload.class);
                    helper.assertTrue(notices.size() == 1 && notices.get(0).lobbyId().equals(lobbyId)
                            && notices.get(0).severity() == LobbyNoticePayload.Severity.ERROR
                            && notices.get(0).message().getString().contains("Lv 30+"),
                        "each member's footer gets the refusal as an error: " + notices);
                    String text = notices.get(0).message().getString();
                    helper.assertTrue(chat(sent).stream().anyMatch(l -> l.getString().equals(text)),
                        "and the same chat line as before: " + chat(sent));
                }
                helper.assertTrue(payloads(drain(stranger), LobbyNoticePayload.class).isEmpty(),
                    "the other lobby on the controller gets nothing");
                GATED.remove(mate.getUUID());

                // Rental kits only: Ready without a pick is refused, told to that player only.
                dungeon.setRunSettings(new RunSettings(RunSettings.REQUIRED, -1));
                dungeon.toggleReady(mate); // ready → unready is always allowed
                drain(owner);
                drain(mate);
                helper.assertFalse(dungeon.toggleReady(mate), "Ready without a rental pick is refused");
                List<LobbyNoticePayload> pick = payloads(drain(mate), LobbyNoticePayload.class);
                helper.assertTrue(pick.size() == 1 && pick.get(0).lobbyId().equals(lobbyId)
                        && isKey(pick.get(0).message(), "message.arenas_ld.rental.pick_first")
                        && pick.get(0).severity() == LobbyNoticePayload.Severity.ERROR,
                    "the footer says to pick a rental first: " + pick);
                helper.assertTrue(payloads(drain(owner), LobbyNoticePayload.class).isEmpty(), "the owner isn't told");
                helper.assertTrue(otherLobby != null, "two lobbies on the controller");

                // The payload's own codec: an unknown severity byte reads as an error.
                var buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), helper.getLevel().registryAccess());
                var notice = new LobbyNoticePayload(lobbyId, Component.literal("x"), LobbyNoticePayload.Severity.WARN);
                LobbyNoticePayload.STREAM_CODEC.encode(buf, notice);
                helper.assertTrue(LobbyNoticePayload.STREAM_CODEC.decode(buf).equals(notice), "notice round trip");
            } finally {
                GATED.clear();
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    /**
     * Queue badge: two queued lobbies (no instance) are #1 and #2 on the controller, on their badges and in the
     * "queued" footer notice; once an instance is free the front lobby holds priority with a deadline (the other has
     * none) and gets the instance-free notice without the chat's [Start]; alone in the queue its turn has no deadline.
     * The raid controller numbers its queue the same way.
     */
    public static void queueBadge(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.setBlock(DBS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            List<ServerPlayer> made = new ArrayList<>();
            ServerPlayer first;
            ServerPlayer second;
            UUID a;
            UUID b;
            try {
                helper.assertTrue(ActivityRegistry.changeId(dungeon, "arenas_ld:gt_pxqueue_" + suffix()) == null, "test id set");
                first = join(helper, moddedClient, made);
                second = join(helper, moddedClient, made);
                a = dungeon.createLobby(first).orElseThrow();
                b = dungeon.createLobby(second).orElseThrow();
                dungeon.toggleReady(first);
                dungeon.toggleReady(second);
                drain(first);
                drain(second);
                helper.assertTrue(dungeon.startRun(first).isEmpty() && dungeon.startRun(second).isEmpty(), "both queue");
                List<LobbyNoticePayload> queued = payloads(drain(first), LobbyNoticePayload.class);
                helper.assertTrue(queued.size() == 1 && queued.get(0).lobbyId().equals(a)
                        && queued.get(0).severity() == LobbyNoticePayload.Severity.INFO
                        && isKey(queued.get(0).message(), "message.arenas_ld.lobby.queued")
                        && "1".equals(String.valueOf(arg(queued.get(0).message(), 0))),
                    "the queued line in the footer, info: " + queued);
                List<LobbyNoticePayload> second2 = payloads(drain(second), LobbyNoticePayload.class);
                helper.assertTrue(second2.size() == 1 && second2.get(0).lobbyId().equals(b)
                    && "2".equals(String.valueOf(arg(second2.get(0).message(), 0))), "the second lobby is #2: " + second2);
                helper.assertTrue(dungeon.queuePlace(a) == 1 && dungeon.queuePlace(b) == 2
                        && dungeon.queuePlace(UUID.randomUUID()) == 0, "places 1 and 2, 0 when not queued");
                helper.assertTrue(dungeon.priorityDeadlineTick(a) == -1 && dungeon.priorityDeadlineTick(b) == -1,
                    "no free instance: nobody's turn");

                // Raid: the same numbering.
                ServerPlayer r1 = join(helper, moddedClient, made);
                ServerPlayer r2 = join(helper, moddedClient, made);
                helper.assertTrue(raid.createLobby(r1) && raid.createLobby(r2), "raid lobbies made");
                raid.toggleReady(r1);
                raid.toggleReady(r2);
                raid.startRaid(r1);
                raid.startRaid(r2);
                UUID ra = raid.getLobbyByMember(r1.getUUID()).lobbyId();
                UUID rb = raid.getLobbyByMember(r2.getUUID()).lobbyId();
                helper.assertTrue(raid.queuePlace(ra) == 1 && raid.queuePlace(rb) == 2 && raid.priorityDeadlineTick(ra) == -1,
                    "raid queue places 1 and 2");
            } catch (RuntimeException | Error e) {
                removeAll(helper, made);
                throw e;
            }
            // The badge goes out on the next half-second read.
            List<Object> firstSent = new ArrayList<>();
            List<Object> secondSent = new ArrayList<>();
            whenTrue(helper, 30, () -> {
                firstSent.addAll(drain(first));
                secondSent.addAll(drain(second));
                return !payloads(firstSent, LobbyBadgePayload.class).isEmpty() && !payloads(secondSent, LobbyBadgePayload.class).isEmpty();
            }, "both badges", () -> {
                try {
                    LobbyBadgePayload badgeA = payloads(firstSent, LobbyBadgePayload.class).getLast();
                    LobbyBadgePayload badgeB = payloads(secondSent, LobbyBadgePayload.class).getLast();
                    helper.assertTrue(badgeA.inLobby() && badgeA.queuePlace() == 1 && !badgeA.isTurn(), "badge A: #1 " + badgeA);
                    helper.assertTrue(badgeB.queuePlace() == 2 && !badgeB.isTurn(), "badge B: #2 " + badgeB);
                    var buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
                    LobbyBadgePayload.STREAM_CODEC.encode(buf, badgeA);
                    helper.assertTrue(LobbyBadgePayload.STREAM_CODEC.decode(buf).equals(badgeA), "badge round trip");
                    // An instance comes free: the front lobby's turn (the controller only tells it, never auto-starts).
                    helper.assertTrue(dungeon.addInstance(helper.absolutePos(DBS), level.dimension()), "instance added");
                } catch (RuntimeException | Error e) {
                    removeAll(helper, made);
                    throw e;
                }
                List<Object> turnSent = new ArrayList<>();
                whenTrue(helper, 40, () -> {
                    turnSent.addAll(drain(first));
                    return dungeon.priorityDeadlineTick(a) > 0 && payloads(turnSent, LobbyBadgePayload.class).stream()
                        .anyMatch(LobbyBadgePayload::isTurn);
                }, "the front lobby's turn on its badge", () -> {
                    try {
                        long deadline = dungeon.priorityDeadlineTick(a);
                        helper.assertTrue(deadline > level.getGameTime() && deadline <= level.getGameTime() + 400,
                            "a 20 s turn: " + deadline + " at " + level.getGameTime());
                        helper.assertTrue(dungeon.priorityDeadlineTick(b) == -1, "the second lobby waits");
                        LobbyBadgePayload turn = payloads(turnSent, LobbyBadgePayload.class).getLast();
                        helper.assertTrue(turn.turnDeadlineTick() == deadline, "the badge carries the deadline: " + turn);
                        List<LobbyNoticePayload> free = payloads(turnSent, LobbyNoticePayload.class);
                        helper.assertTrue(free.size() == 1 && isKey(free.get(0).message(), "message.arenas_ld.lobby.instance_free")
                                && free.get(0).message().getSiblings().isEmpty()
                                && free.get(0).severity() == LobbyNoticePayload.Severity.INFO,
                            "the footer's instance-free line, without [Start]: " + free);
                        helper.assertTrue(payloads(drain(second), LobbyNoticePayload.class).isEmpty(),
                            "the waiting lobby isn't told the instance is free");
                        helper.assertTrue(dungeon.leaveLobby(second), "the second lobby goes");
                        helper.assertTrue(dungeon.priorityDeadlineTick(a) == 0, "alone in the queue: a turn without a deadline");
                    } finally {
                        removeAll(helper, made);
                    }
                    helper.succeed();
                });
            });
        });
    }

    // ── leaderboard placement ────────────────────────────────────────────────

    /**
     * Leaderboard placement: a first entry, a new best and a slower win read "#N", "New best! #N" and "Your best: #N";
     * a teammate recorded later in the same win can push someone off the top 10 (then no gold part). The dungeon and
     * raid controllers return the placements ranked on the final board; a lost raid returns none.
     */
    public static void leaderboardPlacement(GameTestHelper helper) {
        List<LeaderboardEntry> board = new ArrayList<>();
        LeaderboardPlacement first = LeaderboardPlacement.record(board, new LeaderboardEntry("A", 100, 0L), 10);
        Component placed = first.describe(DifficultyTier.HARD);
        helper.assertTrue(first.rank() == 1 && first.previousTime() == -1 && isKey(placed, "message.arenas_ld.leaderboard.placed")
                && "1".equals(String.valueOf(arg(placed, 0))) && isKey(arg(placed, 1), "gui.arenas_ld.lobby.tier.hard"),
            "a first entry: #1 on Hard: " + placed);
        LeaderboardPlacement faster = LeaderboardPlacement.record(board, new LeaderboardEntry("A", 90, 0L), 10);
        helper.assertTrue(faster.improved() && isKey(faster.describe(DifficultyTier.HARD), "message.arenas_ld.leaderboard.new_best")
            && board.size() == 1 && board.get(0).timeSeconds() == 90, "a faster win: new best, one entry");
        LeaderboardPlacement slower = LeaderboardPlacement.record(board, new LeaderboardEntry("A", 120, 0L), 10);
        helper.assertTrue(!slower.improved() && slower.rank() == 1 && isKey(slower.describe(DifficultyTier.HARD),
            "message.arenas_ld.leaderboard.held") && board.get(0).timeSeconds() == 90, "a slower win: your best stands");
        LeaderboardPlacement same = LeaderboardPlacement.record(board, new LeaderboardEntry("A", 90, 0L), 10);
        helper.assertTrue(!same.improved() && isKey(same.describe(DifficultyTier.HARD), "message.arenas_ld.leaderboard.held"),
            "the same time isn't a new best");

        List<LeaderboardEntry> full = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            LeaderboardPlacement.record(full, new LeaderboardEntry("P" + i, i * 10, 0L), 10);
        }
        LeaderboardPlacement x = LeaderboardPlacement.record(full, new LeaderboardEntry("X", 95, 0L), 10);
        LeaderboardPlacement y = LeaderboardPlacement.record(full, new LeaderboardEntry("Y", 92, 0L), 10);
        helper.assertTrue(x.rank() == 10 && full.size() == 10, "X made #10 when recorded");
        helper.assertTrue(x.rankedOn(full, "X").describe(DifficultyTier.NORMAL) == null && y.rankedOn(full, "Y").rank() == 10,
            "pushed off by a teammate in the same win: no gold part; the teammate is #10");

        helper.setBlock(DUNGEON, BlockRegistry.DUNGEON_CONTROLLER_BLOCK);
        helper.setBlock(RAID, BlockRegistry.RAID_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            DungeonControllerBlockEntity dungeon = helper.getBlockEntity(DUNGEON);
            LeaderboardPlacement d1 = dungeon.addLeaderboardEntry(DifficultyTier.HARD, new LeaderboardEntry("D1", 200, 0L));
            LeaderboardPlacement d2 = dungeon.addLeaderboardEntry(DifficultyTier.HARD, new LeaderboardEntry("D2", 150, 0L));
            helper.assertTrue(d1.rank() == 1 && dungeon.finalPlacement(DifficultyTier.HARD, "D1", d1).rank() == 2
                    && d2.rank() == 1, "the dungeon ranks on the final board: D1 #2 after D2's faster time");

            RaidControllerBlockEntity raid = helper.getBlockEntity(RAID);
            var key = new net.ledok.arenas_ld.activity.InstanceKey(level.dimension(), helper.absolutePos(new BlockPos(7, 1, 7)));
            Map<String, LeaderboardPlacement> won = raid.onRaidEnded(key, true, RaidDifficulty.HARD, List.of("R1", "R2"), 300);
            helper.assertTrue(won.size() == 2 && won.get("R1").rank() >= 1 && won.get("R2").rank() >= 1
                    && won.get("R1").rank() != won.get("R2").rank(), "a raid win places each winner: " + won);
            helper.assertTrue(raid.onRaidEnded(key, false, RaidDifficulty.HARD, List.of("R3"), 100).isEmpty(),
                "a lost raid places nobody");
            helper.succeed();
        });
    }

    // ── Rewards tab loot ─────────────────────────────────────────────────────

    /**
     * Rewards tab icons: a finished run's loot is on the viewer's own row only (staff: every row; a duel: none), it
     * survives the packet codec, and a live run's details carry no loot until the run is over.
     */
    public static void rewardsLoot(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        var registries = level.registryAccess();
        RunRecord record = new RunRecord();
        record.type = "dungeon";
        record.activityName = "PX";
        UUID meId = UUID.randomUUID();
        UUID mateId = UUID.randomUUID();
        for (UUID uuid : List.of(meId, mateId)) {
            RunRecord.Player p = new RunRecord.Player();
            p.uuid = uuid.toString();
            p.name = "px_" + uuid.toString().substring(0, 4);
            p.state = "won";
            p.loot.add("3x minecraft:diamond");
            p.loot.add("1x minecraft:iron_ingot");
            record.players.add(p);
        }
        var own = RunDetails.fromRecord(record, false, true, registries, meId);
        helper.assertTrue(loot(own, meId).size() == 2 && loot(own, mateId).isEmpty(), "own loot only on the own row");
        var staffView = RunDetails.fromRecord(record, true, true, registries, meId);
        helper.assertTrue(loot(staffView, meId).size() == 2 && loot(staffView, mateId).size() == 2, "staff see every row's loot");
        helper.assertTrue(loot(RunDetails.fromRecord(record, false, true, registries), meId).isEmpty(),
            "no viewer, not staff: nobody's loot");
        var buf = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        RunDetailsPayload.STREAM_CODEC.encode(buf, own);
        helper.assertTrue(loot(RunDetailsPayload.STREAM_CODEC.decode(buf), meId).equals(List.of("3x minecraft:diamond",
            "1x minecraft:iron_ingot")), "the loot comes through the codec");
        record.type = "duel";
        helper.assertTrue(loot(RunDetails.fromRecord(record, true, true, registries, meId), meId).isEmpty(), "a duel shows no loot");

        List<ServerPlayer> made = new ArrayList<>();
        RunStats stats = null;
        try {
            ServerPlayer me = join(helper, moddedClient, made);
            ServerPlayer mate = join(helper, moddedClient, made);
            stats = looseRun(helper, List.of(me, mate));
            RunStats.onLoot(stats, me.getUUID(), List.of(new ItemStack(Items.DIAMOND, 3)));
            RunStats.onLoot(stats, mate.getUUID(), List.of(new ItemStack(Items.EMERALD, 2)));
            RunDetails.open(me, stats, false);
            List<RunDetailsPayload> live = payloads(drain(me), RunDetailsPayload.class);
            helper.assertTrue(live.size() == 1 && !live.get(0).over() && loot(live.get(0), me.getUUID()).isEmpty(),
                "a live run's details carry no loot");
            stats.end(server);
            RunDetails.open(me, stats, false);
            List<RunDetailsPayload> ended = payloads(drain(me), RunDetailsPayload.class);
            helper.assertTrue(ended.size() == 1 && ended.get(0).over()
                    && loot(ended.get(0), me.getUUID()).equals(List.of("3x minecraft:diamond"))
                    && loot(ended.get(0), mate.getUUID()).isEmpty(),
                "over: the own loot shows, the mate's doesn't: " + (ended.isEmpty() ? "none" : ended.get(0).rows()));
            RunDetails.open(me, stats, true);
            List<RunDetailsPayload> staffEnded = payloads(drain(me), RunDetailsPayload.class);
            helper.assertTrue(staffEnded.size() == 1 && loot(staffEnded.get(0), mate.getUUID()).equals(List.of("2x minecraft:emerald")),
                "staff see the mate's loot too");
        } finally {
            if (stats != null) {
                stats.discard(server);
            }
            removeAll(helper, made);
        }
        helper.succeed();
    }

    private static List<String> loot(RunDetailsPayload payload, UUID player) {
        return payload.rows().stream().filter(r -> player.equals(r.uuid())).findFirst()
            .map(RunDetailsPayload.Row::loot).orElse(List.of());
    }

    // ── run briefing ─────────────────────────────────────────────────────────

    /**
     * Run briefing: the line has the details key (a keybind, so the client shows its own binding) only where run
     * details work, the real death penalty in seconds for the run type, the hardcore part only for hardcore, and is sent
     * on a player's first {@code run_briefing_runs} runs of each type only (none for an uncounted run, none at 0).
     */
    public static void runBriefing(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        Component dungeon = RunBriefing.line(PlayerStatsStore.Mode.DUNGEON, 600, false, true);
        Component details = find(dungeon, "message.arenas_ld.briefing.details");
        helper.assertTrue(details != null && arg(details, 0) instanceof Component key
                && key.getContents() instanceof KeybindContents keybind && keybind.getName().equals("key.arenas_ld.run_details"),
            "the details key as a keybind: " + dungeon);
        Component penalty = find(dungeon, "message.arenas_ld.briefing.penalty.dungeon");
        helper.assertTrue(penalty != null && "30".equals(String.valueOf(arg(penalty, 0)))
                && find(dungeon, "message.arenas_ld.briefing.exit") != null
                && find(dungeon, "message.arenas_ld.briefing.hardcore") == null,
            "/exit, 30 s off the dungeon timer, no hardcore part: " + dungeon);
        Component raid = RunBriefing.line(PlayerStatsStore.Mode.RAID, 0, true, false);
        helper.assertTrue(find(raid, "message.arenas_ld.briefing.details") == null
                && find(raid, "message.arenas_ld.briefing.penalty.raid") == null
                && find(raid, "message.arenas_ld.briefing.hardcore") != null,
            "no timer, no details: neither part; hardcore shows: " + raid);
        Component arena = RunBriefing.line(PlayerStatsStore.Mode.ARENA, 300, false, false);
        Component arenaPenalty = find(arena, "message.arenas_ld.briefing.penalty.arena");
        helper.assertTrue(arenaPenalty != null && "15".equals(String.valueOf(arg(arenaPenalty, 0))), "the wave timer part: " + arena);

        MinecraftServer server = helper.getLevel().getServer();
        var config = net.ledok.arenas_ld.config.ArenasLdConfig.getInstance();
        int limit = config.run_briefing_runs;
        List<ServerPlayer> made = new ArrayList<>();
        try {
            config.run_briefing_runs = 3;
            ServerPlayer player = join(helper, moddedClient, made);
            PlayerStatsStore store = PlayerStatsStore.get(server);
            RunBriefing.maybeSend(player, PlayerStatsStore.Mode.DUNGEON, 600, false, true);
            helper.assertTrue(findIn(chat(drain(player)), "message.arenas_ld.briefing.title") == null,
                "an uncounted run (practice): no line");
            for (int run = 1; run <= 4; run++) {
                store.recordRunStart(player.getUUID(), PlayerStatsStore.Mode.DUNGEON);
                RunBriefing.maybeSend(player, PlayerStatsStore.Mode.DUNGEON, 600, false, true);
                boolean sent = findIn(chat(drain(player)), "message.arenas_ld.briefing.title") != null;
                helper.assertTrue(sent == (run <= 3), "dungeon run " + run + ": line " + (run <= 3 ? "sent" : "not sent"));
            }
            store.recordRunStart(player.getUUID(), PlayerStatsStore.Mode.RAID);
            RunBriefing.maybeSend(player, PlayerStatsStore.Mode.RAID, 400, false, true);
            helper.assertTrue(findIn(chat(drain(player)), "message.arenas_ld.briefing.penalty.raid") != null,
                "the first raid still gets the raid version");

            config.run_briefing_runs = 0;
            ServerPlayer fresh = join(helper, moddedClient, made);
            store.recordRunStart(fresh.getUUID(), PlayerStatsStore.Mode.DUNGEON);
            RunBriefing.maybeSend(fresh, PlayerStatsStore.Mode.DUNGEON, 600, false, true);
            helper.assertTrue(findIn(chat(drain(fresh)), "message.arenas_ld.briefing.title") == null, "run_briefing_runs 0: off");
        } finally {
            config.run_briefing_runs = limit;
            removeAll(helper, made);
        }
        helper.succeed();
    }
}
