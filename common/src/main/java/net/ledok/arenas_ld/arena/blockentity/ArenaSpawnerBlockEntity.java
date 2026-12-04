package net.ledok.arenas_ld.arena.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.arena.run.ObjectiveType;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.util.MobArenaMobData;
import net.ledok.arenas_ld.util.MobArenaRewardData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

/**
 * Passive arena anchor. Holds only arena geometry and wave/mob/reward/cadence configuration; all
 * run state lives in {@code ArenaRun} and is driven by the controller via {@code ArenaRunLifecycle}.
 * Mirrors {@link net.ledok.arenas_ld.raid.blockentity.RaidBossSpawnerBlockEntity}.
 */
public class ArenaSpawnerBlockEntity extends BlockEntity
    implements ExtendedMenuProvider<net.ledok.arenas_ld.arena.screen.ArenaSpawnerMenuData>, net.ledok.arenas_ld.util.MinionScalingHost, net.ledok.arenas_ld.util.BrokenSave.Holder {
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


    // --- Geometry / identity ---
    private String groupId = "";
    private BlockPos entranceOffset = BlockPos.ZERO;
    private ResourceKey<Level> entranceDimension = Level.OVERWORLD;
    private final List<BlockPos> respawnPointOffsets = new ArrayList<>();

    // --- Combat geometry ---
    private int battleRadius = 64;
    private int spawnDistance = 8;
    private double attributeScale = 0.1;
    private int entityHighlightTime = 0;

    // --- Wave timing (seconds) ---
    private int waveTimer = 120;
    private int additionalTime = 5;
    private int timeBetweenWaves = 10;
    private int prepareTime = 3;
    private int bossWaveAdditionalTime = 60;

    // --- Archetype / objective cadence (every N waves; 0 = never) ---
    private int bossEveryNWaves = 5;
    private int eliteEveryNWaves = 3;
    private int objectiveEveryNWaves = 7;
    private final List<ObjectiveType> enabledObjectives = new ArrayList<>(List.of(
        ObjectiveType.DEFEND_ZONE, ObjectiveType.SURVIVE_UNTOUCHED, ObjectiveType.KILL_MARKED));

    // --- Content ---
    private List<MobArenaMobData> mobs = new ArrayList<>();
    private List<MobArenaRewardData> rewards = new ArrayList<>();
    private boolean survivalMode;
    private boolean allowBlockBreaking;

    public boolean survivalMode() { return survivalMode; }
    public boolean allowsBlockBreaking() { return allowBlockBreaking; }

    public void setPlayerRules(boolean survivalMode, boolean allowBlockBreaking) {
        this.survivalMode = survivalMode;
        this.allowBlockBreaking = allowBlockBreaking;
        markDirtyAndSync();
    }

    public ArenaSpawnerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.ARENA_SPAWNER_BLOCK_ENTITY, pos, state);
    }

    private void markDirtyAndSync() {
        setChanged();
        if (level != null) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    // ── Geometry ──────────────────────────────────────────────────────────────
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId == null ? "" : groupId; markDirtyAndSync(); }

    public BlockPos getEntranceOffset() { return entranceOffset; }
    public ResourceKey<Level> getEntranceDimension() { return entranceDimension; }
    public BlockPos getAbsoluteEntrancePos() { return worldPosition.offset(entranceOffset); }

    public void setEntrancePosition(BlockPos absolutePos, ResourceKey<Level> dim) {
        this.entranceOffset = absolutePos.subtract(worldPosition);
        this.entranceDimension = dim == null ? Level.OVERWORLD : dim;
        markDirtyAndSync();
    }

    public List<BlockPos> getRespawnPointOffsets() { return Collections.unmodifiableList(respawnPointOffsets); }

    public void addRespawnPointOffset(BlockPos relativePos) {
        if (relativePos != null && !respawnPointOffsets.contains(relativePos)) {
            respawnPointOffsets.add(relativePos);
            markDirtyAndSync();
        }
    }

    public boolean removeRespawnPointOffset(BlockPos relativePos) {
        if (relativePos != null && respawnPointOffsets.remove(relativePos)) {
            markDirtyAndSync();
            return true;
        }
        return false;
    }

    // ── Combat geometry / timing / cadence ──────────────────────────────────────
    public int getBattleRadius() { return battleRadius; }
    public void setBattleRadius(int v) { this.battleRadius = Math.clamp(v, 4, 128); markDirtyAndSync(); }
    public int getSpawnDistance() { return spawnDistance; }
    public void setSpawnDistance(int v) { this.spawnDistance = Math.clamp(v, 0, 128); markDirtyAndSync(); }
    public double getAttributeScale() { return attributeScale; }
    public void setAttributeScale(double v) { this.attributeScale = Double.isFinite(v) ? Math.clamp(v, 0.0, 10.0) : 0.1; markDirtyAndSync(); }
    public int getEntityHighlightTime() { return entityHighlightTime; }
    public void setEntityHighlightTime(int v) { this.entityHighlightTime = v; markDirtyAndSync(); }

    public int getWaveTimer() { return waveTimer; }
    public void setWaveTimer(int v) { this.waveTimer = Math.clamp(v, 0, 86400); markDirtyAndSync(); }
    public int getAdditionalTime() { return additionalTime; }
    public void setAdditionalTime(int v) { this.additionalTime = Math.clamp(v, 0, 86400); markDirtyAndSync(); }
    public int getTimeBetweenWaves() { return timeBetweenWaves; }
    public void setTimeBetweenWaves(int v) { this.timeBetweenWaves = Math.clamp(v, 0, 86400); markDirtyAndSync(); }
    public int getPrepareTime() { return Math.min(3, prepareTime); }
    public void setPrepareTime(int v) { this.prepareTime = Math.clamp(v, 0, 86400); markDirtyAndSync(); }
    public int getBossWaveAdditionalTime() { return bossWaveAdditionalTime; }
    public void setBossWaveAdditionalTime(int v) { this.bossWaveAdditionalTime = Math.clamp(v, 0, 86400); markDirtyAndSync(); }

    public int getBossEveryNWaves() { return bossEveryNWaves; }
    public void setBossEveryNWaves(int v) { this.bossEveryNWaves = Math.max(0, v); markDirtyAndSync(); }
    public int getEliteEveryNWaves() { return eliteEveryNWaves; }
    public void setEliteEveryNWaves(int v) { this.eliteEveryNWaves = Math.max(0, v); markDirtyAndSync(); }
    public int getObjectiveEveryNWaves() { return objectiveEveryNWaves; }
    public void setObjectiveEveryNWaves(int v) { this.objectiveEveryNWaves = Math.max(0, v); markDirtyAndSync(); }

    public List<ObjectiveType> getEnabledObjectives() { return Collections.unmodifiableList(enabledObjectives); }
    public void setEnabledObjectives(List<ObjectiveType> objectives) {
        enabledObjectives.clear();
        if (objectives != null) {
            for (ObjectiveType o : objectives) {
                if (o != ObjectiveType.NONE && !enabledObjectives.contains(o)) enabledObjectives.add(o);
            }
        }
        markDirtyAndSync();
    }

    // ── Content ──────────────────────────────────────────────────────────────
    public List<MobArenaMobData> getMobs() { return Collections.unmodifiableList(mobs); }
    public void setMobs(List<MobArenaMobData> mobs) { this.mobs = new ArrayList<>(mobs); markDirtyAndSync(); }
    public List<MobArenaRewardData> getRewards() { return Collections.unmodifiableList(rewards); }
    public void setRewards(List<MobArenaRewardData> rewards) { this.rewards = new ArrayList<>(rewards); markDirtyAndSync(); }

    // ── Copy settings (Dungeon Tool, 4.47.0) ─────────────────────────────────

    /**
     * Takes another arena spawner's setup: battle area, attribute scaling, highlight time, wave timing, wave
     * cadence and objectives, the mob and reward lists (deep copies), the player rules and minion scaling. The
     * entrance, respawn points and phase-block group id stay this spawner's own.
     */
    public net.ledok.arenas_ld.util.ConfigCopy copyConfigFrom(ArenaSpawnerBlockEntity source,
                                                               net.minecraft.core.HolderLookup.Provider registries) {
        net.ledok.arenas_ld.util.ConfigCopy copy = new net.ledok.arenas_ld.util.ConfigCopy();
        copy.compare("battle_area", List.of(battleRadius, spawnDistance), List.of(source.battleRadius, source.spawnDistance));
        battleRadius = source.battleRadius;
        spawnDistance = source.spawnDistance;
        copy.compare("attribute_scale", attributeScale, source.attributeScale);
        attributeScale = source.attributeScale;
        copy.compare("highlight", entityHighlightTime, source.entityHighlightTime);
        entityHighlightTime = source.entityHighlightTime;
        copy.compare("wave_timing",
            List.of(waveTimer, additionalTime, timeBetweenWaves, prepareTime, bossWaveAdditionalTime),
            List.of(source.waveTimer, source.additionalTime, source.timeBetweenWaves, source.prepareTime,
                source.bossWaveAdditionalTime));
        waveTimer = source.waveTimer;
        additionalTime = source.additionalTime;
        timeBetweenWaves = source.timeBetweenWaves;
        prepareTime = source.prepareTime;
        bossWaveAdditionalTime = source.bossWaveAdditionalTime;
        copy.compare("cadence",
            List.of(bossEveryNWaves, eliteEveryNWaves, objectiveEveryNWaves, List.copyOf(enabledObjectives)),
            List.of(source.bossEveryNWaves, source.eliteEveryNWaves, source.objectiveEveryNWaves,
                List.copyOf(source.enabledObjectives)));
        bossEveryNWaves = source.bossEveryNWaves;
        eliteEveryNWaves = source.eliteEveryNWaves;
        objectiveEveryNWaves = source.objectiveEveryNWaves;
        enabledObjectives.clear();
        enabledObjectives.addAll(source.enabledObjectives);
        // The mob and reward entries are mutable classes without equals: compare and copy them through their codecs.
        copy.compare("mobs", net.ledok.arenas_ld.util.ConfigCopy.encoded(MobArenaMobData.CODEC.listOf(), mobs, registries),
            net.ledok.arenas_ld.util.ConfigCopy.encoded(MobArenaMobData.CODEC.listOf(), source.mobs, registries));
        mobs = net.ledok.arenas_ld.util.ConfigCopy.deepCopy(MobArenaMobData.CODEC, source.mobs, registries);
        copy.compare("rewards", net.ledok.arenas_ld.util.ConfigCopy.encoded(MobArenaRewardData.CODEC.listOf(), rewards, registries),
            net.ledok.arenas_ld.util.ConfigCopy.encoded(MobArenaRewardData.CODEC.listOf(), source.rewards, registries));
        rewards = net.ledok.arenas_ld.util.ConfigCopy.deepCopy(MobArenaRewardData.CODEC, source.rewards, registries);
        copy.compare("player_rules", List.of(survivalMode, allowBlockBreaking),
            List.of(source.survivalMode, source.allowBlockBreaking));
        survivalMode = source.survivalMode;
        allowBlockBreaking = source.allowBlockBreaking;
        copy.compare("scale_minions", scaleMinions, source.scaleMinions);
        scaleMinions = source.scaleMinions;
        if (copy.any()) {
            markDirtyAndSync();
        }
        return copy;
    }

    // ── Persistence ──────────────────────────────────────────────────────────
    private record WaveTiming(int waveTimer, int additionalTime, int timeBetweenWaves,
                              int prepareTime, int bossWaveAdditionalTime) {
        static final WaveTiming DEFAULT = new WaveTiming(120, 5, 10, 10, 60);
        static final Codec<WaveTiming> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("waveTimer", 120).forGetter(WaveTiming::waveTimer),
            Codec.INT.lenientOptionalFieldOf("additionalTime", 5).forGetter(WaveTiming::additionalTime),
            Codec.INT.lenientOptionalFieldOf("timeBetweenWaves", 10).forGetter(WaveTiming::timeBetweenWaves),
            Codec.INT.lenientOptionalFieldOf("prepareTime", 10).forGetter(WaveTiming::prepareTime),
            Codec.INT.lenientOptionalFieldOf("bossWaveAdditionalTime", 60).forGetter(WaveTiming::bossWaveAdditionalTime)
        ).apply(i, WaveTiming::new));
    }

    private record Cadence(int bossEveryN, int eliteEveryN, int objectiveEveryN, List<ObjectiveType> objectives) {
        static final Cadence DEFAULT = new Cadence(5, 3, 7,
            List.of(ObjectiveType.DEFEND_ZONE, ObjectiveType.SURVIVE_UNTOUCHED, ObjectiveType.KILL_MARKED));
        static final Codec<Cadence> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.lenientOptionalFieldOf("bossEveryN", 5).forGetter(Cadence::bossEveryN),
            Codec.INT.lenientOptionalFieldOf("eliteEveryN", 3).forGetter(Cadence::eliteEveryN),
            Codec.INT.lenientOptionalFieldOf("objectiveEveryN", 7).forGetter(Cadence::objectiveEveryN),
            ObjectiveType.CODEC.listOf().optionalFieldOf("objectives", DEFAULT.objectives()).forGetter(Cadence::objectives)
        ).apply(i, Cadence::new));
    }

    private record State(
        String groupId,
        BlockPos entranceOffset,
        ResourceKey<Level> entranceDim,
        List<BlockPos> respawnPointOffsets,
        int battleRadius,
        int spawnDistance,
        double attributeScale,
        int entityHighlightTime,
        WaveTiming timing,
        Cadence cadence,
        List<MobArenaMobData> mobs,
        List<MobArenaRewardData> rewards
    ) {
        // Number and on/off knobs are lenient: a bad value falls back to its default instead of failing the whole
        // State. Lists, maps and ids stay strict, since a silent default there loses data (BrokenSave keeps those).
        static final Codec<State> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("groupId", "").forGetter(State::groupId),
            BlockPos.CODEC.optionalFieldOf("entranceOffset", BlockPos.ZERO).forGetter(State::entranceOffset),
            ResourceKey.codec(Registries.DIMENSION).optionalFieldOf("entranceDim", Level.OVERWORLD).forGetter(State::entranceDim),
            BlockPos.CODEC.listOf().optionalFieldOf("respawnPointOffsets", List.of()).forGetter(State::respawnPointOffsets),
            Codec.INT.lenientOptionalFieldOf("battleRadius", 64).forGetter(State::battleRadius),
            Codec.INT.lenientOptionalFieldOf("spawnDistance", 8).forGetter(State::spawnDistance),
            Codec.DOUBLE.lenientOptionalFieldOf("attributeScale", 0.1).forGetter(State::attributeScale),
            Codec.INT.lenientOptionalFieldOf("entityHighlightTime", 0).forGetter(State::entityHighlightTime),
            WaveTiming.CODEC.lenientOptionalFieldOf("timing", WaveTiming.DEFAULT).forGetter(State::timing),
            Cadence.CODEC.optionalFieldOf("cadence", Cadence.DEFAULT).forGetter(State::cadence),
            MobArenaMobData.CODEC.listOf().optionalFieldOf("mobs", List.of()).forGetter(State::mobs),
            MobArenaRewardData.CODEC.listOf().optionalFieldOf("rewards", List.of()).forGetter(State::rewards)
        ).apply(i, State::new));
    }

    @Override
    public net.ledok.arenas_ld.util.BrokenSave brokenSave() {
        return brokenSave;
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.saveAdditional(nbt, registryLookup);
        if (survivalMode) nbt.putBoolean("SurvivalMode", true);
        if (allowBlockBreaking) nbt.putBoolean("AllowBlockBreaking", true);
        net.ledok.arenas_ld.util.MinionScalingHost.save(nbt, scaleMinions);
        State state = new State(groupId, entranceOffset, entranceDimension, new ArrayList<>(respawnPointOffsets),
            battleRadius, spawnDistance, attributeScale, entityHighlightTime,
            new WaveTiming(waveTimer, additionalTime, timeBetweenWaves, prepareTime, bossWaveAdditionalTime),
            new Cadence(bossEveryNWaves, eliteEveryNWaves, objectiveEveryNWaves, new ArrayList<>(enabledObjectives)),
            new ArrayList<>(mobs), new ArrayList<>(rewards));
        if (!brokenSave.writeTo(nbt, "State")) { // a save that failed to load goes back unchanged
            State.CODEC.encodeStart(registryLookup.createSerializationContext(NbtOps.INSTANCE), state)
                .resultOrPartial(err -> ArenasLdMod.LOGGER.error("Failed to save ArenaSpawner at {}: {}", worldPosition, err))
                .ifPresent(tag -> nbt.put("State", tag));
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registryLookup) {
        super.loadAdditional(nbt, registryLookup);
        brokenSave.clear();
        survivalMode = nbt.getBoolean("SurvivalMode");
        allowBlockBreaking = nbt.getBoolean("AllowBlockBreaking");
        scaleMinions = net.ledok.arenas_ld.util.MinionScalingHost.load(nbt);
        if (nbt.contains("State")) {
            State.CODEC.parse(registryLookup.createSerializationContext(NbtOps.INSTANCE), nbt.get("State"))
                .resultOrPartial(err -> {
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load ArenaSpawner at {}: {}", worldPosition, err);
                })
                .ifPresent(this::applyState);
        }
    }

    private void applyState(State state) {
        groupId = state.groupId();
        entranceOffset = state.entranceOffset();
        entranceDimension = state.entranceDim();
        respawnPointOffsets.clear();
        respawnPointOffsets.addAll(state.respawnPointOffsets());
        battleRadius = Math.clamp(state.battleRadius(), 4, 128);
        spawnDistance = Math.clamp(state.spawnDistance(), 0, 128);
        attributeScale = Double.isFinite(state.attributeScale()) ? Math.clamp(state.attributeScale(), 0.0, 10.0) : 0.1;
        entityHighlightTime = state.entityHighlightTime();
        waveTimer = Math.clamp(state.timing().waveTimer(), 0, 86400);
        additionalTime = Math.clamp(state.timing().additionalTime(), 0, 86400);
        timeBetweenWaves = Math.clamp(state.timing().timeBetweenWaves(), 0, 86400);
        prepareTime = Math.clamp(state.timing().prepareTime(), 0, 86400);
        bossWaveAdditionalTime = Math.clamp(state.timing().bossWaveAdditionalTime(), 0, 86400);
        bossEveryNWaves = state.cadence().bossEveryN();
        eliteEveryNWaves = state.cadence().eliteEveryN();
        objectiveEveryNWaves = state.cadence().objectiveEveryN();
        enabledObjectives.clear();
        enabledObjectives.addAll(state.cadence().objectives());
        mobs = new ArrayList<>(state.mobs());
        rewards = new ArrayList<>(state.rewards());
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

    // ── Screen factory (config editor) ──────────────────────────────────────────
    @Override
    public net.minecraft.network.chat.Component getDisplayName() {
        return net.minecraft.network.chat.Component.translatable("block.arenas_ld.arena_spawner");
    }

    @Nullable
    @Override
    public net.minecraft.world.inventory.AbstractContainerMenu createMenu(
            int syncId, net.minecraft.world.entity.player.Inventory inventory, net.minecraft.world.entity.player.Player player) {
        return new net.ledok.arenas_ld.arena.screen.ArenaSpawnerScreenHandler(syncId, inventory, this);
    }

    @Override
    public net.ledok.arenas_ld.arena.screen.ArenaSpawnerMenuData getScreenOpeningData(net.minecraft.server.level.ServerPlayer player) {
        return new net.ledok.arenas_ld.arena.screen.ArenaSpawnerMenuData(worldPosition);
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, net.ledok.arenas_ld.arena.screen.ArenaSpawnerMenuData> openingDataCodec() {
        return net.ledok.arenas_ld.arena.screen.ArenaSpawnerMenuData.CODEC;
    }
}
