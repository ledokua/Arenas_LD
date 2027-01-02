package net.ledok.arenas_ld.networking;

import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.activity.AdminScreens;
import net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity;
import net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity;
import net.ledok.arenas_ld.dungeon.lobby.Lobby;
import net.ledok.arenas_ld.dungeon.run.DungeonRun;
import net.minecraft.ChatFormatting;
import net.ledok.arenas_ld.dungeon.packet.DbsClearRoomsPayload;
import net.ledok.arenas_ld.dungeon.packet.DbsMoveRoomPayload;
import net.ledok.arenas_ld.dungeon.packet.DbsRemoveRoomPayload;
import net.ledok.arenas_ld.dungeon.packet.DungeonBossSpawnerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.AddDungeonInstancePayload;
import net.ledok.arenas_ld.dungeon.packet.AcceptInvitePayload;
import net.ledok.arenas_ld.dungeon.packet.AcceptJoinRequestPayload;
import net.ledok.arenas_ld.dungeon.packet.CreateLobbyPayload;
import net.ledok.arenas_ld.dungeon.packet.DeclineInvitePayload;
import net.ledok.arenas_ld.dungeon.packet.DeclineJoinRequestPayload;
import net.ledok.arenas_ld.dungeon.packet.DungeonControllerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.InvitePlayerPayload;
import net.ledok.arenas_ld.dungeon.packet.JoinLobbyPayload;
import net.ledok.arenas_ld.dungeon.packet.RequestJoinPayload;
import net.ledok.arenas_ld.dungeon.packet.KickFromLobbyPayload;
import net.ledok.arenas_ld.dungeon.packet.LeaveLobbyPayload;
import net.ledok.arenas_ld.dungeon.packet.MoveDungeonInstancePayload;
import net.ledok.arenas_ld.dungeon.packet.MobSpawnerSetNamePayload;
import net.ledok.arenas_ld.dungeon.packet.MobSpawnerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.RemoveDungeonInstancePayload;
import net.ledok.arenas_ld.dungeon.blockentity.RoomControllerBlockEntity;
import net.ledok.arenas_ld.dungeon.packet.RoomClearDoorPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomClearRespawnPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomClearSpawnersPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomControllerSnapshotPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomRemoveSpawnerPayload;
import net.ledok.arenas_ld.dungeon.packet.RoomResetPayload;
import net.ledok.arenas_ld.dungeon.packet.SetLobbyTierPayload;
import net.ledok.arenas_ld.dungeon.packet.SetLobbyHardcorePayload;
import net.ledok.arenas_ld.dungeon.packet.SetLobbyVisibilityPayload;
import net.ledok.arenas_ld.dungeon.packet.SetCloseTimerSecondsPayload;
import net.ledok.arenas_ld.dungeon.packet.SetCooldownTicksPayload;
import net.ledok.arenas_ld.dungeon.packet.SetInviteExpiryTicksPayload;
import net.ledok.arenas_ld.dungeon.packet.SetMaxPartySizePayload;
import net.ledok.arenas_ld.dungeon.packet.SetRespawnTimeTicksPayload;
import net.ledok.arenas_ld.dungeon.packet.SetDeathTimePenaltyPayload;
import net.ledok.arenas_ld.dungeon.packet.SetHpScalePerPlayerPayload;
import net.ledok.arenas_ld.dungeon.packet.SetTierConfigPayload;
import net.ledok.arenas_ld.dungeon.run.TierConfig;
import net.ledok.arenas_ld.dungeon.packet.StartRunPayload;
import net.ledok.arenas_ld.dungeon.packet.ToggleReadyPayload;
import net.ledok.arenas_ld.dungeon.packet.UpdateDbsEntityDefPayload;
import net.ledok.arenas_ld.dungeon.packet.UpdateMobSpawnerEntityDefPayload;
import net.ledok.arenas_ld.dungeon.run.DungeonRunLifecycle;
import net.ledok.arenas_ld.dungeon.build.BuilderAccess;
import net.ledok.arenas_ld.item.DungeonToolItem;
import net.ledok.arenas_ld.registry.DataComponentRegistry;
import net.ledok.arenas_ld.util.AttributeProvider;
import net.ledok.arenas_ld.util.EquipmentProvider;
import net.ledok.arenas_ld.util.DungeonToolDataComponent;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

import static net.ledok.arenas_ld.networking.ModPackets.*;
import net.ledok.arenas_ld.platform.ArenasNetwork;
import net.ledok.arenas_ld.platform.ArenasMenus;

public final class SpawnerPacketHandlers {
    private SpawnerPacketHandlers() {
    }

