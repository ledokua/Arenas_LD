package net.ledok.arenas_ld.raid.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.blockentity.EntityDefinition;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.raid.run.RaidRun;
import net.ledok.arenas_ld.raid.run.RaidRunLifecycle;
import net.ledok.arenas_ld.raid.screen.RaidBossSpawnerData;
import net.ledok.arenas_ld.raid.screen.RaidBossSpawnerScreenHandler;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.AttributeProvider;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.EquipmentProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class RaidBossSpawnerBlockEntity extends BlockEntity implements ExtendedMenuProvider<RaidBossSpawnerData>, AttributeProvider, EquipmentProvider,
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

    /** The raid file this instance runs (4.56.0); null = the spawner's own setup below. */
    @Nullable private ResourceLocation raidFileId = null;
    /** The file a run in this instance started with, kept while it runs so a /reload doesn't move its respawns. */
    @Nullable private net.ledok.arenas_ld.raid.file.RaidFile runFile = null;

    // --- Config (arena geometry + mob definition only) ---
    private String groupId = "";
    private BlockPos entranceOffset = BlockPos.ZERO;
    private ResourceKey<Level> entranceDimension = Level.OVERWORLD;
    private final List<BlockPos> respawnPointOffsets = new ArrayList<>();
    /** Bundled entity config (mobId + attributes + equipment). Mirrors dungeon spawners. */
    private EntityDefinition entityDefinition = new EntityDefinition(
        "minecraft:zombie",
        new ArrayList<>(List.of(
            new AttributeData("minecraft:generic.max_health", 300.0),
            new AttributeData("minecraft:generic.attack_damage", 15.0)
        )),
        new EquipmentData()
    );

    public RaidBossSpawnerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.RAID_BOSS_SPAWNER_BLOCK_ENTITY, pos, state);
    }

    private void markDirty() {
        super.setChanged();
    }

    private void markDirtyAndSync() {
        markDirty();
        if (level != null) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    /** Resolve the live raid run anchored at this spawner, or null when there is none. */
    @Nullable
    private RaidRun findRun() {
        if (!(level instanceof ServerLevel sl)) return null;
        return RaidRunLifecycle.findRun(sl.getServer(), new net.ledok.arenas_ld.activity.InstanceKey(sl.dimension(), worldPosition));
    }

    @Nullable
    public ResourceLocation getRaidFileId() {
        return raidFileId;
    }

    /** Links this instance to a raid file, or with null back to its own setup. */
    public void setRaidFileId(@Nullable ResourceLocation id) {
        this.raidFileId = id;
        this.runFile = null;
        markDirtyAndSync();
    }

    /**
     * Where this instance's boss and positions come from (see RaidSource). A linked file is read from the loaded files,
     * except while a run is in this instance: then the file it started with stays (until a restart).
     */
    public net.ledok.arenas_ld.raid.run.RaidSource source() {
        var own = new net.ledok.arenas_ld.raid.run.RaidSource.Block(this);
        if (raidFileId == null) {
            return own;
        }
        boolean running = isRaidRunning();
        net.ledok.arenas_ld.raid.file.RaidFile file = running ? runFile : null;
        if (file == null) {
            var entry = net.ledok.arenas_ld.raid.file.RaidFiles.FILES.get(raidFileId);
            file = entry != null && entry.ok() ? entry.file() : null;
        }
        runFile = running ? file : null;
        if (file == null) {
            return new net.ledok.arenas_ld.raid.run.RaidSource.MissingFile(raidFileId, own);
        }
        return new net.ledok.arenas_ld.raid.run.RaidSource.File(raidFileId, file, worldPosition,
            level != null ? level.dimension() : Level.OVERWORLD);
    }

    public BlockPos getEntranceOffset() { return entranceOffset; }

    public ResourceKey<Level> getEntranceDimension() { return entranceDimension; }

    public BlockPos getAbsoluteEntrancePos() { return worldPosition.offset(entranceOffset); }

    public void setEntrancePosition(BlockPos absolutePos, ResourceKey<Level> dim) {
        this.entranceOffset = absolutePos.subtract(worldPosition);
        this.entranceDimension = dim == null ? Level.OVERWORLD : dim;
        markDirtyAndSync();
    }

    public String getGroupId() {
        return groupId;
    }

    public void setGroupId(String groupId) {
        this.groupId = groupId == null ? "" : groupId.trim();
        markDirtyAndSync();
    }

    public void addRespawnPointOffset(BlockPos relativePos) {
        if (relativePos == null) {
            return;
        }
        if (!respawnPointOffsets.contains(relativePos)) {
            respawnPointOffsets.add(relativePos);
            markDirtyAndSync();
        }
    }

    public boolean removeRespawnPointOffset(BlockPos relativePos) {
        if (relativePos == null) {
            return false;
        }
        if (respawnPointOffsets.remove(relativePos)) {
            markDirtyAndSync();
            return true;
        }
        return false;
    }

    public List<BlockPos> getRespawnPointOffsets() {
        return Collections.unmodifiableList(respawnPointOffsets);
    }

    public EntityDefinition getEntityDefinition() {
        return entityDefinition;
    }

    public void setEntityDefinition(EntityDefinition def) {
        this.entityDefinition = def;
        markDirtyAndSync();
    }

    /**
     * Takes another raid spawner's boss setup (Dungeon Tool copy-settings mode): mob, attributes, equipment,
     * summon data and minion scaling. The boss spawn position, entrance, respawn points and phase-block group id
     * stay this spawner's own (the group id ties it to its own arena's phase blocks).
     */
    public net.ledok.arenas_ld.util.ConfigCopy copyConfigFrom(RaidBossSpawnerBlockEntity source) {
        net.ledok.arenas_ld.util.ConfigCopy copy = new net.ledok.arenas_ld.util.ConfigCopy();
        this.entityDefinition = copy.entity(entityDefinition, source.entityDefinition, false);
        copy.compare("scale_minions", scaleMinions, source.scaleMinions);
        this.scaleMinions = source.scaleMinions;
        if (copy.any()) {
            markDirtyAndSync();
        }
        return copy;
    }

    public String getMobId() {
        return entityDefinition.mobId();
    }

    public void setMobId(String id) {
        this.entityDefinition = entityDefinition.withMobId(id);
        markDirtyAndSync();
    }

    @Override
    public List<AttributeData> getAttributes() {
        return entityDefinition.attributes();
    }

    @Override
    public void setAttributes(List<AttributeData> attributes) {
        this.entityDefinition = entityDefinition.withAttributes(new ArrayList<>(attributes));
        markDirtyAndSync();
    }

    @Override
    public EquipmentData getEquipment() {
        return entityDefinition.equipment();
    }

    @Override
    public void setEquipment(EquipmentData equipment) {
        this.entityDefinition = entityDefinition.withEquipment(equipment);
        markDirtyAndSync();
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  All run logic lives in RaidRunLifecycle, driven by the controller's tick loop, and
    //  per-player run lookups go through RunIndex. This block entity is a passive
    //  arena/config holder; PhaseBlockEntity only asks whether a raid is running here.
    // ─────────────────────────────────────────────────────────────────────────

    public boolean isRaidRunning() {
        return findRun() != null;
    }

    private record State(
        EntityDefinition entity,
        BlockPos entranceOffset,
        ResourceKey<Level> entranceDim,
        List<BlockPos> respawnPointOffsets,
        String groupId
    ) {
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            EntityDefinition.CODEC.fieldOf("entity").forGetter(State::entity),
            BlockPos.CODEC.fieldOf("entranceOffset").forGetter(State::entranceOffset),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("entranceDim").forGetter(State::entranceDim),
            BlockPos.CODEC.listOf().fieldOf("respawnPointOffsets").forGetter(State::respawnPointOffsets),
            Codec.STRING.fieldOf("groupId").forGetter(State::groupId)
        ).apply(i, State::new));
    }

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.saveAdditional(nbt, registryLookup);
        net.ledok.arenas_ld.util.MinionScalingHost.save(nbt, scaleMinions);
        if (raidFileId != null) {
            nbt.putString("RaidFile", raidFileId.toString());
        }
        if (!brokenSave.writeTo(nbt, "State")) { // a save that failed to load goes back unchanged
            State.CODEC.encodeStart(registryLookup.createSerializationContext(NbtOps.INSTANCE), new State(
                    entityDefinition, entranceOffset, entranceDimension,
                    new ArrayList<>(respawnPointOffsets), groupId))
                .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to save RaidBossSpawner at {}: {}", worldPosition, err))
                .ifPresent(tag -> nbt.put("State", tag));
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.loadAdditional(nbt, registryLookup);
        brokenSave.clear();
        scaleMinions = net.ledok.arenas_ld.util.MinionScalingHost.load(nbt);
        ResourceLocation fileId = nbt.contains("RaidFile") ? ResourceLocation.tryParse(nbt.getString("RaidFile")) : null;
        if (!java.util.Objects.equals(fileId, raidFileId)) {
            runFile = null;
        }
        raidFileId = fileId;
        if (nbt.contains("State")) {
            State.CODEC.parse(registryLookup.createSerializationContext(NbtOps.INSTANCE), nbt.get("State"))
                .resultOrPartial(err -> {
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load RaidBossSpawner at {}: {}", worldPosition, err);
                })
                .ifPresent(state -> {
                    this.entityDefinition = state.entity();
                    this.entranceOffset = state.entranceOffset();
                    this.entranceDimension = state.entranceDim();
                    this.respawnPointOffsets.clear();
                    this.respawnPointOffsets.addAll(state.respawnPointOffsets());
                    this.groupId = state.groupId();
                });
        }
        // Nothing run-related to register: RunIndex is fed by the controller that holds the run.
    }

    @Nullable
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
        return Component.translatable("container.arenas_ld.boss_spawner_config");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new RaidBossSpawnerScreenHandler(syncId, playerInventory, this);
    }

    @Override
    public RaidBossSpawnerData getScreenOpeningData(ServerPlayer player) {
        return new RaidBossSpawnerData(this.worldPosition, getMobId(), getRespawnPointOffsets().size(),
            List.copyOf(getAttributes()));
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, RaidBossSpawnerData> openingDataCodec() {
        return RaidBossSpawnerData.CODEC;
    }
}
