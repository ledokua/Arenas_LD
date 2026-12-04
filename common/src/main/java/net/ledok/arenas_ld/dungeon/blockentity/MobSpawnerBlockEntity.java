package net.ledok.arenas_ld.dungeon.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.ledok.arenas_ld.ArenasLdMod;
import net.ledok.arenas_ld.dungeon.screen.MobSpawnerData;
import net.ledok.arenas_ld.dungeon.screen.MobSpawnerScreenHandler;
import net.ledok.arenas_ld.registry.BlockEntitiesRegistry;
import net.ledok.arenas_ld.util.AttributeData;
import net.ledok.arenas_ld.util.AttributeProvider;
import net.ledok.arenas_ld.util.EntityEquipmentHelper;
import net.ledok.arenas_ld.util.EquipmentData;
import net.ledok.arenas_ld.util.EquipmentProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.ledok.arenas_ld.platform.ExtendedMenuProvider;

public class MobSpawnerBlockEntity extends BlockEntity implements AttributeProvider, EquipmentProvider, ExtendedMenuProvider<MobSpawnerData>,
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


    private EntityDefinition entityDefinition = EntityDefinition.DEFAULT;
    /** Builder-facing label, like the room name: shown in the Dungeon Tool's spawner list. */
    private String spawnerName = "";

    public MobSpawnerBlockEntity(BlockPos pos, BlockState state) {
        super(BlockEntitiesRegistry.MOB_SPAWNER_BLOCK_ENTITY, pos, state);
    }

    public String getSpawnerName() {
        return spawnerName;
    }

    public void setSpawnerName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (!this.spawnerName.equals(trimmed)) {
            this.spawnerName = trimmed;
            setChanged();
        }
    }

    public EntityDefinition getEntityDefinition() {
        return entityDefinition;
    }

    public void setEntityDefinition(EntityDefinition def) {
        this.entityDefinition = def;
        setChanged();
    }

    /**
     * Takes another spawner's setup (Dungeon Tool copy-settings mode): mob, attributes, equipment, summon data,
     * mob count, wave and minion scaling. This spawner's spawn positions stay its own; the builder-given name is
     * copied only with {@code withName} (sneak-click).
     */
    public net.ledok.arenas_ld.util.ConfigCopy copyConfigFrom(MobSpawnerBlockEntity source, boolean withName) {
        net.ledok.arenas_ld.util.ConfigCopy copy = new net.ledok.arenas_ld.util.ConfigCopy();
        this.entityDefinition = copy.entity(entityDefinition, source.entityDefinition, true);
        copy.compare("scale_minions", scaleMinions, source.scaleMinions);
        this.scaleMinions = source.scaleMinions;
        if (withName) {
            copy.compare("name", spawnerName, source.spawnerName);
            this.spawnerName = source.spawnerName;
        }
        if (copy.any()) {
            setChanged();
            if (level != null) {
                level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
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

    private static final Codec<State> STATE_CODEC =
        RecordCodecBuilder.create(i -> i.group(
            EntityDefinition.CODEC.fieldOf("entity").forGetter(State::entity),
            Codec.STRING.optionalFieldOf("name", "").forGetter(State::name)
        ).apply(i, State::new));

    private record State(EntityDefinition entity, String name) {}

    /**
     * Spawn all mobs for this spawner (spawnCount mobs distributed across spawnOffsets),
     * scaled by the given health multiplier. Called by the RoomController.
     *
     * @return list of successfully spawned entities (may be empty on failure)
     */
    public List<LivingEntity> spawnScaled(ServerLevel world, double healthMultiplier) {
        return spawnScaled(world, healthMultiplier, Integer.MAX_VALUE);
    }

    /** {@link #spawnScaled(ServerLevel, double)}, at most {@code limit} mobs (a room's mob cap, 4.44.0). */
    public List<LivingEntity> spawnScaled(ServerLevel world, double healthMultiplier, int limit) {
        Optional<EntityType<?>> entityTypeOpt = EntityType.byString(this.entityDefinition.mobId());
        if (entityTypeOpt.isEmpty()) {
            ArenasLdMod.LOGGER.warn("MobSpawner: invalid mob ID {} at {}", entityDefinition.mobId(), worldPosition);
            return List.of();
        }

        List<BlockPos> offsets = this.entityDefinition.spawnOffsets();
        int count = Math.min(Math.max(1, this.entityDefinition.spawnCount()), Math.max(0, limit));
        List<LivingEntity> result = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            Entity mob = entityTypeOpt.get().create(world);
            if (!(mob instanceof LivingEntity living)) {
                ArenasLdMod.LOGGER.warn("MobSpawner: not a LivingEntity: {}", entityDefinition.mobId());
                continue;
            }

            net.ledok.arenas_ld.util.RunSplits.applyNbt(living, this.entityDefinition.nbt());
            EntityEquipmentHelper.applyScaledAttributes(
                living, this.entityDefinition.attributes(), world.registryAccess(), healthMultiplier, 1.0, 1.0);

            EntityEquipmentHelper.applyAllEquipment(living, entityDefinition.equipment());

            living.heal(living.getMaxHealth());
            // Owned by the run: never let vanilla despawn these (e.g. when the solo player goes
            // SPECTATOR on down, mobs would otherwise hard-despawn and the room would falsely
            // clear) nor convert them (zombie → drowned would swap the tracked UUID).
            EntityEquipmentHelper.markRunMob(living);
            net.ledok.arenas_ld.util.RunSplits.markRoot(living, this.entityDefinition.splitStrength());
            // For its minions: what reached its own health (damage to players is scaled per run).
            net.ledok.arenas_ld.util.RunMinions.recordScale(living, this,
                EntityEquipmentHelper.setsMaxHealth(this.entityDefinition.attributes()) ? healthMultiplier : 1.0, 1.0);

            double spawnX, spawnY, spawnZ;
            if (offsets.isEmpty()) {
                spawnX = worldPosition.getX() + 0.5;
                spawnY = worldPosition.getY() + 1;
                spawnZ = worldPosition.getZ() + 0.5;
            } else {
                BlockPos offset = offsets.get(i % offsets.size());
                spawnX = worldPosition.getX() + offset.getX() + 0.5;
                spawnY = worldPosition.getY() + offset.getY();
                spawnZ = worldPosition.getZ() + offset.getZ() + 0.5;
            }
            living.moveTo(spawnX, spawnY, spawnZ, world.random.nextFloat() * 360.0F, 0.0F);

            if (world.addFreshEntity(living)) {
                addToArenasTeam(world, living);
                result.add(living);
            }
        }
        return result;
    }

    static void addToArenasTeam(ServerLevel world, LivingEntity living) {
        Scoreboard scoreboard = world.getScoreboard();
        PlayerTeam team = scoreboard.getPlayerTeam("arenas_dungeon");
        if (team == null) {
            team = scoreboard.addPlayerTeam("arenas_dungeon");
            team.setAllowFriendlyFire(false);
        }
        scoreboard.addPlayerToTeam(living.getStringUUID(), team);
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
            STATE_CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), new State(entityDefinition, spawnerName))
                .resultOrPartial(err -> ArenasLdMod.LOGGER.error(
                    "Failed to save MobSpawner at {}: {}", worldPosition, err))
                .ifPresent(tag -> nbt.put("State", tag));
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.loadAdditional(nbt, registries);
        brokenSave.clear();
        scaleMinions = net.ledok.arenas_ld.util.MinionScalingHost.load(nbt);
        if (nbt.contains("State")) {
            STATE_CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), nbt.get("State"))
                .resultOrPartial(err -> {
                    brokenSave.keep(this, nbt.get("State"), err);
                    ArenasLdMod.LOGGER.error("Failed to load MobSpawner at {}: {}", worldPosition, err);
                })
                .ifPresent(state -> {
                    this.entityDefinition = state.entity();
                    this.spawnerName = state.name();
                });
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
        return Component.translatable("gui.arenas_ld.mob_spawner.title");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int syncId, Inventory playerInventory, Player player) {
        return new MobSpawnerScreenHandler(syncId, playerInventory, this);
    }

    @Override
    public MobSpawnerData getScreenOpeningData(ServerPlayer player) {
        return new MobSpawnerData(worldPosition, entityDefinition.mobId(), entityDefinition.spawnCount(), entityDefinition.wave(), entityDefinition.spawnOffsets(), spawnerName,
            List.copyOf(entityDefinition.attributes()));
    }

    @Override
    public net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, MobSpawnerData> openingDataCodec() {
        return MobSpawnerData.STREAM_CODEC;
    }
}