    static void register() {
        ArenasNetwork.registerServerReceiver(UpdateBossSpawnerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                Level world = context.player().level();
                BlockEntity be = BuilderAccess.editable(context.player(), payload.pos());
                if (be instanceof RaidBossSpawnerBlockEntity blockEntity) {
                    blockEntity.setMobId(payload.mobId());
                    markDirtyAndSync(world, blockEntity);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(UpdateAttributesPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                Level world = context.player().level();
                BlockEntity be = BuilderAccess.editable(context.player(), payload.pos());
                if (be instanceof AttributeProvider provider) {
                    provider.setAttributes(payload.attributes());
                    markDirtyAndSync(world, be);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(UpdateEquipmentPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                Level world = context.player().level();
                BlockEntity be = BuilderAccess.editable(context.player(), payload.pos());
                if (be instanceof EquipmentProvider provider) {
                    provider.setEquipment(payload.equipment());
                    markDirtyAndSync(world, be);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.networking.ModPackets.OpenEquipmentEditorPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                BlockEntity be = BuilderAccess.editable(player, payload.pos());
                if (be instanceof EquipmentProvider) {
                    ArenasMenus.open(player, new net.ledok.arenas_ld.screen.EquipmentMenuProvider(be));
                }
            });
        });

        ArenasNetwork.registerServerReceiver(CycleDungeonToolModePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ItemStack stack = context.player().getMainHandItem();
                // Audit L22: builders only, as every other tool action (a forged tool got the file layout).
                if (stack.getItem() instanceof DungeonToolItem && BuilderAccess.canBuild(context.player())) {
                    DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
                    int modeCount = DungeonToolItem.Mode.values().length;
                    int newMode = (data.mode() + (payload.forward() ? 1 : -1) + modeCount) % modeCount;
                    stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA,
                        data.switchMode(newMode, DungeonToolItem.Mode.COPY_SETTINGS.ordinal()));

                    DungeonToolItem.Mode mode = DungeonToolItem.Mode.values()[newMode];
                    DungeonToolItem.tell(context.player(), Component.translatable("message.arenas_ld.linker.mode_changed", mode.getName()));
                    if (mode == DungeonToolItem.Mode.DUNGEON_FILE) {
                        net.ledok.arenas_ld.dungeon.file.DungeonFileTool.sendSelectedView(context.player(),
                            stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT));
                    }
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetDungeonToolModePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ItemStack stack = payload.mainHand()
                    ? context.player().getMainHandItem()
                    : context.player().getOffhandItem();
                // Audit L22: builders only, as every other tool action (a forged tool got the file layout).
                if (stack.getItem() instanceof DungeonToolItem && BuilderAccess.canBuild(context.player())) {
                    int modeCount = DungeonToolItem.Mode.values().length;
                    int newMode = Math.floorMod(payload.mode(), modeCount);
                    DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
                    stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA,
                        data.switchMode(newMode, DungeonToolItem.Mode.COPY_SETTINGS.ordinal()));

                    DungeonToolItem.Mode mode = DungeonToolItem.Mode.values()[newMode];
                    DungeonToolItem.tell(context.player(), Component.translatable("message.arenas_ld.linker.mode_changed", mode.getName()));
                    if (mode == DungeonToolItem.Mode.DUNGEON_FILE) {
                        net.ledok.arenas_ld.dungeon.file.DungeonFileTool.sendSelectedView(context.player(),
                            stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT));
                    }
                }
            });
        });

        ArenasNetwork.registerServerReceiver(ModPackets.SetDungeonToolFileTargetPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                ItemStack stack = payload.mainHand() ? player.getMainHandItem() : player.getOffhandItem();
                if (stack.getItem() instanceof DungeonToolItem) {
                    net.ledok.arenas_ld.dungeon.file.DungeonFileTool.setTarget(player, stack, payload.room(), payload.action());
                }
            });
        });

        ArenasNetwork.registerServerReceiver(ModPackets.SetDungeonToolSpawnerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                ItemStack stack = payload.mainHand() ? player.getMainHandItem() : player.getOffhandItem();
                if (!(stack.getItem() instanceof DungeonToolItem)) {
                    return;
                }
                DungeonToolDataComponent data = stack.getOrDefault(DataComponentRegistry.DUNGEON_TOOL_DATA, DungeonToolDataComponent.DEFAULT);
                RoomControllerBlockEntity room = DungeonToolItem.sourceRoom(player.level(), data);
                if (room == null || !room.getSpawnerPositions().contains(payload.spawnerPos())
                        || !DungeonToolItem.Mode.MOB_SPAWN_POSITION.isValidSource(
                            BuilderAccess.ifLoaded(player.level(), payload.spawnerPos()))) {
                    DungeonToolItem.tell(player, Component.translatable("message.arenas_ld.dungeon_tool.pick_spawner"), room);
                    return;
                }
                stack.set(DataComponentRegistry.DUNGEON_TOOL_DATA, data
                    .withSpawner(payload.spawnerPos())
                    .withMode(DungeonToolItem.Mode.MOB_SPAWN_POSITION.ordinal()));
                DungeonToolItem.tell(player, Component.translatable("message.arenas_ld.configurator.spawner_selected",
                    payload.spawnerPos().toShortString()), room);
            });
        });

        ArenasNetwork.registerServerReceiver(ModPackets.OpenBlockMenuPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                // A permission or not-loaded refusal is told on its own (chat / action bar); the screen that asked
                // stays open then (the boss spawner's room list must survive a far room), except the equipment
                // editor, which waits for this reply to leave.
                boolean refused = !BuilderAccess.canBuild(player) || !player.level().isLoaded(payload.pos());
                // BuilderAccess: ops only, any distance, never loads a chunk.
                BlockEntity be = BuilderAccess.loaded(player, payload.pos());
                // The editor screens only: the tool screen's gear buttons, the boss spawner's room list and the
                // equipment editor's way back all land on one of these menus (rooms and boss spawners since 4.48.0).
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity
                        || be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity
                        || be instanceof RoomControllerBlockEntity
                        || be instanceof RaidBossSpawnerBlockEntity) {
                    ArenasMenus.open(player, (net.minecraft.world.MenuProvider) be);
                } else if (!refused || player.containerMenu instanceof net.ledok.arenas_ld.screen.EquipmentScreenHandler) {
                    // The block is gone (or never was an editor block): close whatever screen asked. The equipment
                    // editor relies on this reply to leave its screen, so never leave it hanging.
                    player.closeContainer();
                }
            });
        });

        // The mob spawner screen's Apply (4.48.0): mob id, count and wave. Spawn positions are sent only when the
        // builder changed them on the screen, so positions placed with the Dungeon Tool while the screen was open
        // are no longer overwritten by the screen's stale copy.
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.SpawnerSetBasicsPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var spawner = BuilderAccess.editable(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity.class);
                if (spawner == null) {
                    return;
                }
                net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition def = spawner.getEntityDefinition()
                    .withMobId(payload.mobId())
                    .withSpawnCount(payload.spawnCount())
                    .withWave(payload.wave());
                if (payload.spawnOffsets().isPresent()) {
                    def = def.withSpawnOffsets(payload.spawnOffsets().get());
                }
                spawner.setEntityDefinition(def.sanitized());
                markDirtyAndSync(player.level(), spawner);
                broadcastMobSpawnerSnapshot(player, spawner);
            });
        });

        ArenasNetwork.registerServerReceiver(MobSpawnerSetNamePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity spawner) {
                    spawner.setSpawnerName(payload.name());
                    markDirtyAndSync(world, spawner);
                    broadcastMobSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RoomRemoveSpawnerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.removeSpawner(payload.spawnerPos());
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RoomClearSpawnersPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.clearSpawners();
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RoomClearDoorPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.clearDoors();
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.RoomSetNamePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.setRoomName(payload.name());
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RoomResetPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room && world instanceof ServerLevel serverLevel) {
                    room.reset(serverLevel);
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RoomClearRespawnPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.clearRespawnPoints();
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.RoomSetRewardPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.setRoomReward(net.ledok.arenas_ld.dungeon.room.RoomRewardConfig.sanitized(payload.reward()));
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.RoomSetObjectivePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    // The protect position and the goal zone are set in-world with the Dungeon Tool; the screen
                    // payload never carries them, so sanitized() keeps whatever the server already has.
                    room.setObjective(payload.objective().sanitized(room.getObjective()));
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.RoomClearProtectPosPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.setProtectPos(null);
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.RoomClearZonePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof RoomControllerBlockEntity room) {
                    room.setZone(null, null);
                    markDirtyAndSync(world, room);
                    broadcastRoomControllerSnapshot(player, room);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(UpdateMobSpawnerEntityDefPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity spawner) {
                    spawner.setEntityDefinition(spawner.getEntityDefinition()
                        .withMobId(payload.mobId())
                        .withSpawnCount(payload.spawnCount())
                        .withWave(payload.wave())
                        .withSpawnOffsets(payload.spawnOffsets()).sanitized());
                    markDirtyAndSync(world, spawner);
                    broadcastMobSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(UpdateDbsEntityDefPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner) {
                    spawner.setEntityDefinition(spawner.getEntityDefinition().withMobId(payload.mobId()).withWave(payload.wave()).sanitized());
                    markDirtyAndSync(world, spawner);
                    broadcastDungeonBossSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(DbsRemoveRoomPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner) {
                    spawner.removeRoom(payload.roomPos());
                    markDirtyAndSync(world, spawner);
                    broadcastDungeonBossSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(DbsMoveRoomPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner) {
                    spawner.moveRoom(payload.fromIndex(), payload.toIndex());
                    markDirtyAndSync(world, spawner);
                    broadcastDungeonBossSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.dungeon.packet.DbsSetRoomMarkerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner) {
                    spawner.setRoomMarker(payload.roomPos(), payload.isFinal());
                    markDirtyAndSync(world, spawner);
                    broadcastDungeonBossSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(DbsClearRoomsPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                Level world = player.level();
                BlockEntity be = BuilderAccess.editable(player, payload.blockPos());
                if (be instanceof net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner) {
                    spawner.clearRooms();
                    markDirtyAndSync(world, spawner);
                    broadcastDungeonBossSpawnerSnapshot(player, spawner);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(CreateLobbyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.createLobby(player);
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(JoinLobbyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.joinLobby(player, payload.lobbyId());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(InvitePlayerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    boolean invited = controller.invitePlayer(player, payload.inviteeUuid());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                    if (invited) {
                        Lobby lobby = controller.getLobbies().stream()
                            .filter(l -> l.isOwner(player.getUUID())).findFirst().orElse(null);
                        ServerPlayer invitee = player.server.getPlayerList().getPlayer(payload.inviteeUuid());
                        if (lobby != null && invitee != null) {
                            notifyInvite(controller, player, invitee, lobby);
                        }
                    }
                }
            });
        });

        ArenasNetwork.registerServerReceiver(AcceptInvitePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.acceptInvite(player, payload.lobbyId());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(DeclineInvitePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.declineInvite(player, payload.lobbyId());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RequestJoinPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.requestJoin(player, payload.lobbyId());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(AcceptJoinRequestPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.acceptJoinRequest(player, payload.requesterUuid());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(DeclineJoinRequestPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.declineJoinRequest(player, payload.requesterUuid());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(LeaveLobbyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controllerToLeave(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.leaveLobby(player);
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(KickFromLobbyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.kickFromLobby(player, payload.targetUuid());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetLobbyTierPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.setLobbyTier(player, payload.tier());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetLobbyHardcorePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.setLobbyHardcore(player, payload.hardcore());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetLobbyVisibilityPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    controller.setLobbyVisibility(player, payload.visibility());
                    markDirtyAndSync(world, controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(ToggleReadyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    performToggleReady(player, controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(StartRunPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                var controller = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.blockPos(),
                    net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity.class);
                if (controller != null) {
                    Level world = controller.getLevel();
                    performStartRun(player, controller);
                }
            });
        });

        // Dungeon admin screen. AdminScreens.controller finds the controller the open admin screen
        // is bound to, which may be in another dimension than the player.
        ArenasNetwork.registerServerReceiver(AddDungeonInstancePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    // Manual admin add has no dimension field; the typed position is in the
                    // controller's own dimension. (Cross-dimension instances go through the linker.)
                    controller.addInstance(payload.instancePos(), controller.getLevel().dimension());
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(RemoveDungeonInstancePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean removed = controller.removeInstance(payload.instancePos());
                    if (removed && controller.getPendingInstanceRemovals().contains(payload.instancePos())) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.pending_removal")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(MoveDungeonInstancePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    controller.moveInstance(payload.instancePos(), payload.direction());
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetCooldownTicksPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setCooldownTicks(payload.ticks());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetCloseTimerSecondsPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setCloseTimerSeconds(payload.seconds());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetMaxPartySizePayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setMaxPartySize(payload.size());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetRespawnTimeTicksPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setRespawnTimeTicks(payload.ticks());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetDeathTimePenaltyPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setDeathTimePenaltyTicks(payload.ticks());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetHpScalePerPlayerPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setHpScalePerPlayer(payload.scale());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetInviteExpiryTicksPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    boolean accepted = controller.setInviteExpiryTicks(payload.ticks());
                    if (!accepted) {
                        player.sendSystemMessage(Component.translatable("message.arenas_ld.dungeon_controller_admin.invalid_value")
                            .withStyle(ChatFormatting.YELLOW));
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                }
            });
        });

        ArenasNetwork.registerServerReceiver(SetTierConfigPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                DungeonControllerBlockEntity controller = AdminScreens.controller(player, payload.controllerPos(),
                    DungeonControllerBlockEntity.class);
                if (controller != null) {
                    TierConfig config = payload.config();
                    controller.setTierConfig(payload.tier(), config.withRewardCommands(
                        net.ledok.arenas_ld.util.RewardCommands.sanitize(config.rewardCommands())));
                    markDirtyAndSync(controller.getLevel(), controller);
                    broadcastDungeonControllerAdminSnapshot(controller);
                    broadcastDungeonControllerSnapshot(player, controller);
                }
            });
        });
        // A lobby member's rental build pick.
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetRentalChoicePayload.TYPE, (payload, context) ->
            context.execute(() -> {
                Component refusal = net.ledok.arenas_ld.util.RunRentals.choose(context.player(), payload.controller(),
                    payload.kitId(), payload.spells());
                if (refusal != null) {
                    context.player().displayClientMessage(refusal.copy().withStyle(net.minecraft.ChatFormatting.RED), false);
                }
            }));
        // A lobby member opens the rental kit preview.
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.RequestRentalPreviewPayload.TYPE, (payload, context) ->
            context.execute(() -> {
                var preview = net.ledok.arenas_ld.util.RunRentals.preview(context.player(), payload.controller());
                if (preview != null) {
                    ArenasNetwork.sendToPlayer(context.player(), preview);
                }
            }));
        // A lobby owner opens the invite picker (4.40.3).
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.RequestInviteCandidatesPayload.TYPE, (payload, context) ->
            context.execute(() -> {
                var list = net.ledok.arenas_ld.util.InviteCandidates.build(context.player(), payload.controller());
                // Always an answer (4.40.8): an empty list instead of a picker left on "Loading…".
                ArenasNetwork.sendToPlayer(context.player(), list != null ? list
                    : new net.ledok.arenas_ld.packet.InviteCandidatesPayload(payload.controller(), java.util.List.of()));
            }));
        // A dungeon or raid admin screen's breakable blocks list.
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetBreakableBlocksPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                BlockEntity be = AdminScreens.controller(player, payload.controllerPos(), BlockEntity.class);
                if (be instanceof net.ledok.arenas_ld.activity.ActivityHost host) {
                    Component refusal = net.ledok.arenas_ld.activity.ActivityAdmin.applyBreakableBlocks(host,
                        new net.ledok.arenas_ld.util.BreakableBlocks(payload.mode(), payload.blocks()), player.getGameProfile().getName());
                    if (refusal != null) {
                        player.displayClientMessage(refusal.copy().withStyle(net.minecraft.ChatFormatting.RED), false);
                    }
                }
            });
        });
        // A dungeon or raid admin screen's run settings (rental mode, base loot rolls).
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetRunSettingsPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (!player.hasPermissions(2)) {
                    return;
                }
                BlockEntity be = AdminScreens.controller(player, payload.controllerPos(), BlockEntity.class);
                if (be instanceof net.ledok.arenas_ld.activity.ActivityHost host) {
                    Component refusal = net.ledok.arenas_ld.activity.ActivityAdmin.applyRunSettings(host, payload.settings(),
                        player.getGameProfile().getName());
                    if (refusal != null) {
                        player.displayClientMessage(refusal.copy().withStyle(net.minecraft.ChatFormatting.RED), false);
                    }
                }
            });
        });
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetActivityInfoPayload.TYPE, (payload, context) -> {
            context.execute(() -> applyActivityInfo(context.player(), payload));
        });
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.RunDetailsClosedPayload.TYPE, (payload, context) ->
            context.execute(() -> net.ledok.arenas_ld.stats.RunDetails.closed(context.player())));
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.RunTimelinePayload.Request.TYPE, (payload, context) ->
            context.execute(() -> net.ledok.arenas_ld.stats.RunDetails.timeline(context.player(), payload.player(), payload.from())));
        // A lobby owner's run modifier toggle, for any controller type (the lobby screen it came from).
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetLobbyModifierPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                BlockEntity be = net.ledok.arenas_ld.activity.LobbyScreens.controller(player, payload.controllerPos(), BlockEntity.class);
                boolean changed = switch (be) {
                    case net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity dungeon ->
                        dungeon.setLobbyModifier(player, payload.modifier(), payload.on());
                    case net.ledok.arenas_ld.raid.blockentity.RaidControllerBlockEntity raid ->
                        raid.setLobbyModifier(player, payload.modifier(), payload.on());
                    case net.ledok.arenas_ld.arena.blockentity.ArenaControllerBlockEntity arena ->
                        arena.setLobbyModifier(player, payload.modifier(), payload.on());
                    case null, default -> false;
                };
                if (changed && be instanceof net.ledok.arenas_ld.activity.ActivityHost host) {
                    host.syncViewers();
                }
            });
        });
        // Any spawner's "Scale minions" switch (op only, like every spawner edit).
        ArenasNetwork.registerServerReceiver(net.ledok.arenas_ld.packet.SetMinionScalingPayload.TYPE, (payload, context) -> {
            context.execute(() -> {
                ServerPlayer player = context.player();
                if (BuilderAccess.editable(player, payload.spawnerPos())
                    instanceof net.ledok.arenas_ld.util.MinionScalingHost spawner) {
                    spawner.setScalesMinions(payload.scale());
                }
            });
        });
    }

    /**
     * Admin name and activity id for any controller type (the id is kept unique; a refusal is
     * explained in chat). Then everyone looking at the controller gets fresh data: its block
     * update, lobby screens and admin screens.
     */
    private static void applyActivityInfo(ServerPlayer player, net.ledok.arenas_ld.packet.SetActivityInfoPayload payload) {
        if (!player.hasPermissions(2)) {
            return;
        }
        BlockEntity be = AdminScreens.controller(player, payload.controllerPos(), BlockEntity.class);
        if (!(be instanceof net.ledok.arenas_ld.activity.ActivityHost host)) {
            return;
        }
        host.setActivityName(payload.name());
        // A blank id field means "leave it" (only possible before the controller's first tick).
        Component refusal = payload.activityId().isBlank() ? null
            : net.ledok.arenas_ld.activity.ActivityRegistry.changeId(host, payload.activityId());
        if (refusal != null) {
            player.sendSystemMessage(refusal.copy().withStyle(ChatFormatting.YELLOW));
        }
        host.syncViewers();
    }

    private static void markDirtyAndSync(Level world, BlockEntity blockEntity) {
        blockEntity.setChanged();
        world.sendBlockUpdated(blockEntity.getBlockPos(), blockEntity.getBlockState(), blockEntity.getBlockState(), 3);
    }

    public static void broadcastDungeonControllerSnapshot(ServerPlayer actor, net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller) {
        if (actor.server == null) {
            return;
        }
        for (ServerPlayer target : net.ledok.arenas_ld.activity.LobbyScreens.viewers(controller)) {
            ArenasNetwork.sendToPlayer(target, new DungeonControllerSnapshotPayload(controller.getScreenOpeningData(target)));
        }
    }

    private static final int CHAT_ACCENT = 0xA98BE8;
    private static final int CHAT_GOOD = 0x86D36C;
    private static final int CHAT_DANGER = 0xE8624A;

    /** Toggles ready, syncs, and chats the "(ready/total)" result with a clickable toggle to the party. */
    public static void performToggleReady(ServerPlayer player, net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller) {
        if (!controller.toggleReady(player)) {
            return;
        }
        markDirtyAndSync(controller.getLevel(), controller);
        broadcastDungeonControllerSnapshot(player, controller);
        if (!(controller.getLevel() instanceof ServerLevel level)) {
            return;
        }
        net.ledok.arenas_ld.dungeon.lobby.Lobby lobby = controller.getLobbies().stream()
            .filter(l -> l.isMember(player.getUUID())).findFirst().orElse(null);
        if (lobby == null) {
            return;
        }
        boolean nowReady = lobby.readyMembers().contains(player.getUUID());
        String name = player.getGameProfile().getName();
        Component toggle = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.lobby.button.toggle_ready"), CHAT_ACCENT,
            net.ledok.arenas_ld.util.LobbyChatActions.readyCommand(level, controller.getBlockPos()),
            Component.translatable("message.arenas_ld.lobby.button.toggle_ready.hover"));
        Component msg = Component.translatable(
            nowReady ? "message.arenas_ld.lobby.party_ready" : "message.arenas_ld.lobby.party_unready",
            name, lobby.readyMembers().size(), lobby.members().size()).append(" ").append(toggle);
        controller.notifyLobbyMembers(lobby, msg);
    }

    /**
     * Owner starts the run (or queues). With a start countdown ({@code run_prepare_seconds}) the instance is held and
     * its chunks load first ({@link net.ledok.arenas_ld.util.RunPreparation}); on launch the controller screen closes
     * for all members.
     */
    public static void performStartRun(ServerPlayer player, net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller) {
        if (!(controller.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }
        Lobby lobby = controller.getLobbies().stream()
            .filter(l -> l.isOwner(player.getUUID())).findFirst().orElse(null);
        if (lobby == null) {
            return;
        }
        if (net.ledok.arenas_ld.util.RunPreparation.enabled()) {
            controller.startRun(player, null, true).ifPresent(instancePos -> prepareDungeon(serverLevel, controller, lobby, instancePos));
        } else {
            controller.startRun(player).ifPresent(instancePos -> launchDungeon(serverLevel, controller, lobby, instancePos));
        }
        markDirtyAndSync(controller.getLevel(), controller);
        broadcastDungeonControllerSnapshot(player, controller);
    }

    private static void prepareDungeon(ServerLevel serverLevel, net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller,
                                       Lobby lobby, net.minecraft.core.BlockPos instancePos) {
        ServerLevel dbsLevel = serverLevel.getServer().getLevel(controller.getInstanceDimension(instancePos));
        if (dbsLevel == null) {
            controller.notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.dungeon.loss_spawner_missing"));
            return;
        }
        UUID lobbyId = lobby.lobbyId();
        java.util.Set<UUID> party = new java.util.HashSet<>(lobby.members());
        controller.holdForPreparation(lobbyId, instancePos);
        boolean began = net.ledok.arenas_ld.util.RunPreparation.begin(serverLevel.getServer(), lobbyId,
            DungeonRunLifecycle.preloadChunks(dbsLevel, instancePos, net.ledok.arenas_ld.util.RunPreparation.radius()),
            new net.ledok.arenas_ld.util.RunPreparation.Hooks() {
                @Override
                public java.util.Collection<UUID> members() {
                    return party;
                }

                @Override
                public String activity() {
                    return String.valueOf(controller.activityId());
                }

                @Override
                public java.util.Set<net.ledok.arenas_ld.util.RunPreparation.HeldChunk> arrival() {
                    return DungeonRunLifecycle.arrivalChunks(dbsLevel, instancePos);
                }

                @Override
                public @org.jetbrains.annotations.Nullable Component problem(net.minecraft.server.MinecraftServer server) {
                    if (controller.isRemoved()) {
                        return Component.translatableWithFallback("message.arenas_ld.run.prepare.gone", "the lobby is gone");
                    }
                    Lobby current = controller.getLobbies().stream().filter(l -> l.lobbyId().equals(lobbyId)).findFirst().orElse(null);
                    return net.ledok.arenas_ld.util.RunPreparation.partyProblem(server, current, party, true);
                }

                @Override
                public void launch(net.minecraft.server.MinecraftServer server) {
                    controller.holdForPreparation(lobbyId, null);
                    Lobby current = controller.getLobbies().stream().filter(l -> l.lobbyId().equals(lobbyId)).findFirst().orElse(null);
                    ServerPlayer owner = current != null ? server.getPlayerList().getPlayer(current.ownerUuid()) : null;
                    if (owner != null) {
                        // Every check again (tier, gates, readiness); the loaded instance when it's still free.
                        Lobby launching = current;
                        controller.startRun(owner, instancePos, false)
                            .ifPresent(pos -> launchDungeon(serverLevel, controller, launching, pos));
                        broadcastDungeonControllerSnapshot(owner, controller);
                    }
                    markDirtyAndSync(controller.getLevel(), controller);
                }

                @Override
                public void cancelled(net.minecraft.server.MinecraftServer server, Component reason) {
                    controller.holdForPreparation(lobbyId, null);
                    markDirtyAndSync(controller.getLevel(), controller);
                }

                @Override
                public void closeScreens(net.minecraft.server.MinecraftServer server) {
                    var close = new net.ledok.arenas_ld.dungeon.packet.DungeonCloseScreenPayload(controller.getBlockPos());
                    for (UUID member : party) {
                        ServerPlayer player = server.getPlayerList().getPlayer(member);
                        if (player != null) {
                            ArenasNetwork.sendToPlayer(player, close);
                        }
                    }
                }
            });
        if (!began) {
            controller.holdForPreparation(lobbyId, null);
        }
    }

    /** Starts the dungeon run on {@code instancePos} and closes the members' screens. */
    private static void launchDungeon(ServerLevel serverLevel, net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller,
                                      Lobby lobby, net.minecraft.core.BlockPos instancePos) {
        List<UUID> party = new ArrayList<>(lobby.members());
        // The DBS may live in a different dimension than the controller.
        ServerLevel dbsLevel = serverLevel.getServer().getLevel(controller.getInstanceDimension(instancePos));
        if (dbsLevel == null) {
            controller.finishLaunch(lobby.lobbyId(), false);
            controller.notifyLobbyMembers(lobby, Component.translatable("message.arenas_ld.dungeon.loss_spawner_missing"));
            return;
        }
        DungeonRun run = null;
        try {
            ServerLevel startLevel = dbsLevel;
            run = net.ledok.arenas_ld.util.RunEffects.during(lobby.modifiers(), () -> DungeonRunLifecycle.startRun(
                startLevel, controller, instancePos, party,
                lobby.selectedTier(), lobby.hardcoreEnabled(), lobby.ownerName(), lobby.modifiers(), lobby));
        } finally {
            controller.finishLaunch(lobby.lobbyId(), run != null);
        }
        if (run == null) {
            ArenasLdMod.LOGGER.warn("startRun failed for lobby {}", lobby.lobbyId());
            return;
        }
        net.ledok.arenas_ld.dungeon.packet.DungeonCloseScreenPayload closePayload =
            new net.ledok.arenas_ld.dungeon.packet.DungeonCloseScreenPayload(controller.getBlockPos());
        for (UUID memberUuid : party) {
            ServerPlayer member = serverLevel.getServer().getPlayerList().getPlayer(memberUuid);
            if (member != null) {
                ArenasNetwork.sendToPlayer(member, closePayload);
            }
        }
    }

    /** Chats a clickable invite to the invitee so they see it even without the controller screen open. */
    public static void notifyInvite(net.ledok.arenas_ld.dungeon.blockentity.DungeonControllerBlockEntity controller,
                                    ServerPlayer inviter, ServerPlayer invitee, Lobby lobby) {
        if (!(controller.getLevel() instanceof ServerLevel level)) {
            return;
        }
        net.minecraft.core.BlockPos pos = controller.getBlockPos();
        Component accept = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.lobby.button.accept"), CHAT_GOOD,
            net.ledok.arenas_ld.util.LobbyChatActions.acceptCommand(level, pos, lobby.lobbyId()),
            Component.translatable("message.arenas_ld.lobby.button.accept.hover"));
        Component decline = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.lobby.button.decline"), CHAT_DANGER,
            net.ledok.arenas_ld.util.LobbyChatActions.declineCommand(level, pos, lobby.lobbyId()),
            Component.translatable("message.arenas_ld.lobby.button.decline.hover"));
        Component open = net.ledok.arenas_ld.util.LobbyChatActions.button(
            Component.translatable("message.arenas_ld.lobby.button.open"), CHAT_ACCENT,
            net.ledok.arenas_ld.util.LobbyChatActions.openCommand(level, pos),
            Component.translatable("message.arenas_ld.lobby.button.open.hover"));
        String dungeonName = controller.getDungeonName();
        Component dungeonDisplay = dungeonName.isBlank()
            ? Component.translatable("message.arenas_ld.lobby.unnamed_dungeon")
            : Component.literal(dungeonName);
        net.minecraft.network.chat.MutableComponent invited = Component.translatable("message.arenas_ld.lobby.invited",
            inviter.getGameProfile().getName(), dungeonDisplay, lobby.selectedTier().name());
        if (lobby.hardcoreEnabled()) {
            invited.append(" ").append(Component.translatable("message.arenas_ld.lobby.invited.hardcore").withStyle(ChatFormatting.RED));
        }
        invitee.sendSystemMessage(invited);
        invitee.sendSystemMessage(Component.empty().append(accept).append(" ").append(decline).append(" ").append(open));
    }

    /**
     * Who gets a room/spawner editor snapshot (4.48.0): ops who have that block's menu open, in the block's level.
     * The snapshot carries reward commands, loot tables and mob setups, which other players have no business seeing,
     * and nobody else needs it. The editor's sub-screens (rewards, attributes) keep the block's menu open, so they
     * are covered.
     */
    private static boolean watches(ServerPlayer target, BlockEntity be,
                                   Class<? extends net.minecraft.world.inventory.AbstractContainerMenu> menuType,
                                   java.util.function.Function<net.minecraft.world.inventory.AbstractContainerMenu, net.minecraft.core.BlockPos> menuPos) {
        return target.level() == be.getLevel()
            && menuType.isInstance(target.containerMenu)
            && be.getBlockPos().equals(menuPos.apply(target.containerMenu))
            && BuilderAccess.canBuild(target);
    }

    /** Fresh room data to the ops whose room screen shows it. The loot table list was sent when the screen opened. */
    public static void broadcastRoomControllerSnapshot(@Nullable ServerPlayer actor, RoomControllerBlockEntity room) {
        net.minecraft.server.MinecraftServer server = room.getLevel() == null ? null : room.getLevel().getServer();
        if (server == null) {
            return;
        }
        RoomControllerSnapshotPayload payload = null;
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (watches(target, room, net.ledok.arenas_ld.dungeon.screen.RoomControllerScreenHandler.class,
                    m -> ((net.ledok.arenas_ld.dungeon.screen.RoomControllerScreenHandler) m).getBlockPos())) {
                if (payload == null) {
                    payload = new RoomControllerSnapshotPayload(room.getSnapshotData());
                }
                ArenasNetwork.sendToPlayer(target, payload);
            }
        }
    }

    /** Fresh spawner data to the ops whose mob spawner screen shows it. */
    public static void broadcastMobSpawnerSnapshot(
        @Nullable ServerPlayer actor,
        net.ledok.arenas_ld.dungeon.blockentity.MobSpawnerBlockEntity spawner
    ) {
        net.minecraft.server.MinecraftServer server = spawner.getLevel() == null ? null : spawner.getLevel().getServer();
        if (server == null) {
            return;
        }
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (watches(target, spawner, net.ledok.arenas_ld.dungeon.screen.MobSpawnerScreenHandler.class,
                    m -> ((net.ledok.arenas_ld.dungeon.screen.MobSpawnerScreenHandler) m).getBlockPos())) {
                ArenasNetwork.sendToPlayer(target, new MobSpawnerSnapshotPayload(spawner.getScreenOpeningData(target)));
            }
        }
    }

    /** Fresh boss spawner data to the ops whose boss spawner screen shows it. */
    public static void broadcastDungeonBossSpawnerSnapshot(
        @Nullable ServerPlayer actor,
        net.ledok.arenas_ld.dungeon.blockentity.DungeonBossSpawnerBlockEntity spawner
    ) {
        net.minecraft.server.MinecraftServer server = spawner.getLevel() == null ? null : spawner.getLevel().getServer();
        if (server == null) {
            return;
        }
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (watches(target, spawner, net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerScreenHandler.class,
                    m -> ((net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerScreenHandler) m).getBlockPos())) {
                ArenasNetwork.sendToPlayer(target, new DungeonBossSpawnerSnapshotPayload(spawner.getScreenOpeningData(target)));
            }
        }
    }

    /** The admin data, built once, to the ops whose admin screen shows this controller (and nobody else). */
    private static void broadcastDungeonControllerAdminSnapshot(DungeonControllerBlockEntity controller) {
        controller.syncAdminViewers();
    }
}
