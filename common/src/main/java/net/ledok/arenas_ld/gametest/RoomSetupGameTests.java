package net.ledok.arenas_ld.gametest;

import com.mojang.authlib.GameProfile;
import net.ledok.arenas_ld.activity.AdminLog;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.packet.MobSpawnerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomControllerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomSetNamePayload;
import net.ledok.arenas_ld.dungeon.packet.RoomSetObjectivePayload;
import net.ledok.arenas_ld.dungeon.packet.RoomSetRewardPayload;
import net.ledok.arenas_ld.dungeon.packet.SpawnerSetBasicsPayload;
import net.ledok.arenas_ld.dungeon.packet.UpdateMobSpawnerEntityDefPayload;
import net.ledok.arenas_ld.dungeon.room.RoomEffectData;
import net.ledok.arenas_ld.dungeon.room.RoomObjectiveConfig;
import net.ledok.arenas_ld.dungeon.room.RoomRewardConfig;
import net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerScreenHandler;
import net.ledok.arenas_ld.dungeon.screen.MobSpawnerScreenHandler;
import net.ledok.arenas_ld.dungeon.screen.RoomControllerData;
import net.ledok.arenas_ld.dungeon.screen.RoomControllerScreenHandler;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.networking.ModPackets;
import net.ledok.arenas_ld.packet.SummonDataPayloads;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.raid.screen.RaidBossSpawnerScreenHandler;
import net.ledok.arenas_ld.registry.BlockRegistry;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.registry.ItemRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Faster room setup, phase 1 (4.48.0): the one builder gate ({@code BuilderAccess}: ops only, any distance, never
 * loads a chunk), remote room/spawner screens, snapshots only to ops who watch the block, the mob spawner's
 * Apply that keeps tool-placed positions, and the Dungeon Tool's action-bar feedback naming the room. Payloads go
 * through the real server receivers ({@link ArenasNetwork#dispatchServer}). Shared by the Fabric and NeoForge
 * holders.
 */
public final class RoomSetupGameTests {
    private static final BlockPos ROOM = new BlockPos(1, 1, 1);
    private static final BlockPos SPAWNER = new BlockPos(3, 1, 1);
    private static final BlockPos BOSS = new BlockPos(5, 1, 1);
    private static final BlockPos RAID_BOSS = new BlockPos(7, 1, 1);

    private RoomSetupGameTests() {
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** A survival player on an in-memory connection whose sent packets the test reads with {@link #drain}. */
    static ServerPlayer join(GameTestHelper helper, Consumer<ServerPlayer> moddedClient, List<ServerPlayer> made) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "ald_rs_" + suffix()), false);
        ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        made.add(player);
        moddedClient.accept(player);
        player.setGameMode(GameType.SURVIVAL);
        BlockPos at = helper.absolutePos(new BlockPos(2, 1, 4));
        player.teleportTo(level, at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0f, 0f);
        drain(player);
        return player;
    }

    /** Level 2, by hand: the game test server makes ops level 0. */
    static void op(ServerPlayer player) {
        player.server.getPlayerList().getOps().add(new ServerOpListEntry(player.getGameProfile(), 2, false));
    }

    static void removeAll(GameTestHelper helper, List<ServerPlayer> made) {
        MinecraftServer server = helper.getLevel().getServer();
        for (ServerPlayer player : made) {
            server.getPlayerList().getOps().remove(player.getGameProfile());
            player.closeContainer();
            server.getPlayerList().remove(player);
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

    /** Everything sent to {@code player} since the last call (the in-memory channel keeps packet objects). */
    static List<Object> drain(ServerPlayer player) {
        Connection connection = (Connection) fieldOfType(player.connection, Connection.class);
        var channel = connection == null ? null : (io.netty.channel.embedded.EmbeddedChannel) fieldOfType(connection,
            io.netty.channel.Channel.class);
        List<Object> out = new ArrayList<>();
        if (channel == null) {
            return out;
        }
        // Packets written while flushing was suspended (chunk sending, teleports) sit in the channel unflushed.
        connection.flushChannel();
        Object message;
        while ((message = channel.outboundMessages().poll()) != null) {
            out.add(message);
        }
        return out;
    }

    static <T extends CustomPacketPayload> List<T> payloads(List<Object> sent, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Object packet : sent) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && type.isInstance(custom.payload())) {
                out.add(type.cast(custom.payload()));
            }
        }
        return out;
    }

    /** System messages sent, chat ({@code overlay} false) or action bar ({@code overlay} true). */
    static List<Component> messages(List<Object> sent, boolean overlay) {
        List<Component> out = new ArrayList<>();
        for (Object packet : sent) {
            if (packet instanceof ClientboundSystemChatPacket chat && chat.overlay() == overlay) {
                out.add(chat.content());
            }
        }
        return out;
    }

    /** Whether {@code component} is, or holds in its arguments and siblings, the translation {@code key}. */
    static boolean hasKey(@Nullable Component component, String key) {
        if (component == null) {
            return false;
        }
        if (component.getContents() instanceof TranslatableContents t) {
            if (t.getKey().equals(key)) {
                return true;
            }
            for (Object arg : t.getArgs()) {
                if (arg instanceof Component c && hasKey(c, key)) {
                    return true;
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            if (hasKey(sibling, key)) {
                return true;
            }
        }
        return false;
    }

    static boolean anyKey(List<Component> lines, String key) {
        return lines.stream().anyMatch(line -> hasKey(line, key));
    }

    static String keys(List<Component> lines) {
        return lines.stream().map(line -> line.getContents() instanceof TranslatableContents t ? t.getKey()
            : line.getString()).toList().toString();
    }

    /** The arguments of the first {@code key} translation in {@code lines}, as strings. */
    private static List<String> args(List<Component> lines, String key) {
        for (Component line : lines) {
            if (line.getContents() instanceof TranslatableContents t && t.getKey().equals(key)) {
                List<String> out = new ArrayList<>();
                for (Object arg : t.getArgs()) {
                    out.add(arg instanceof Component c ? c.getString() : String.valueOf(arg));
                }
                return out;
            }
        }
        return List.of();
    }

    private static BlockHitResult hit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
    }

    /** A far position the game test world never loaded: edits there must be refused without loading it. */
    private static BlockPos farAway(GameTestHelper helper) {
        return helper.absolutePos(new BlockPos(1, 1, 1)).offset(160_000 + helper.getLevel().random.nextInt(4096) * 16, 0, 160_000);
    }

    private static boolean chunkLoaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** {@link #waitFor} by wall-clock time: until {@code deadlineNanos} ({@link System#nanoTime}). */
    static void waitForMillis(GameTestHelper helper, long deadlineNanos, BooleanSupplier condition, String what, Runnable then) {
        if (condition.getAsBoolean()) {
            then.run();
        } else if (System.nanoTime() > deadlineNanos) {
            helper.fail("timed out waiting: " + what);
        } else {
            helper.runAfterDelay(1, () -> waitForMillis(helper, deadlineNanos, condition, what, then));
        }
    }

    static void waitFor(GameTestHelper helper, int ticks, BooleanSupplier condition, String what, Runnable then) {
        if (condition.getAsBoolean()) {
            then.run();
        } else if (ticks <= 0) {
            helper.fail("timed out waiting: " + what);
        } else {
            helper.runAfterDelay(1, () -> waitFor(helper, ticks - 1, condition, what, then));
        }
    }

    // ── who may build ────────────────────────────────────────────────────────

    /**
     * A creative non-op is told "no permission" by the Room Controller, Mob Spawner, Dungeon Boss Spawner and Raid
     * Boss Spawner and gets no screen; their edit and summon-data packets change nothing. An op opens all four.
     */
    public static void builderPermissions(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.setBlock(RAID_BOSS, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                builder.setGameMode(GameType.CREATIVE);
                record Target(BlockPos rel, Block block, Class<? extends AbstractContainerMenu> menu) {
                }
                List<Target> targets = List.of(
                    new Target(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK, RoomControllerScreenHandler.class),
                    new Target(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK, MobSpawnerScreenHandler.class),
                    new Target(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK, DungeonBossSpawnerScreenHandler.class),
                    new Target(RAID_BOSS, BlockRegistry.RAID_BOSS_SPAWNER_BLOCK, RaidBossSpawnerScreenHandler.class));

                for (Target target : targets) {
                    BlockPos pos = helper.absolutePos(target.rel());
                    drain(builder);
                    InteractionResult result = level.getBlockState(pos).useWithoutItem(level, builder, hit(pos));
                    List<Component> chat = messages(drain(builder), false);
                    helper.assertTrue(result == InteractionResult.FAIL, "a creative non-op is refused at " + target.block() + ": " + result);
                    helper.assertTrue(builder.containerMenu == builder.inventoryMenu, "and gets no screen: " + builder.containerMenu);
                    helper.assertTrue(anyKey(chat, "message.arenas_ld.room_controller.no_permission"),
                        "and is told no permission at " + target.block() + ": " + keys(chat));
                }

                RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
                MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
                String nameBefore = room.getRoomName();
                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "gt_not_allowed"), builder);
                helper.assertTrue(room.getRoomName().equals(nameBefore), "a non-op's room edit changes nothing");
                EntityDefinition defBefore = spawner.getEntityDefinition();
                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(spawner.getBlockPos(), "minecraft:zombie", 9, 3,
                    Optional.of(List.of(new BlockPos(1, 0, 0)))), builder);
                ArenasNetwork.dispatchServer(new SummonDataPayloads.Set(spawner.getBlockPos(), "{Glowing:1b}", 50), builder);
                helper.assertTrue(spawner.getEntityDefinition().equals(defBefore),
                    "a non-op's spawner and summon-data edits change nothing: " + spawner.getEntityDefinition());
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(room.getBlockPos()), builder);
                helper.assertTrue(builder.containerMenu == builder.inventoryMenu, "a non-op opens no editor by packet");

                op(builder);
                for (Target target : targets) {
                    BlockPos pos = helper.absolutePos(target.rel());
                    InteractionResult result = level.getBlockState(pos).useWithoutItem(level, builder, hit(pos));
                    helper.assertTrue(result.consumesAction() && target.menu().isInstance(builder.containerMenu),
                        "an op opens " + target.block() + ": " + result + " / " + builder.containerMenu);
                    builder.closeContainer();
                }
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── remote edits ─────────────────────────────────────────────────────────

    /**
     * An op far from the room opens its screen by packet (the Dungeon Tool's and boss spawner's gear buttons), the
     * screen stays open out of reach, and name, objective and reward saves apply. The objective save keeps the
     * protect position and goal zone set in-world and clamps the rest; the reward save is sanitized; the edits land
     * in the admin change log under the op's name. A boss spawner's room list shows the new name.
     */
    public static void remoteRoomEdits(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            List<ServerPlayer> made = new ArrayList<>();
            AtomicReference<List<AdminLog.Entry>> read = new AtomicReference<>();
            String opName;
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                opName = builder.getGameProfile().getName();
                boss.addRoom(room.getBlockPos());
                room.setProtectPos(room.getBlockPos().offset(2, 0, 2));
                room.setZone(room.getBlockPos().offset(-1, 0, -1), room.getBlockPos().offset(1, 2, 1));
                RoomObjectiveConfig placed = room.getObjective();

                Vec3 home = builder.position();
                builder.setPos(home.x, home.y + 60, home.z); // far out of reach, still in loaded chunks
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(room.getBlockPos()), builder);
                helper.assertTrue(builder.containerMenu instanceof RoomControllerScreenHandler menu
                    && menu.getBlockPos().equals(room.getBlockPos()), "the room screen opens from afar: " + builder.containerMenu);
                helper.assertTrue(builder.containerMenu.stillValid(builder), "and stays open out of reach");

                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "  Ambush hall  "), builder);
                helper.assertTrue(room.getRoomName().equals("Ambush hall"), "the name applies (trimmed): " + room.getRoomName());

                RoomObjectiveConfig sent = new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 99_999, 1,
                    "minecraft:villager", true, Optional.empty(),
                    List.of(new AttributeData("minecraft:generic.max_health", 40.0),
                        new AttributeData("minecraft:generic.armor", Double.NaN)),
                    500, Optional.empty(), Optional.empty(), 9_999);
                ArenasNetwork.dispatchServer(new RoomSetObjectivePayload(room.getBlockPos(), sent), builder);
                RoomObjectiveConfig now = room.getObjective();
                helper.assertTrue(now.type() == RoomObjectiveConfig.Type.SURVIVE && now.protectMobId().equals("minecraft:villager"),
                    "the objective applies: " + now);
                helper.assertTrue(now.protectOffset().equals(placed.protectOffset())
                    && now.zoneCornerA().equals(placed.zoneCornerA()) && now.zoneCornerB().equals(placed.zoneCornerB()),
                    "the in-world protect position and goal zone stay: " + now);
                helper.assertTrue(now.surviveSeconds() == 3600 && now.surviveWaveIntervalSeconds() == 5
                    && now.entryPercent() == 100 && now.maxAliveMobs() == RoomObjectiveConfig.MAX_MOB_CAP
                    && now.protectAttributes().size() == 1, "out-of-range values clamped, NaN attribute dropped: " + now);

                RoomRewardConfig reward = new RoomRewardConfig("  minecraft:chests/simple_dungeon ",
                    List.of(new RoomEffectData("minecraft:speed", 99_999, 50), new RoomEffectData(" ", 10, 1)),
                    -5L, -3, List.of());
                ArenasNetwork.dispatchServer(new RoomSetRewardPayload(room.getBlockPos(), reward), builder);
                RoomRewardConfig saved = room.getRoomReward();
                helper.assertTrue(saved.lootTableId().equals("minecraft:chests/simple_dungeon") && saved.effects().size() == 1
                    && saved.effects().get(0).durationSeconds() == 3600 && saved.effects().get(0).amplifier() == 9
                    && saved.currency() == 0L && saved.skillXp() == 0, "the reward is sanitized: " + saved);

                helper.assertTrue(boss.getScreenOpeningData(builder).roomNames().contains("Ambush hall"),
                    "the boss spawner's room list shows the new name: " + boss.getRoomNames());
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(boss.getBlockPos()), builder);
                helper.assertTrue(builder.containerMenu instanceof DungeonBossSpawnerScreenHandler,
                    "the boss spawner screen opens by packet too: " + builder.containerMenu);
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(boss.getRooms().get(0)), builder);
                helper.assertTrue(builder.containerMenu instanceof RoomControllerScreenHandler,
                    "and its room gear opens the room screen: " + builder.containerMenu);
                AdminLog.read(server, entry -> opName.equals(entry.actor), 20, read::set);
            } catch (RuntimeException e) {
                removeAll(helper, made);
                throw e;
            }
            waitFor(helper, 60, () -> read.get() != null, "the log read", () -> {
                try {
                    List<AdminLog.Entry> entries = read.get();
                    helper.assertTrue(entries.stream().anyMatch(e -> e.via != null
                            && e.via.stream().anyMatch(v -> v.contains("room_set_name"))
                            && e.changes != null && e.changes.stream().anyMatch(c -> c.now() != null && c.now().contains("Ambush hall"))),
                        "the remote rename is in the admin change log: " + describe(entries));
                } finally {
                    removeAll(helper, made);
                }
                helper.succeed();
            });
        });
    }

    // ── never load chunks ────────────────────────────────────────────────────

    /**
     * Edits, menu opens and summon data for a position in an unloaded chunk are refused on the action bar and
     * the chunk stays unloaded. A room whose spawner sits in an unloaded chunk lists it as missing, a boss spawner's
     * unloaded room shows no name, and a screen whose block's chunk is gone closes, all without loading anything.
     */
    public static void unloadedChunksRefused(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            BlockPos far = farAway(helper);
            helper.assertTrue(!chunkLoaded(level, far), "the far chunk starts unloaded");
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                drain(builder);

                ArenasNetwork.dispatchServer(new RoomSetNamePayload(far, "gt_far"), builder);
                List<Component> bar = messages(drain(builder), true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.builder.not_loaded"),
                    "an edit in an unloaded chunk is refused on the action bar: " + keys(bar));
                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(far, "minecraft:zombie", 1, 1, Optional.empty()), builder);
                ArenasNetwork.dispatchServer(new SummonDataPayloads.Set(far, "", 100), builder);
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(far), builder);
                helper.assertTrue(builder.containerMenu == builder.inventoryMenu, "no menu for an unloaded position");
                helper.assertTrue(!chunkLoaded(level, far), "the far chunk was never loaded by the packets");

                room.addSpawner(far);
                RoomControllerData data = room.getSnapshotData();
                helper.assertTrue(data.spawners().stream().anyMatch(s -> s.pos().equals(far) && s.notLoaded() && !s.missing()),
                    "a spawner in an unloaded chunk shows as not loaded, not as a broken link: " + data.spawners());
                helper.assertTrue(room.getScreenOpeningData(builder).spawners().size() == 1, "the opening data too");
                boss.addRoom(far);
                helper.assertTrue(boss.getRoomNames().equals(List.of("")), "an unloaded room has no name: " + boss.getRoomNames());

                RoomControllerScreenHandler stale = new RoomControllerScreenHandler(77, builder.getInventory(),
                    new RoomControllerData(far, List.of(), List.of(), "", List.of(), RoomRewardConfig.EMPTY,
                        RoomObjectiveConfig.DEFAULT, List.of()));
                helper.assertTrue(!stale.stillValid(builder), "a screen whose block's chunk is gone closes");
                helper.assertTrue(!chunkLoaded(level, far), "the far chunk is still not loaded");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── mob spawner Apply ────────────────────────────────────────────────────

    /**
     * Op B has the mob spawner screen open; op A places a spawn position with the Dungeon Tool: B's screen gets the
     * new list. B's Apply without position changes keeps the tool-placed positions; an Apply with positions replaces
     * them; values are clamped (the old full packet too), and the edits reach the admin change log.
     */
    public static void spawnerApplyKeepsToolPositions(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            MinecraftServer server = helper.getLevel().getServer();
            ServerLevel level = helper.getLevel();
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            List<ServerPlayer> made = new ArrayList<>();
            AtomicReference<List<AdminLog.Entry>> read = new AtomicReference<>();
            try {
                ServerPlayer toolUser = join(helper, moddedClient, made);
                ServerPlayer viewer = join(helper, moddedClient, made);
                op(toolUser);
                op(viewer);
                spawner.setEntityDefinition(spawner.getEntityDefinition().withSpawnOffsets(List.of()).withSpawnCount(0));

                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(spawner.getBlockPos()), viewer);
                helper.assertTrue(viewer.containerMenu instanceof MobSpawnerScreenHandler, "the viewer's spawner screen is open");
                drain(viewer);

                ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT
                    .withSource(spawner.getBlockPos(), level.dimension())
                    .withMode(DungeonToolItem.Mode.MOB_SPAWN_POSITION.ordinal()));
                toolUser.setItemInHand(InteractionHand.MAIN_HAND, tool);
                BlockPos floor = helper.absolutePos(new BlockPos(3, 0, 4));
                InteractionResult used = tool.useOn(new UseOnContext(toolUser, InteractionHand.MAIN_HAND, hit(floor)));
                BlockPos placed = floor.above().subtract(spawner.getBlockPos());
                helper.assertTrue(used == InteractionResult.SUCCESS && spawner.getEntityDefinition().spawnOffsets().contains(placed),
                    "the tool placed a spawn position: " + used + " / " + spawner.getEntityDefinition());
                List<MobSpawnerSnapshotPayload> snapshots = payloads(drain(viewer), MobSpawnerSnapshotPayload.class);
                helper.assertTrue(!snapshots.isEmpty() && snapshots.get(snapshots.size() - 1).data().spawnOffsets().contains(placed),
                    "the open screen gets the tool's new position: " + snapshots);

                int count = spawner.getEntityDefinition().spawnCount();
                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(spawner.getBlockPos(), "minecraft:skeleton", count, 2,
                    Optional.empty()), viewer);
                EntityDefinition def = spawner.getEntityDefinition();
                helper.assertTrue(def.mobId().equals("minecraft:skeleton") && def.wave() == 2 && def.spawnCount() == count
                    && def.spawnOffsets().equals(List.of(placed)), "an Apply without position changes keeps the tool's: " + def);
                helper.assertTrue(!payloads(drain(viewer), MobSpawnerSnapshotPayload.class).isEmpty(),
                    "the Apply's result goes back to the open screen");

                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(spawner.getBlockPos(), "minecraft:skeleton", count, 2,
                    Optional.of(List.of())), viewer);
                def = spawner.getEntityDefinition();
                helper.assertTrue(def.spawnOffsets().isEmpty() && def.spawnCount() == count,
                    "a position removed on the screen is gone, the count unchanged: " + def);

                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(spawner.getBlockPos(), "minecraft:zombie", 999, 500,
                    Optional.empty()), viewer);
                def = spawner.getEntityDefinition();
                helper.assertTrue(def.spawnCount() == EntityDefinition.MAX_SPAWN_COUNT && def.wave() == EntityDefinition.MAX_WAVE,
                    "count and wave clamped: " + def);
                ArenasNetwork.dispatchServer(new UpdateMobSpawnerEntityDefPayload(spawner.getBlockPos(), "minecraft:husk", -4, 0,
                    List.of(new BlockPos(0, 1, 0))), viewer);
                def = spawner.getEntityDefinition();
                helper.assertTrue(def.mobId().equals("minecraft:husk") && def.spawnCount() == 0 && def.wave() == 1
                    && def.spawnOffsets().equals(List.of(new BlockPos(0, 1, 0))), "the full update is clamped too: " + def);
                String viewerName = viewer.getGameProfile().getName();
                AdminLog.read(server, entry -> viewerName.equals(entry.actor), 20, read::set);
            } catch (RuntimeException e) {
                removeAll(helper, made);
                throw e;
            }
            waitFor(helper, 60, () -> read.get() != null, "the log read", () -> {
                try {
                    List<AdminLog.Entry> entries = read.get();
                    helper.assertTrue(entries.stream().anyMatch(e -> e.via != null
                            && e.via.stream().anyMatch(v -> v.contains("spawner_set_basics"))
                            && e.changes != null && !e.changes.isEmpty()),
                        "the spawner Apply is in the admin change log with its values: " + describe(entries));
                } finally {
                    removeAll(helper, made);
                }
                helper.succeed();
            });
        });
    }

    static String describe(List<AdminLog.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (AdminLog.Entry e : entries) {
            out.add(e.actor + "/" + e.kind + "/" + e.via + "/" + e.changes);
        }
        return out.toString();
    }

    // ── who gets snapshots ───────────────────────────────────────────────────

    /**
     * Op A has room X's screen open; op B (no screen) renames X: A gets the new data, without the loot-table list
     * (sent once, at open); B and a non-op get no room snapshot. After A closes the screen, A gets none either.
     */
    public static void snapshotsOnlyToWatchers(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer watcher = join(helper, moddedClient, made);
                ServerPlayer editor = join(helper, moddedClient, made);
                ServerPlayer bystander = join(helper, moddedClient, made);
                op(watcher);
                op(editor);
                helper.assertTrue(!room.getScreenOpeningData(watcher).knownLootTableIds().isEmpty(),
                    "the opening data carries the loot table list");

                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(room.getBlockPos()), watcher);
                helper.assertTrue(watcher.containerMenu instanceof RoomControllerScreenHandler, "the watcher's room screen is open");
                drain(watcher);
                drain(editor);
                drain(bystander);

                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "Watched room"), editor);
                List<RoomControllerSnapshotPayload> seen = payloads(drain(watcher), RoomControllerSnapshotPayload.class);
                helper.assertTrue(seen.size() == 1 && seen.get(0).data().roomName().equals("Watched room")
                    && seen.get(0).data().knownLootTableIds().isEmpty(),
                    "the watcher gets the new name without the loot list: " + seen);
                helper.assertTrue(payloads(drain(editor), RoomControllerSnapshotPayload.class).isEmpty(),
                    "the editor without the screen open gets no snapshot");
                helper.assertTrue(payloads(drain(bystander), RoomControllerSnapshotPayload.class).isEmpty(),
                    "a non-op gets no snapshot");

                // The client keeps the list it got at open when a snapshot leaves it out.
                RoomControllerScreenHandler menu = (RoomControllerScreenHandler) watcher.containerMenu;
                List<String> atOpen = menu.getKnownLootTableIds();
                menu.applyData(seen.get(0).data());
                helper.assertTrue(!atOpen.isEmpty() && menu.getKnownLootTableIds().equals(atOpen),
                    "the loot list from the open survives an edit snapshot");

                watcher.closeContainer();
                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "Unwatched room"), editor);
                helper.assertTrue(payloads(drain(watcher), RoomControllerSnapshotPayload.class).isEmpty(),
                    "a closed screen gets no more snapshots");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── tool feedback ────────────────────────────────────────────────────────

    /**
     * Dungeon Tool feedback goes to the action bar and names the room it worked on ("… · Ambush hall"), or the
     * room's coordinates when it has no name.
     */
    public static void toolFeedbackNamesRoom(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                room.setRoomName("Ambush hall");
                ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT
                    .withSource(room.getBlockPos(), level.dimension())
                    .withMode(DungeonToolItem.Mode.RESPAWN_POSITION.ordinal()));
                builder.setItemInHand(InteractionHand.MAIN_HAND, tool);
                drain(builder);

                BlockPos floor = helper.absolutePos(new BlockPos(4, 0, 4));
                tool.useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND, hit(floor)));
                List<Object> sent = drain(builder);
                List<Component> bar = messages(sent, true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.configurator.respawn_pos_added"),
                    "the respawn point feedback is on the action bar: " + keys(bar) + " / chat " + keys(messages(sent, false)));
                helper.assertTrue(args(bar, "message.arenas_ld.dungeon_tool.in_room").contains("Ambush hall"),
                    "and names the room: " + args(bar, "message.arenas_ld.dungeon_tool.in_room"));
                helper.assertTrue(!anyKey(messages(sent, false), "message.arenas_ld.configurator.respawn_pos_added"),
                    "not in chat");

                room.setRoomName("");
                tool.useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND, hit(floor))); // removes it again
                bar = messages(drain(builder), true);
                helper.assertTrue(args(bar, "message.arenas_ld.dungeon_tool.in_room").contains(room.getBlockPos().toShortString()),
                    "an unnamed room is named by its coordinates: " + args(bar, "message.arenas_ld.dungeon_tool.in_room"));
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── tool gate, far sources, link states (review fixes) ──────────────────

    /**
     * The Dungeon Tool uses the editors' gate (a creative non-op's click does nothing), never loads the chunk of
     * its stored source (a far source is "not loaded" and stays selected, in position and copy modes), the room
     * screen tells a far spawner ("not loaded") from a broken link ("missing"), and a refused remote open keeps the
     * boss spawner screen that asked.
     */
    public static void toolGateAndFarSources(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            BlockPos far = farAway(helper);
            helper.assertTrue(!chunkLoaded(level, far), "the far chunk starts unloaded");
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                builder.setGameMode(GameType.CREATIVE);
                ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT
                    .withSource(room.getBlockPos(), level.dimension())
                    .withMode(DungeonToolItem.Mode.RESPAWN_POSITION.ordinal()));
                builder.setItemInHand(InteractionHand.MAIN_HAND, tool);
                BlockPos floor = helper.absolutePos(new BlockPos(4, 0, 4));
                InteractionResult result = tool.useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND, hit(floor)));
                helper.assertTrue(result == InteractionResult.PASS && room.getRespawnPositions().isEmpty(),
                    "a creative non-op's tool click does nothing: " + result + " / " + room.getRespawnPositions());

                op(builder);
                builder.setGameMode(GameType.SURVIVAL);
                drain(builder);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT
                    .withSource(far, level.dimension())
                    .withMode(DungeonToolItem.Mode.RESPAWN_POSITION.ordinal()));
                tool.useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND, hit(floor)));
                List<Component> bar = messages(drain(builder), true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.dungeon_tool.source_not_loaded"),
                    "a far source is not loaded (action bar): " + keys(bar));
                DungeonToolDataComponent kept = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                helper.assertTrue(kept != null && kept.sourcePos().equals(Optional.of(far)), "and stays selected: " + kept);

                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, kept.withMode(DungeonToolItem.Mode.COPY_SETTINGS.ordinal()));
                tool.useOn(new UseOnContext(builder, InteractionHand.MAIN_HAND, hit(room.getBlockPos())));
                bar = messages(drain(builder), true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.dungeon_tool.source_not_loaded"),
                    "copy mode too: " + keys(bar));
                helper.assertTrue(tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA).sourcePos().equals(Optional.of(far)),
                    "and the copy source stays selected");
                helper.assertTrue(!chunkLoaded(level, far), "the tool never loaded the source's chunk");

                BlockPos broken = helper.absolutePos(new BlockPos(6, 1, 6));
                room.addSpawner(broken);
                room.addSpawner(far);
                RoomControllerData data = room.getSnapshotData();
                helper.assertTrue(data.spawners().stream().anyMatch(e -> e.pos().equals(broken) && e.missing() && !e.notLoaded()),
                    "a loaded position without a spawner is a broken link: " + data.spawners());
                helper.assertTrue(data.spawners().stream().anyMatch(e -> e.pos().equals(far) && e.notLoaded() && !e.missing()),
                    "a far one is only not loaded: " + data.spawners());

                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(boss.getBlockPos()), builder);
                helper.assertTrue(builder.containerMenu instanceof DungeonBossSpawnerScreenHandler,
                    "the boss spawner screen opens by packet: " + builder.containerMenu);
                drain(builder);
                ArenasNetwork.dispatchServer(new ModPackets.OpenBlockMenuPayload(far), builder);
                bar = messages(drain(builder), true);
                helper.assertTrue(builder.containerMenu instanceof DungeonBossSpawnerScreenHandler,
                    "a refused far room keeps the boss spawner screen: " + builder.containerMenu);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.builder.not_loaded"), "and says why: " + keys(bar));
                helper.assertTrue(!chunkLoaded(level, far), "the far chunk is still not loaded");
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }

    // ── phase 2: the Instance Overview ───────────────────────────────────────

    /**
     * Instance Overview (4.48.0): an op's request gets the instance's rooms and spawners with the room's problems
     * tagged (no respawn point → RESPAWN_MISSING), an edit by packet is pushed again a few ticks later, a non-op and
     * a client-sent far position get nothing (and nothing is loaded), closing keeps the edit tickets for the grace
     * period, Select puts the room on the held tool, and Alt+scroll cycles the room's spawners.
     */
    public static void instanceOverview(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            boss.addRoom(room.getBlockPos());
            room.addSpawner(spawner.getBlockPos());
            room.addSpawner(boss.getBlockPos());
            List<ServerPlayer> made = new ArrayList<>();
            ServerPlayer builder = join(helper, moddedClient, made);
            ServerPlayer stranger = join(helper, moddedClient, made);
            var request = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(Optional.of(level.dimension()),
                boss.getBlockPos(), Optional.empty(), true);
            try {
                ArenasNetwork.dispatchServer(request, stranger);
                helper.assertTrue(payloads(drain(stranger), net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.class).isEmpty(),
                    "a non-op gets no overview");
                BlockPos far = farAway(helper);
                op(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                    Optional.of(level.dimension()), far, Optional.empty(), true), builder);
                helper.assertTrue(!chunkLoaded(level, far), "a client-sent far position is never loaded");
                drain(builder);

                ArenasNetwork.dispatchServer(request, builder);
                var sent = payloads(drain(builder), net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.class);
                helper.assertTrue(sent.size() == 1, "an op gets the overview at once (chunks loaded): " + sent.size());
                var data = sent.getFirst();
                helper.assertTrue(data.rooms().size() == 1 && data.rooms().getFirst().loaded()
                    && data.rooms().getFirst().spawners().size() == 2, "one loaded room with two spawners: " + data.rooms());
                var spawners = data.rooms().getFirst().spawners();
                helper.assertTrue(!spawners.get(0).boss() && spawners.get(1).boss(), "the boss spawner row is marked: " + spawners);
                helper.assertTrue(data.rooms().getFirst().problems().stream().anyMatch(p -> p.kind()
                        == net.ledok.arenas_ld.activity.InstanceCheck.Kind.RESPAWN_MISSING.ordinal()),
                    "the missing respawn point is a tagged room problem: " + data.rooms().getFirst().problems());
                helper.assertTrue(data.checked(), "the first send ran the full check");
                helper.assertTrue(net.ledok.arenas_ld.util.EditChunkTickets.isHeld(builder.getUUID()), "edit tickets are held");

                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "gt_overview"), builder);
                helper.runAfterDelay(8, () -> {
                    try {
                        var pushed = payloads(drain(builder), net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.class);
                        helper.assertTrue(pushed.stream().anyMatch(d -> d.rooms().size() == 1
                            && d.rooms().getFirst().name().equals("gt_overview")), "the rename is pushed: " + pushed.size());

                        ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                        builder.setItemInHand(InteractionHand.MAIN_HAND, tool);
                        ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action(
                            net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.SELECT, level.dimension(),
                            boss.getBlockPos(), room.getBlockPos(), Optional.of(spawner.getBlockPos()),
                            DungeonToolItem.Mode.MOB_SPAWN_POSITION.ordinal()), builder);
                        DungeonToolDataComponent selected = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                        helper.assertTrue(selected != null && selected.sourcePos().equals(Optional.of(room.getBlockPos()))
                                && selected.spawnerPos().equals(Optional.of(spawner.getBlockPos()))
                                && DungeonToolItem.selectedMode(selected) == DungeonToolItem.Mode.MOB_SPAWN_POSITION,
                            "Select puts the room, its spawner and the mode on the tool: " + selected);

                        ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), builder);
                        DungeonToolDataComponent cycled = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                        helper.assertTrue(cycled != null && cycled.spawnerPos().equals(Optional.of(boss.getBlockPos()))
                                && DungeonToolItem.selectedMode(cycled) == DungeonToolItem.Mode.MOB_SPAWN_POSITION,
                            "Alt+scroll picks the next spawner in Mob spawn position mode: " + cycled);

                        ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Close(), builder);
                        helper.assertTrue(net.ledok.arenas_ld.util.EditChunkTickets.isHeld(builder.getUUID()),
                            "closing keeps the tickets for the grace period");
                        net.ledok.arenas_ld.util.EditChunkTickets.release(level.getServer(), builder.getUUID());
                    } finally {
                        removeAll(helper, made);
                    }
                    helper.succeed();
                });
            } catch (RuntimeException e) {
                removeAll(helper, made);
                throw e;
            }
        });
    }

    // ── phase 2 regressions ──────────────────────────────────────────────────

    private static net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action overviewAction(
            net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind kind, ServerLevel level, BlockPos dbs,
            BlockPos room, Optional<BlockPos> target, int mode) {
        return new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action(kind, level.dimension(), dbs, room, target, mode);
    }

    private static List<net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data> overviews(ServerPlayer player) {
        return payloads(drain(player), net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.class);
    }

    /** Removes the players still in {@code made} and drops every edit ticket and overview they had. */
    private static void cleanUpOverview(GameTestHelper helper, List<ServerPlayer> made) {
        MinecraftServer server = helper.getLevel().getServer();
        for (ServerPlayer player : made) {
            net.ledok.arenas_ld.util.EditChunkTickets.release(server, player.getUUID());
        }
        removeAll(helper, made);
    }

    /**
     * Go from the overview teleports an op to the room's respawn point and saves where they stood; the overview then
     * offers Back; Back returns them there, a second Back says there is nothing to go back to, and
     * {@code /arenasld room back} works the same. A non-op's Go does nothing; a room outside the instance is refused.
     */
    public static void overviewGoAndBack(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        BlockPos otherRoomRel = new BlockPos(7, 1, 7);
        helper.setBlock(otherRoomRel, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            RoomControllerBlockEntity otherRoom = helper.getBlockEntity(otherRoomRel);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            boss.addRoom(room.getBlockPos());
            BlockPos respawn = helper.absolutePos(new BlockPos(5, 1, 6));
            room.addRespawnPointOffset(respawn.subtract(room.getBlockPos()));
            var GO = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.GO;
            var BACK = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.BACK;
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                ServerPlayer stranger = join(helper, moddedClient, made);
                Vec3 strangerAt = stranger.position();
                ArenasNetwork.dispatchServer(overviewAction(GO, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), stranger);
                helper.assertTrue(stranger.position().equals(strangerAt), "a non-op's Go does nothing: " + stranger.position());

                op(builder);
                builder.teleportTo(level, builder.getX(), builder.getY() + 3, builder.getZ(), 45f, 10f);
                Vec3 start = builder.position();
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                    Optional.of(level.dimension()), boss.getBlockPos(), Optional.empty(), false), builder);
                var opened = overviews(builder);
                helper.assertTrue(!opened.isEmpty() && !opened.getLast().back(), "no Back before a Go: " + opened.size());

                ArenasNetwork.dispatchServer(overviewAction(GO, level, boss.getBlockPos(), otherRoom.getBlockPos(),
                    Optional.empty(), -1), builder);
                List<Component> bar = messages(drain(builder), true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.overview.not_in_instance")
                    && builder.position().equals(start), "a room outside the instance is refused: " + keys(bar));

                ArenasNetwork.dispatchServer(overviewAction(GO, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                helper.assertTrue(builder.blockPosition().equals(respawn),
                    "Go lands on the room's respawn point: " + builder.blockPosition() + " vs " + respawn);
                helper.assertTrue(anyKey(messages(drain(builder), false), "message.arenas_ld.overview.went"), "and says so");
                // A second Go keeps the first saved spot.
                ArenasNetwork.dispatchServer(overviewAction(GO, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                drain(builder);

                helper.runAfterDelay(InstanceOverviewTicks.PUSH + 2, () -> {
                    try {
                        // Go closes the screen; opening it again offers Back.
                        ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                            Optional.of(level.dimension()), boss.getBlockPos(), Optional.empty(), false), builder);
                        List<Object> raw = drain(builder);
                        var reopened = payloads(raw, net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.class);
                        helper.assertTrue(!reopened.isEmpty() && reopened.getLast().back(),
                            "the reopened overview offers Back: " + reopened.size() + " " + keys(messages(raw, true))
                                + keys(messages(raw, false)) + " at " + builder.blockPosition());
                        ArenasNetwork.dispatchServer(overviewAction(BACK, level, boss.getBlockPos(), room.getBlockPos(),
                            Optional.empty(), -1), builder);
                        helper.assertTrue(builder.position().distanceTo(start) < 0.01,
                            "Back returns to where the first Go started: " + builder.position() + " vs " + start);
                        helper.assertTrue(Math.abs(builder.getYRot() - 45f) < 0.01, "with the old facing: " + builder.getYRot());
                        drain(builder);
                        ArenasNetwork.dispatchServer(overviewAction(BACK, level, boss.getBlockPos(), room.getBlockPos(),
                            Optional.empty(), -1), builder);
                        List<Component> again = messages(drain(builder), true);
                        helper.assertTrue(anyKey(again, "message.arenas_ld.overview.no_back"),
                            "a second Back has nowhere to go: " + keys(again));

                        ArenasNetwork.dispatchServer(overviewAction(GO, level, boss.getBlockPos(), room.getBlockPos(),
                            Optional.empty(), -1), builder);
                        helper.assertTrue(builder.blockPosition().equals(respawn), "Go again");
                        server.getCommands().performPrefixedCommand(builder.createCommandSourceStack(), "arenasld room back");
                        helper.assertTrue(builder.position().distanceTo(start) < 0.01,
                            "/arenasld room back returns too: " + builder.position());
                    } finally {
                        cleanUpOverview(helper, made);
                    }
                    helper.succeed();
                });
            } catch (RuntimeException e) {
                cleanUpOverview(helper, made);
                throw e;
            }
        });
    }

    /** The overview's push interval, mirrored here (package-private there). */
    private static final class InstanceOverviewTicks {
        static final int PUSH = 5;
    }

    /**
     * Two ops look at the same instance; one renames a room and sets a spawner's wave by packet: the other's
     * overview gets both within a few ticks. A non-op who sent a request gets nothing pushed.
     */
    public static void overviewTwoViewers(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            boss.addRoom(room.getBlockPos());
            room.addSpawner(spawner.getBlockPos());
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer editor = join(helper, moddedClient, made);
                ServerPlayer viewer = join(helper, moddedClient, made);
                ServerPlayer stranger = join(helper, moddedClient, made);
                op(editor);
                op(viewer);
                var request = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                    Optional.of(level.dimension()), boss.getBlockPos(), Optional.empty(), false);
                ArenasNetwork.dispatchServer(request, editor);
                ArenasNetwork.dispatchServer(request, viewer);
                ArenasNetwork.dispatchServer(request, stranger);
                helper.assertTrue(!overviews(viewer).isEmpty(), "the second op has the overview open");
                drain(editor);
                drain(stranger);

                ArenasNetwork.dispatchServer(new RoomSetNamePayload(room.getBlockPos(), "Shared hall"), editor);
                ArenasNetwork.dispatchServer(new SpawnerSetBasicsPayload(spawner.getBlockPos(), "minecraft:zombie", 4, 3,
                    Optional.empty()), editor);
                helper.runAfterDelay(InstanceOverviewTicks.PUSH + 3, () -> {
                    try {
                        var seen = overviews(viewer);
                        helper.assertTrue(seen.stream().anyMatch(d -> d.rooms().size() == 1
                                && d.rooms().getFirst().name().equals("Shared hall")
                                && d.rooms().getFirst().spawners().size() == 1
                                && d.rooms().getFirst().spawners().getFirst().wave() == 3
                                && d.rooms().getFirst().spawners().getFirst().count() == 4),
                            "the other op sees the rename and the spawner change: " + seen);
                        helper.assertTrue(seen.size() <= 2, "pushes are batched, not one per edit: " + seen.size());
                        helper.assertTrue(overviews(stranger).isEmpty(), "a non-op gets no pushes");
                    } finally {
                        cleanUpOverview(helper, made);
                    }
                    helper.succeed();
                });
            } catch (RuntimeException e) {
                cleanUpOverview(helper, made);
                throw e;
            }
        });
    }

    /**
     * The overview's packets survive their stream codecs: Data with rooms, spawners, problems, instance problems and
     * optionals; Action with mode -1 (keep the tool's mode); an unknown action kind decodes as Select; Request and
     * Cycle too.
     */
    public static void overviewPayloadRoundTrip(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        BlockPos a = new BlockPos(10, 64, -20);
        BlockPos b = new BlockPos(-300, 12, 4000);
        var P = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.class;
        var spawner = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.SpawnerInfo(b, true, false, "Gate guard",
            "minecraft:zombie", 3, 2, 4, List.of(new AttributeData("minecraft:generic.max_health", 40.0)), true,
            "{Glowing:1b}", 70);
        var far = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.SpawnerInfo(a, false, false, "", "", 0, 0, 0,
            List.of(), false, "", 100);
        var problem = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ProblemInfo(true,
            Component.translatable("message.arenas_ld.overview.not_dbs", "1, 2, 3"),
            net.ledok.arenas_ld.activity.InstanceCheck.Kind.SPAWNER_MISSING.ordinal(), Optional.of(b));
        var roomInfo = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.RoomInfo(a, true, "Hall",
            RoomObjectiveConfig.DEFAULT, 2, 1, false, true, List.of(spawner, far), List.of(problem));
        var data = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data(level.dimension(), b,
            Optional.of(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_dungeon")), 2, 3,
            Optional.of(a), Optional.empty(), true, false, true, true, Optional.of(a), Optional.empty(), List.of(roomInfo),
            List.of(problem), Optional.of(a));
        var dataBack = roundTrip(registries, data, net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Data.STREAM_CODEC);
        helper.assertTrue(dataBack.equals(data), "Data round trip: " + dataBack + " vs " + data);
        helper.assertTrue(dataBack.rooms().getFirst().mobTotal() == 3 && dataBack.rooms().getFirst().waves() == 2
            && dataBack.rooms().getFirst().errors() == 1, "the room helpers read the decoded data");

        var action = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action(
            net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.TEST, level.dimension(), b, a, Optional.empty(), -1);
        var actionBack = roundTrip(registries, action, net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action.STREAM_CODEC);
        helper.assertTrue(actionBack.equals(action), "Action round trip keeps mode -1: " + actionBack);

        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        buf.writeVarInt(99);
        buf.writeResourceKey(level.dimension());
        buf.writeBlockPos(b);
        buf.writeBlockPos(a);
        buf.writeBoolean(false);
        buf.writeVarInt(0);
        var forged = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Action.STREAM_CODEC.decode(buf);
        helper.assertTrue(forged.kind() == net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.SELECT
            && forged.mode() == -1, "an unknown kind decodes as Select: " + forged);

        var request = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(Optional.empty(), b, Optional.of(a), true);
        helper.assertTrue(roundTrip(registries, request, net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request.STREAM_CODEC)
            .equals(request), "Request round trip");
        var cycle = new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(false, true);
        helper.assertTrue(roundTrip(registries, cycle, net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner.STREAM_CODEC)
            .equals(cycle), "Cycle round trip");
        helper.succeed();
    }

    private static <T> T roundTrip(net.minecraft.core.RegistryAccess registries, T value,
                                   net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> codec) {
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), registries);
        codec.encode(buf, value);
        T back = codec.decode(buf);
        if (buf.readableBytes() != 0) {
            throw new IllegalStateException(buf.readableBytes() + " bytes left after decoding " + value);
        }
        return back;
    }

    /**
     * Edit tickets: a held far chunk loads over the next ticks without becoming block or entity ticking, the read
     * checks wait until it is really there, at most {@link net.ledok.arenas_ld.util.EditChunkTickets#MAX_CHUNKS} are
     * held, a timeout releases them, and logging out releases them at once (the chunk is no longer kept).
     */
    public static void overviewEditTickets(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos far = farAway(helper);
        net.minecraft.world.level.ChunkPos chunk = new net.minecraft.world.level.ChunkPos(far);
        helper.assertTrue(!chunkLoaded(level, far), "the far chunk starts unloaded");
        UUID owner = UUID.randomUUID();
        var held = new net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk(level.dimension(), chunk);

        // The cap: chunks of a dimension that doesn't exist take no ticket, but count.
        var none = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_no_such_dimension"));
        java.util.Set<net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk> many = new java.util.HashSet<>();
        for (int i = 0; i < 300; i++) {
            many.add(new net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk(none, new net.minecraft.world.level.ChunkPos(i, 0)));
        }
        UUID capOwner = UUID.randomUUID();
        int count = net.ledok.arenas_ld.util.EditChunkTickets.hold(server, capOwner, many);
        net.ledok.arenas_ld.util.EditChunkTickets.release(server, capOwner);
        helper.assertTrue(count == net.ledok.arenas_ld.util.EditChunkTickets.MAX_CHUNKS, "at most 256 chunks held: " + count);

        net.ledok.arenas_ld.util.EditChunkTickets.hold(server, owner, java.util.Set.of(held));
        helper.assertTrue(net.ledok.arenas_ld.util.EditChunkTickets.isHeld(owner), "the owner holds the chunk");
        List<String> seen = new ArrayList<>();
        // Generating a far chunk takes real time, while the game test server ticks as fast as it can (thousands of ticks
        // a second when little is loaded), so this waits by the clock: up to 30 s (own batch since 4.61.0).
        waitForMillis(helper, System.nanoTime() + 30_000_000_000L, () -> {
            // Refreshed as the open overview does: at that tick rate the idle limit (6000 ticks) is over in under a second.
            net.ledok.arenas_ld.util.EditChunkTickets.expireIn(server, owner, net.ledok.arenas_ld.util.EditChunkTickets.MAX_IDLE_TICKS);
            boolean ready = level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null;
            // isLoaded may say true while the chunk is still loading; the overview's reads must not.
            // isLoaded says true for several ticks while the chunk still loads; the reads must wait for it.
            if (!ready && net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, far)) {
                seen.add("the ready check passed for a chunk still loading");
            }
            if (!ready && net.ledok.arenas_ld.dungeon.build.BuilderAccess.ifLoaded(level, far) != null) {
                seen.add("ifLoaded read a chunk still loading");
            }
            return ready;
        }, "the held chunk to load", () -> {
            try {
                helper.assertTrue(seen.isEmpty(), String.join(", ", seen));
                helper.assertTrue(net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(level, far),
                    "a loaded held chunk passes the ready check");
                helper.assertTrue(!level.shouldTickBlocksAt(chunk.toLong()) && !level.isPositionEntityTicking(far),
                    "the held chunk is loaded but neither block nor entity ticking");
                net.ledok.arenas_ld.util.EditChunkTickets.expireIn(server, owner, 1);
            } catch (RuntimeException e) {
                net.ledok.arenas_ld.util.EditChunkTickets.release(server, owner);
                throw e;
            }
            waitFor(helper, 20, () -> !net.ledok.arenas_ld.util.EditChunkTickets.isHeld(owner), "the timeout release", () ->
                waitFor(helper, 40, () -> !chunkLoaded(level, far), "the released chunk to drop its ticket", () ->
                    logoutReleases(helper, moddedClient)));
        });
    }

    /** The second half of {@link #overviewEditTickets}: logging out with the overview open releases the tickets. */
    private static void logoutReleases(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        ServerLevel level = helper.getLevel();
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        List<ServerPlayer> made = new ArrayList<>();
        try {
            ServerPlayer builder = join(helper, moddedClient, made);
            op(builder);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                Optional.of(level.dimension()), boss.getBlockPos(), Optional.empty(), false), builder);
            helper.assertTrue(net.ledok.arenas_ld.util.EditChunkTickets.isHeld(builder.getUUID()), "the overview holds tickets");
            UUID id = builder.getUUID();
            // As a kick does: Fabric's disconnect event fires from the connection's handling, NeoForge's from the list.
            builder.connection.disconnect(Component.literal("gt"));
            made.remove(builder);
            waitFor(helper, 10, () -> !net.ledok.arenas_ld.util.EditChunkTickets.isHeld(id), "logging out to release the tickets",
                () -> {
                    cleanUpOverview(helper, made);
                    helper.succeed();
                });
        } catch (RuntimeException e) {
            cleanUpOverview(helper, made);
            throw e;
        }
    }

    /**
     * Guards and problems: a linked spawner whose block is gone is a SPAWNER_MISSING room problem pointing at it;
     * a Reach-zone room without a zone is ZONE_MISSING; a non-op's Select and Alt+scroll change nothing; Alt+scroll
     * without a selected room says so and wraps backwards through the room's spawners; Test without a dungeon
     * controller is refused with the test-run message; Select without a tool asks for one.
     */
    public static void overviewProblemsAndGuards(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        BlockPos spawner2Rel = new BlockPos(3, 1, 3);
        helper.setBlock(spawner2Rel, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            MobSpawnerBlockEntity spawner2 = helper.getBlockEntity(spawner2Rel);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            BlockPos gone = helper.absolutePos(new BlockPos(6, 1, 3));
            boss.addRoom(room.getBlockPos());
            room.addSpawner(spawner.getBlockPos());
            room.addSpawner(spawner2.getBlockPos());
            room.addSpawner(gone);
            RoomObjectiveConfig reach = new RoomObjectiveConfig(RoomObjectiveConfig.Type.REACH_ZONE,
                RoomObjectiveConfig.DEFAULT.surviveSeconds(), RoomObjectiveConfig.DEFAULT.surviveWaveIntervalSeconds(),
                RoomObjectiveConfig.DEFAULT.protectMobId(), RoomObjectiveConfig.DEFAULT.protectStationary(), Optional.empty(),
                List.of(), RoomObjectiveConfig.DEFAULT.entryPercent(), Optional.empty(), Optional.empty(),
                RoomObjectiveConfig.DEFAULT.maxAliveMobs());
            room.setObjective(reach);
            var SELECT = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.SELECT;
            var TEST = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.TEST;
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                ServerPlayer stranger = join(helper, moddedClient, made);
                op(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                    Optional.of(level.dimension()), boss.getBlockPos(), Optional.of(room.getBlockPos()), true), builder);
                var sent = overviews(builder);
                helper.assertTrue(!sent.isEmpty(), "the overview came");
                var data = sent.getLast();
                helper.assertTrue(data.select().equals(Optional.of(room.getBlockPos())), "the asked room is preselected");
                var problems = data.rooms().getFirst().problems();
                helper.assertTrue(problems.stream().anyMatch(p -> p.kind()
                        == net.ledok.arenas_ld.activity.InstanceCheck.Kind.SPAWNER_MISSING.ordinal()
                        && p.target().equals(Optional.of(gone))),
                    "the missing spawner is a tagged problem pointing at it: " + problems);
                helper.assertTrue(problems.stream().anyMatch(p -> p.kind()
                        == net.ledok.arenas_ld.activity.InstanceCheck.Kind.ZONE_MISSING.ordinal()),
                    "a Reach-zone room without a zone is ZONE_MISSING: " + problems);
                var rows = data.rooms().getFirst().spawners();
                helper.assertTrue(rows.size() == 3 && rows.get(2).pos().equals(gone) && !rows.get(2).loaded(),
                    "the gone spawner's row has no data: " + rows);
                helper.assertTrue(rows.get(2).missing() && !rows.get(0).missing(),
                    "a loaded chunk without the spawner block says missing, not 'not loaded': " + rows);

                ArenasNetwork.dispatchServer(overviewAction(SELECT, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                helper.assertTrue(anyKey(messages(drain(builder), true), "message.arenas_ld.overview.need_tool"),
                    "Select without a tool asks for one");

                ItemStack strangerTool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                stranger.setItemInHand(InteractionHand.MAIN_HAND, strangerTool);
                ArenasNetwork.dispatchServer(overviewAction(SELECT, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), stranger);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), stranger);
                helper.assertTrue(strangerTool.get(DataComponentRegistry.DUNGEON_TOOL_DATA) == null,
                    "a non-op's Select and Alt+scroll change nothing: " + strangerTool.get(DataComponentRegistry.DUNGEON_TOOL_DATA));

                ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                builder.setItemInHand(InteractionHand.MAIN_HAND, tool);
                drain(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), builder);
                helper.assertTrue(anyKey(messages(drain(builder), true), "message.arenas_ld.overview.cycle_no_room"),
                    "Alt+scroll without a selected room says so");

                ArenasNetwork.dispatchServer(overviewAction(SELECT, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(false, true), builder);
                helper.assertTrue(tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA).spawnerPos().equals(Optional.of(gone)),
                    "backwards from none picks the last spawner: " + tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA));
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), builder);
                helper.assertTrue(tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA).spawnerPos().equals(Optional.of(spawner.getBlockPos())),
                    "forward wraps to the first: " + tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA));
                List<Component> bar = messages(drain(builder), true);
                helper.assertTrue(anyKey(bar, "message.arenas_ld.overview.cycled"), "the action bar names it: " + keys(bar));

                ArenasNetwork.dispatchServer(overviewAction(TEST, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                List<Component> chat = messages(drain(builder), false);
                helper.assertTrue(anyKey(chat, "message.arenas_ld.instance.test_failed"),
                    "Test without a controller is refused: " + keys(chat));
                helper.assertTrue(!net.ledok.arenas_ld.util.RunItemRestrictions.isPlayerInRun(builder), "and starts no run");
            } finally {
                cleanUpOverview(helper, made);
            }
            helper.succeed();
        });
    }

    // ── phase 2 review fixes ─────────────────────────────────────────────────

    /**
     * Review fixes of the overview: Select (mode -1 or a Copy settings mode) on a tool in Copy settings mode switches
     * it to Link mode, so the room never becomes a copy source; Alt+scroll in Copy settings mode cycles nothing and
     * from another mode switches to Mob spawn position; summon data over the inline limit is left out and flagged
     * while small data is sent; an editor menu open on a block of a closed overview keeps its chunks held
     * ({@code BuilderAccess.stillThere} renews the grace); the ticket cap keeps the first chunks in the given order.
     */
    public static void overviewReviewFixes(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        helper.setBlock(ROOM, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(SPAWNER, BlockRegistry.MOB_SPAWNER_BLOCK);
        BlockPos spawner2Rel = new BlockPos(3, 1, 3);
        helper.setBlock(spawner2Rel, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(BOSS, BlockRegistry.DUNGEON_BOSS_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            ServerLevel level = helper.getLevel();
            MinecraftServer server = level.getServer();
            RoomControllerBlockEntity room = helper.getBlockEntity(ROOM);
            MobSpawnerBlockEntity spawner = helper.getBlockEntity(SPAWNER);
            MobSpawnerBlockEntity spawner2 = helper.getBlockEntity(spawner2Rel);
            DungeonBossSpawnerBlockEntity boss = helper.getBlockEntity(BOSS);
            boss.addRoom(room.getBlockPos());
            room.addSpawner(spawner.getBlockPos());
            room.addSpawner(spawner2.getBlockPos());
            String big = "{CustomName:'\"" + "a".repeat(3000) + "\"'}";
            spawner.setEntityDefinition(spawner.getEntityDefinition().withSummonData(big, 100));
            spawner2.setEntityDefinition(spawner2.getEntityDefinition().withSummonData("{Glowing:1b}", 100));
            var SELECT = net.ledok.arenas_ld.packet.InstanceOverviewPayloads.ActionKind.SELECT;
            int copy = DungeonToolItem.Mode.COPY_SETTINGS.ordinal();
            List<ServerPlayer> made = new ArrayList<>();
            try {
                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);

                // Select on a tool in Copy settings mode: Link mode, the room as source, never a copy source.
                ItemStack tool = new ItemStack(ItemRegistry.DUNGEON_TOOL);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, new DungeonToolDataComponent(copy,
                    Optional.of(spawner2.getBlockPos()), Optional.of(level.dimension()), Optional.empty()));
                builder.setItemInHand(InteractionHand.MAIN_HAND, tool);
                ArenasNetwork.dispatchServer(overviewAction(SELECT, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), -1), builder);
                DungeonToolDataComponent selected = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                helper.assertTrue(selected != null && selected.mode() == DungeonToolItem.Mode.LINK.ordinal()
                        && selected.sourcePos().equals(Optional.of(room.getBlockPos())),
                    "Select leaves Copy settings mode before taking the room: " + selected);
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, new DungeonToolDataComponent(copy,
                    Optional.of(spawner2.getBlockPos()), Optional.of(level.dimension()), Optional.empty()));
                ArenasNetwork.dispatchServer(overviewAction(SELECT, level, boss.getBlockPos(), room.getBlockPos(),
                    Optional.empty(), copy), builder);
                selected = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                helper.assertTrue(selected != null && selected.mode() != copy,
                    "asking for Copy settings mode by packet never selects the room for copying: " + selected);

                // Alt+scroll: nothing in Copy settings mode; from Respawn mode it switches to Mob spawn position.
                DungeonToolDataComponent copyData = new DungeonToolDataComponent(copy, Optional.of(room.getBlockPos()),
                    Optional.of(level.dimension()), Optional.empty());
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, copyData);
                drain(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), builder);
                helper.assertTrue(copyData.equals(tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA))
                        && anyKey(messages(drain(builder), true), "message.arenas_ld.overview.cycle_no_room"),
                    "Alt+scroll in Copy settings mode changes nothing: " + tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA));
                tool.set(DataComponentRegistry.DUNGEON_TOOL_DATA, new DungeonToolDataComponent(
                    DungeonToolItem.Mode.RESPAWN_POSITION.ordinal(), Optional.of(room.getBlockPos()),
                    Optional.of(level.dimension()), Optional.empty()));
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.CycleToolSpawner(true, true), builder);
                DungeonToolDataComponent cycled = tool.get(DataComponentRegistry.DUNGEON_TOOL_DATA);
                helper.assertTrue(cycled != null && cycled.spawnerPos().equals(Optional.of(spawner.getBlockPos()))
                        && cycled.mode() == DungeonToolItem.Mode.MOB_SPAWN_POSITION.ordinal(),
                    "Alt+scroll switches to Mob spawn position mode: " + cycled);

                // Large summon data stays out of the overview; small data comes along.
                drain(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Request(
                    Optional.of(level.dimension()), boss.getBlockPos(), Optional.empty(), false), builder);
                var sent = overviews(builder);
                helper.assertTrue(!sent.isEmpty(), "the overview came");
                var rows = sent.getLast().rooms().getFirst().spawners();
                helper.assertTrue(rows.get(0).nbtOmitted() && rows.get(0).nbt().isEmpty(),
                    "summon data over the limit is left out and flagged: " + rows.get(0).nbt().length());
                helper.assertTrue(!rows.get(1).nbtOmitted() && rows.get(1).nbt().equals("{Glowing:1b}"),
                    "small summon data is sent: " + rows.get(1));

                // A closed overview's chunks stay held while an editor menu on one of its blocks is open.
                UUID id = builder.getUUID();
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.packet.InstanceOverviewPayloads.Close(true), builder);
                net.ledok.arenas_ld.util.EditChunkTickets.expireIn(server, id, 2);
                helper.assertTrue(net.ledok.arenas_ld.dungeon.build.BuilderAccess.stillThere(builder, room.getBlockPos(),
                    RoomControllerBlockEntity.class), "the room is there");
            } catch (RuntimeException e) {
                cleanUpOverview(helper, made);
                throw e;
            }
            helper.runAfterDelay(6, () -> {
                try {
                    helper.assertTrue(net.ledok.arenas_ld.util.EditChunkTickets.isHeld(made.getFirst().getUUID()),
                        "an open editor renews the closed overview's grace");

                    // The cap keeps the first chunks in the given order.
                    var none = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("arenas_ld", "gt_no_such_dimension"));
                    java.util.Set<net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk> ordered = new java.util.LinkedHashSet<>();
                    for (int i = 299; i >= 0; i--) {
                        ordered.add(new net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk(none, new net.minecraft.world.level.ChunkPos(i, 0)));
                    }
                    UUID capOwner = UUID.randomUUID();
                    net.ledok.arenas_ld.util.EditChunkTickets.hold(server, capOwner, ordered);
                    var kept = net.ledok.arenas_ld.util.EditChunkTickets.held(capOwner);
                    net.ledok.arenas_ld.util.EditChunkTickets.release(server, capOwner);
                    helper.assertTrue(kept.size() == net.ledok.arenas_ld.util.EditChunkTickets.MAX_CHUNKS
                            && kept.contains(new net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk(none, new net.minecraft.world.level.ChunkPos(299, 0)))
                            && !kept.contains(new net.ledok.arenas_ld.util.EditChunkTickets.HeldChunk(none, new net.minecraft.world.level.ChunkPos(0, 0))),
                        "the cap keeps the first chunks given: " + kept.size());
                } finally {
                    cleanUpOverview(helper, made);
                }
                helper.succeed();
            });
        });
    }

    // ── copy, paste and undo (phase 3) ───────────────────────────────────────

    /**
     * Room copy/paste with undo (4.48.0): a non-op's copy is refused; an op copies room A, previews it onto room B
     * (same layout: positions offered and on), applies by token only, and B takes A's objective, mob setup, count,
     * spawn positions and respawn points while its name and links stay; a stale token writes nothing; undo puts B
     * back. A spawner paste keeps the target's spawn positions and, since it has some, its count.
     */
    public static void copyPasteUndo(GameTestHelper helper, Consumer<ServerPlayer> moddedClient) {
        BlockPos roomA = new BlockPos(1, 1, 1);
        BlockPos spawnerA = new BlockPos(3, 1, 1);
        BlockPos roomB = new BlockPos(1, 1, 6);
        BlockPos spawnerB = new BlockPos(3, 1, 6);
        helper.setBlock(roomA, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerA, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.setBlock(roomB, BlockRegistry.ROOM_CONTROLLER_BLOCK);
        helper.setBlock(spawnerB, BlockRegistry.MOB_SPAWNER_BLOCK);
        helper.runAfterDelay(3, () -> {
            List<ServerPlayer> made = new ArrayList<>();
            try {
                RoomControllerBlockEntity a = helper.getBlockEntity(roomA);
                RoomControllerBlockEntity b = helper.getBlockEntity(roomB);
                MobSpawnerBlockEntity sa = helper.getBlockEntity(spawnerA);
                MobSpawnerBlockEntity sb = helper.getBlockEntity(spawnerB);
                a.addSpawner(sa.getBlockPos());
                b.addSpawner(sb.getBlockPos());
                a.setRoomName("Template");
                b.setRoomName("Copy");
                a.addRespawnPointOffset(new BlockPos(0, 1, 2));
                a.setObjective(new RoomObjectiveConfig(RoomObjectiveConfig.Type.SURVIVE, 75, 15, "", false,
                    Optional.empty(), List.of(), 40, Optional.empty(), Optional.empty(), 25));
                sa.setEntityDefinition(new EntityDefinition("minecraft:skeleton",
                    List.of(new AttributeData("minecraft:generic.max_health", 60.0)), new net.ledok.arenas_ld.util.EquipmentData(),
                    2, List.of(new BlockPos(0, 1, 1), new BlockPos(1, 1, 1)), 2, "", 100));
                sb.setEntityDefinition(new EntityDefinition("minecraft:pig", List.of(), new net.ledok.arenas_ld.util.EquipmentData(),
                    0, List.of(), 1, "", 100));
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dim = helper.getLevel().dimension();

                ServerPlayer stranger = join(helper, moddedClient, made);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Copy(dim, a.getBlockPos()), stranger);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Preview(b.getBlockPos(), -1), stranger);
                helper.assertTrue(payloads(drain(stranger), net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Plan.class).isEmpty(),
                    "a non-op gets no preview");

                ServerPlayer builder = join(helper, moddedClient, made);
                op(builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Copy(dim, a.getBlockPos()), builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Preview(b.getBlockPos(), -1), builder);
                List<net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Plan> plans = payloads(drain(builder),
                    net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Plan.class);
                helper.assertTrue(plans.size() == 1, "one preview: " + plans.size());
                var plan = plans.getFirst();
                int positions = net.ledok.arenas_ld.dungeon.setup.PasteOption.POSITIONS.bit();
                helper.assertTrue(plan.sameLayout() && (plan.allowed() & positions) != 0 && (plan.mask() & positions) != 0,
                    "same layout: positions offered and on: " + plan);
                helper.assertTrue(b.getRoomName().equals("Copy") && sb.getEntityDefinition().mobId().equals("minecraft:pig"),
                    "a preview writes nothing");

                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Apply(plan.token() + 1), builder);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:pig"), "a wrong token writes nothing");
                // The wrong token dropped the plan: preview again.
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Preview(b.getBlockPos(), -1), builder);
                plan = payloads(drain(builder), net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Plan.class).getFirst();
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Apply(plan.token()), builder);

                EntityDefinition pasted = sb.getEntityDefinition();
                helper.assertTrue(pasted.mobId().equals("minecraft:skeleton") && pasted.attributes().size() == 1
                    && pasted.spawnCount() == 2 && pasted.wave() == 2 && pasted.spawnOffsets().size() == 2,
                    "the spawner took the mob, count, wave and positions: " + pasted);
                helper.assertTrue(b.getObjective().type() == RoomObjectiveConfig.Type.SURVIVE
                    && b.getObjective().surviveSeconds() == 75 && b.getRespawnPointOffsets().equals(a.getRespawnPointOffsets()),
                    "the room took the objective and respawn points: " + b.getObjective());
                helper.assertTrue(b.getRoomName().equals("Copy") && b.getSpawnerPositions().equals(List.of(sb.getBlockPos())),
                    "the name (off by default) and links stay");

                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Undo(), builder);
                helper.assertTrue(sb.getEntityDefinition().mobId().equals("minecraft:pig") && sb.getEntityDefinition().spawnOffsets().isEmpty()
                    && b.getObjective().type() == RoomObjectiveConfig.Type.KILL_ALL && b.getRespawnPointOffsets().isEmpty(),
                    "undo puts the room and its spawner back: " + b.getObjective() + " " + sb.getEntityDefinition());

                // Spawner paste: the target has its own positions, so its count stays by default.
                sb.setEntityDefinition(sb.getEntityDefinition().withSpawnOffsets(List.of(new BlockPos(0, 1, -1))).withSpawnCount(1));
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Copy(dim, sa.getBlockPos()), builder);
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Preview(sb.getBlockPos(), -1), builder);
                plan = payloads(drain(builder), net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Plan.class).getFirst();
                ArenasNetwork.dispatchServer(new net.ledok.arenas_ld.dungeon.packet.SetupPayloads.Apply(plan.token()), builder);
                EntityDefinition mob = sb.getEntityDefinition();
                helper.assertTrue(mob.mobId().equals("minecraft:skeleton") && mob.spawnCount() == 1
                    && mob.spawnOffsets().equals(List.of(new BlockPos(0, 1, -1))),
                    "a spawner paste keeps the target's positions and count: " + mob);
            } finally {
                removeAll(helper, made);
            }
            helper.succeed();
        });
    }
}
