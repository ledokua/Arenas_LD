package net.ledok.arenas_ld.dungeon.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerData;
import net.ledok.arenas_ld.dungeon.screen.DungeonBossSpawnerScreenHandler;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.AttributeProvider;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.EquipmentProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class DungeonBossSpawnerBlockEntity extends BlockEntity implements AttributeProvider, EquipmentProvider, ExtendedMenuProvider<DungeonBossSpawnerData>,
    net.ledok.arenas_ld.util.MinionScalingHost,
    net.ledok.arenas_ld.util.BrokenSave.Holder {
    /** The State tag that failed to parse at the last load, written back unchanged until dealt with (see BrokenSave). */
    private final transient net.ledok.arenas_ld.util.BrokenSave brokenSave = new net.ledok.arenas_ld.util.BrokenSave();
    /** Whether this spawner's mobs pass their scaling on to their minions (see MinionScalingHost). */
    private boolean scaleMinions = true;

    @Override
    public boolean scalesMinions() {
        return scaleMinions;
    }

    @Override
    public void setScalesMinions(boolean scale) {
        this.scaleMinions = scale;
        setChanged();
        if (level != null) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }


    private EntityDefinition entityDefinition = EntityDefinition.DEFAULT.withMobId("minecraft:zombie");
    private BlockPos entranceOffset = BlockPos.ZERO;
    private ResourceKey<Level> entranceDimension = Level.OVERWORLD;
    private final List<BlockPos> roomOffsets = new ArrayList<>();
    /** Branching mode markers: the room players enter first, and the room whose clear wins the run. */
    @Nullable private BlockPos startRoomOffset = null;
    @Nullable private BlockPos finalRoomOffset = null;
    /** 4.53.0: the dungeon file this instance runs (docs/DUNGEON-FILES.md); null = the linked Room Controllers. */
    @Nullable private net.minecraft.resources.ResourceLocation dungeonFileId = null;
    /** The file placed here, built on first use and kept while a run is in it (see {@link #fileDungeon()}). */
    @Nullable private net.ledok.arenas_ld.dungeon.file.FileDungeon fileDungeon = null;
    /**
     * 4.61.0 (audit M4): the run on this instance, set by the run lifecycle on each of its ticks: while it isn't
     * finished, {@link #fileDungeon()} keeps the instance it has (not only while a room is busy), so a {@code /reload}
     * or a Dungeon Tool save mid-run can't move the rooms under the party. Not saved: after a restart the first run
     * tick sets it again, and the file is built once from what is loaded then.
     */
    @Nullable private transient net.ledok.arenas_ld.dungeon.run.DungeonRun fileDungeonRun = null;
    /** File room states loaded from the save, applied when the file dungeon is built. */
    private final java.util.Map<String, net.ledok.arenas_ld.dungeon.room.RoomState.Saved> savedFileRooms = new java.util.HashMap<>();

    public DungeonBossSpawnerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.DUNGEON_BOSS_SPAWNER_BLOCK_ENTITY, pos, state);
    }

    /** Mark dirty for saving and push a block update so clients (overlay, screens) refresh. */
    private void markDirtyAndSync() {
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    public EntityDefinition getEntityDefinition() { return entityDefinition; }

    /** The linked dungeon file's id, or null for a block-built dungeon. */
    @Nullable
    public net.minecraft.resources.ResourceLocation getDungeonFileId() {
        return dungeonFileId;
    }

    /**
     * Links a dungeon file (null unlinks). Runs then take their rooms from the file and ignore linked Room
     * Controllers. Don't change it during a run: the run's room states go.
     */
    public void setDungeonFileId(@Nullable net.minecraft.resources.ResourceLocation id) {
        if (java.util.Objects.equals(id, dungeonFileId)) {
            return;
        }
        this.dungeonFileId = id;
        this.fileDungeon = null;
        this.savedFileRooms.clear();
        markDirtyAndSync();
    }

    /**
     * The linked file placed at this spawner, or null when no file is linked or it isn't loaded (or doesn't parse).
     * Built from the loaded file on first use; rebuilt from a newer file (after {@code /reload}) only while no room
     * is running or cleared and no run is on this instance (4.61.0, audit M4), so a run keeps the rooms it started
     * with. While a run is on it, the built file is kept even if the file is no longer loaded.
     */
    @Nullable
    public net.ledok.arenas_ld.dungeon.file.FileDungeon fileDungeon() {
        if (dungeonFileId == null) {
            return null;
        }
        if (fileDungeon != null && (fileDungeonPinned() || !fileDungeon.idle())) {
            return fileDungeon;
        }
        var entry = net.ledok.arenas_ld.dungeon.file.DungeonFiles.get(dungeonFileId);
        var file = entry == null ? null : entry.file();
        if (file == null) {
            fileDungeon = null;
            return null;
        }
        if (fileDungeon == null || fileDungeon.file() != file) {
            fileDungeon = net.ledok.arenas_ld.dungeon.file.FileDungeon.build(dungeonFileId, file, worldPosition,
                savedFileRooms, this::setChanged);
            savedFileRooms.clear();
        }
        return fileDungeon;
    }

    /**
     * 4.61.0 (audit M4): keeps the file dungeon for {@code run} while it isn't finished (null lets go: a new run
     * starting here, which may take a newer file). See {@link #fileDungeonRun}.
     */
    public void pinFileDungeon(@Nullable net.ledok.arenas_ld.dungeon.run.DungeonRun run) {
        this.fileDungeonRun = run;
    }

    private boolean fileDungeonPinned() {
        return fileDungeonRun != null && !fileDungeonRun.isFinished();
    }

    public void setEntityDefinition(EntityDefinition def) {
        this.entityDefinition = def;
        markDirtyAndSync();
    }

    /**
     * Takes another boss spawner's boss setup (Dungeon Tool copy-settings mode): mob, attributes, equipment,
     * summon data and minion scaling. The boss spawn position, entrance, linked rooms and start/final room markers
     * stay this spawner's own.
     */
    public net.ledok.arenas_ld.util.ConfigCopy copyConfigFrom(DungeonBossSpawnerBlockEntity source) {
        net.ledok.arenas_ld.util.ConfigCopy copy = new net.ledok.arenas_ld.util.ConfigCopy();
        this.entityDefinition = copy.entity(entityDefinition, source.entityDefinition, false);
        copy.compare("scale_minions", scaleMinions, source.scaleMinions);
        this.scaleMinions = source.scaleMinions;
        if (copy.any()) {
            markDirtyAndSync();
        }
        return copy;
    }

    @Override
    public List<AttributeData> getAttributes() {
        return entityDefinition.attributes();
    }

    @Override
    public void setAttributes(List<AttributeData> attrs) {
        setEntityDefinition(entityDefinition.withAttributes(attrs));
    }

    @Override
    public EquipmentData getEquipment() {
        return entityDefinition.equipment();
    }

    @Override
    public void setEquipment(EquipmentData eq) {
        setEntityDefinition(entityDefinition.withEquipment(eq));
    }

    public BlockPos getEntranceOffset() { return entranceOffset; }

    public ResourceKey<Level> getEntranceDimension() { return entranceDimension; }

    public BlockPos getAbsoluteEntrancePos() {
        return worldPosition.offset(entranceOffset);
    }

    public void setEntrancePosition(BlockPos absolutePos, ResourceKey<Level> dim) {
        this.entranceOffset = absolutePos.subtract(worldPosition);
        this.entranceDimension = dim;
        markDirtyAndSync();
    }

    public List<BlockPos> getRooms() {
        List<BlockPos> absoluteRooms = new ArrayList<>(roomOffsets.size());
        for (BlockPos roomOffset : roomOffsets) {
            absoluteRooms.add(worldPosition.offset(roomOffset));
        }
        return Collections.unmodifiableList(absoluteRooms);
    }

    public List<BlockPos> getRoomOffsets() {
        return Collections.unmodifiableList(roomOffsets);
    }

    /** Room name per position in {@link #getRooms()} (blank if unset or the controller isn't loaded). */
    public List<String> getRoomNames() {
        List<String> names = new ArrayList<>(roomOffsets.size());
        for (BlockPos absolutePos : getRooms()) {
            String name = "";
            // isLoaded first: never load a room's chunk just to read its name (the screen opens from anywhere).
            if (getLevel() != null && net.ledok.arenas_ld.dungeon.build.BuilderAccess.ready(getLevel(), absolutePos)
                    && getLevel().getBlockEntity(absolutePos) instanceof RoomControllerBlockEntity room) {
                name = room.getRoomName();
            }
            names.add(name);
        }
        return names;
    }

    public boolean addRoom(BlockPos absolutePos) {
        BlockPos roomOffset = absolutePos.subtract(worldPosition);
        if (roomOffsets.contains(roomOffset)) return false;
        roomOffsets.add(roomOffset);
        markDirtyAndSync();
        return true;
    }

    public boolean removeRoom(BlockPos absolutePos) {
        BlockPos roomOffset = absolutePos.subtract(worldPosition);
        boolean removed = roomOffsets.remove(roomOffset);
        if (removed) {
            if (roomOffset.equals(startRoomOffset)) startRoomOffset = null;
            if (roomOffset.equals(finalRoomOffset)) finalRoomOffset = null;
            markDirtyAndSync();
        }
        return removed;
    }

    @Nullable
    public BlockPos getAbsoluteStartRoomPos() {
        return startRoomOffset == null ? null : worldPosition.offset(startRoomOffset);
    }

    @Nullable
    public BlockPos getAbsoluteFinalRoomPos() {
        return finalRoomOffset == null ? null : worldPosition.offset(finalRoomOffset);
    }

    /** Toggle semantics: marking the already-marked room clears the marker; marking another moves it. */
    public void setRoomMarker(BlockPos absoluteRoomPos, boolean isFinal) {
        BlockPos roomOffset = absoluteRoomPos.subtract(worldPosition);
        if (!roomOffsets.contains(roomOffset)) return;
        if (isFinal) {
            finalRoomOffset = roomOffset.equals(finalRoomOffset) ? null : roomOffset;
        } else {
            startRoomOffset = roomOffset.equals(startRoomOffset) ? null : roomOffset;
        }
        markDirtyAndSync();
    }

    public boolean moveRoom(int from, int to) {
        if (from < 0 || from >= roomOffsets.size() || to < 0 || to >= roomOffsets.size()) return false;
        if (from == to) return false;
        BlockPos moved = roomOffsets.remove(from);
        roomOffsets.add(to, moved);
        markDirtyAndSync();
        return true;
    }

    public void clearRooms() {
        if (!roomOffsets.isEmpty()) {
            roomOffsets.clear();
            startRoomOffset = null;
            finalRoomOffset = null;
            markDirtyAndSync();
        }
    }

    @Nullable
    public LivingEntity spawnSingleScaled(ServerLevel world, double healthMultiplier) {
        Optional<EntityType<?>> entityTypeOpt = EntityType.byString(this.entityDefinition.mobId());
        if (entityTypeOpt.isEmpty()) {
            ArenasLdMod.LOGGER.warn("DungeonBossSpawner (v4.0): invalid mob ID {} at {}", entityDefinition.mobId(), worldPosition);
            return null;
        }

        Entity mob = entityTypeOpt.get().create(world);
        if (!(mob instanceof LivingEntity living)) {
            ArenasLdMod.LOGGER.warn("DungeonBossSpawner (v4.0): not a LivingEntity: {}", entityDefinition.mobId());
            return null;
        }

        net.ledok.arenas_ld.util.RunSplits.applyNbt(living, entityDefinition.nbt());
        EntityEquipmentHelper.applyScaledAttributes(
            living, entityDefinition.attributes(), world.registryAccess(), healthMultiplier, 1.0, 1.0);
        EntityEquipmentHelper.applyAllEquipment(living, entityDefinition.equipment());

        living.heal(living.getMaxHealth());
        // Owned by the run: never let vanilla despawn or convert the boss.
        EntityEquipmentHelper.markRunMob(living);
        net.ledok.arenas_ld.stats.RunStats.markBoss(living);
        net.ledok.arenas_ld.util.RunSplits.markRoot(living, entityDefinition.splitStrength());
        // For its minions: what reached its own health (damage to players is scaled per run).
        net.ledok.arenas_ld.util.RunMinions.recordScale(living, this,
            EntityEquipmentHelper.setsMaxHealth(entityDefinition.attributes()) ? healthMultiplier : 1.0, 1.0);

        Vec3 spawnPos = EntityEquipmentHelper.resolveBossSpawnPos(worldPosition, entityDefinition.spawnOffsets());
        living.moveTo(spawnPos.x, spawnPos.y, spawnPos.z, world.random.nextFloat() * 360.0F, 0.0F);

        if (!world.addFreshEntity(living)) {
            ArenasLdMod.LOGGER.warn(
                "DungeonBossSpawner (v4.0): failed to add entity {} to world at {}",
                entityDefinition.mobId(),
                worldPosition
            );
            return null;
        }
        MobSpawnerBlockEntity.addToArenasTeam(world, living);
        return living;
    }

    private record State(
        EntityDefinition entity,
        BlockPos entranceOffset,
        ResourceKey<Level> entranceDim,
        List<BlockPos> roomOffsets,
        Optional<BlockPos> startRoomOffset,
        Optional<BlockPos> finalRoomOffset
    ) {
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            EntityDefinition.CODEC.fieldOf("entity").forGetter(State::entity),
            BlockPos.CODEC.fieldOf("entranceOffset").forGetter(State::entranceOffset),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("entranceDim").forGetter(State::entranceDim),
            BlockPos.CODEC.listOf().fieldOf("roomOffsets").forGetter(State::roomOffsets),
            BlockPos.CODEC.optionalFieldOf("startRoomOffset").forGetter(State::startRoomOffset),
            BlockPos.CODEC.optionalFieldOf("finalRoomOffset").forGetter(State::finalRoomOffset)
        ).apply(i, State::new));
    }

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.saveAdditional(nbt, registries);
        net.ledok.arenas_ld.util.MinionScalingHost.save(nbt, scaleMinions);
        if (!brokenSave.writeTo(nbt, "State")) { // a save that failed to load goes back unchanged
            State.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE),
                    new State(entityDefinition, entranceOffset, entranceDimension, roomOffsets,
                        Optional.ofNullable(startRoomOffset), Optional.ofNullable(finalRoomOffset)))
                .resultOrPartial(err -> ArenasLdMod.LOGGER.error(
                    "Failed to save DungeonBossSpawner at {}: {}", worldPosition, err))
                .ifPresent(tag -> nbt.put("State", tag));
        }
        if (dungeonFileId != null) {
            nbt.putString("DungeonFile", dungeonFileId.toString());
            var states = fileDungeon != null ? fileDungeon.save() : savedFileRooms;
            if (!states.isEmpty()) {
                CompoundTag rooms = new CompoundTag();
                var ops = registries.createSerializationContext(NbtOps.INSTANCE);
                states.forEach((key, saved) -> net.ledok.arenas_ld.dungeon.room.RoomState.Saved.CODEC
                    .encodeStart(ops, saved).result().ifPresent(tag -> rooms.put(key, tag)));
                nbt.put("FileRooms", rooms);
            }
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.loadAdditional(nbt, registries);
        brokenSave.clear();
        scaleMinions = net.ledok.arenas_ld.util.MinionScalingHost.load(nbt);
        if (nbt.contains("State")) {
            State.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), nbt.get("State"))
                .resultOrPartial(err -> {
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load DungeonBossSpawner at {}: {}", worldPosition, err);
                })
                .ifPresent(state -> {
                    this.entityDefinition = state.entity();
                    this.entranceOffset = state.entranceOffset();
                    this.entranceDimension = state.entranceDim();
                    this.roomOffsets.clear();
                    this.roomOffsets.addAll(state.roomOffsets());
                    this.startRoomOffset = state.startRoomOffset().orElse(null);
                    this.finalRoomOffset = state.finalRoomOffset().orElse(null);
                });
        }
        var fileId = nbt.contains("DungeonFile") ? net.minecraft.resources.ResourceLocation.tryParse(nbt.getString("DungeonFile")) : null;
        if (!java.util.Objects.equals(fileId, dungeonFileId)) {
            fileDungeon = null;
        }
        dungeonFileId = fileId;
        savedFileRooms.clear();
        if (fileId != null && fileDungeon == null && nbt.contains("FileRooms")) {
            CompoundTag rooms = nbt.getCompound("FileRooms");
            var ops = registries.createSerializationContext(NbtOps.INSTANCE);
            for (String key : rooms.getAllKeys()) {
                net.ledok.arenas_ld.dungeon.room.RoomState.Saved.CODEC.parse(ops, rooms.get(key))
                    .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to load file room {} of the dungeon at {}: {}",
                        key, worldPosition, err))
                    .ifPresent(saved -> savedFileRooms.put(key, saved));
            }
        }
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registryLookup) {
        return saveWithoutMetadata(registryLookup);
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("gui.arenas_ld.dungeon_boss_spawner.title");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new DungeonBossSpawnerScreenHandler(syncId, playerInventory, this);
    }

    @Override
    public DungeonBossSpawnerData getScreenOpeningData(ServerPlayer player) {
        return new DungeonBossSpawnerData(worldPosition, entityDefinition.mobId(), entityDefinition.wave(),
            getRooms(), getRoomNames(),
            Optional.ofNullable(getAbsoluteStartRoomPos()), Optional.ofNullable(getAbsoluteFinalRoomPos()),
            List.copyOf(getAttributes()));
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, DungeonBossSpawnerData> openingDataCodec() {
        return DungeonBossSpawnerData.STREAM_CODEC;
    }
}
