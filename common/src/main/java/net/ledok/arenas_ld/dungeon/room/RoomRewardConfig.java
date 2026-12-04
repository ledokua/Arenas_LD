package net.ledok.arenas_ld.dungeon.room;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.List;

/**
 * Reward granted to each loot-eligible party player when a dungeon room is cleared.
 * All fields default to "nothing" — an untouched room grants no reward.
 *
 * <p>{@code commands} run as the server on room clear; {@code @dungeonplayer} (or {@code @s})
 * is replaced with each eligible player's name and the command runs once per player.
 */
public record RoomRewardConfig(String lootTableId, List<RoomEffectData> effects, long currency, int skillXp,
                               List<String> commands) {

    public static final RoomRewardConfig EMPTY = new RoomRewardConfig("", List.of(), 0L, 0, List.of());

    public static final Codec<RoomRewardConfig> CODEC = RecordCodecBuilder.create(i -> i.group(
        Codec.STRING.optionalFieldOf("lootTableId", "").forGetter(RoomRewardConfig::lootTableId),
        RoomEffectData.CODEC.listOf().optionalFieldOf("effects", List.of()).forGetter(RoomRewardConfig::effects),
        Codec.LONG.optionalFieldOf("currency", 0L).forGetter(RoomRewardConfig::currency),
        Codec.INT.optionalFieldOf("skillXp", 0).forGetter(RoomRewardConfig::skillXp),
        Codec.STRING.listOf().optionalFieldOf("commands", List.of()).forGetter(RoomRewardConfig::commands)
    ).apply(i, RoomRewardConfig::new));

    /**
     * A client-sent room reward clamped to sane bounds before it reaches the block entity (4.48.0, moved from the
     * packet handler): loot table id up to 256 characters, up to 16 effects (1–3600 s, amplifier 0–9), no negative
     * currency or skill XP, and reward commands through {@link net.ledok.arenas_ld.util.RewardCommands#sanitize}.
     */
    public static RoomRewardConfig sanitized(@org.jetbrains.annotations.Nullable RoomRewardConfig reward) {
        if (reward == null) {
            return EMPTY;
        }
        String lootTable = reward.lootTableId() == null ? "" : reward.lootTableId().trim();
        if (lootTable.length() > 256) {
            lootTable = lootTable.substring(0, 256);
        }
        List<RoomEffectData> effects = reward.effects().stream()
            .filter(e -> e != null && e.effectId() != null && !e.effectId().isBlank())
            .limit(16)
            .map(e -> new RoomEffectData(e.effectId().trim(),
                Math.max(1, Math.min(3600, e.durationSeconds())),
                Math.max(0, Math.min(9, e.amplifier()))))
            .toList();
        return new RoomRewardConfig(lootTable, effects, Math.max(0L, reward.currency()),
            Math.max(0, reward.skillXp()), net.ledok.arenas_ld.util.RewardCommands.sanitize(reward.commands()));
    }

    // NBT-via-CODEC, same wire approach as SetTierConfigPayload; exposed as a StreamCodec so it
    // composes into both RoomSetRewardPayload and RoomControllerData.
    public static final StreamCodec<RegistryFriendlyByteBuf, RoomRewardConfig> STREAM_CODEC = StreamCodec.of(
        (buf, cfg) -> buf.writeNbt((CompoundTag) CODEC.encodeStart(NbtOps.INSTANCE, cfg).getOrThrow()),
        buf -> {
            CompoundTag tag = buf.readNbt();
            return tag == null ? EMPTY : CODEC.parse(NbtOps.INSTANCE, tag).result().orElse(EMPTY);
        }
    );

    public boolean isEmpty() {
        return lootTableId.isEmpty() && effects.isEmpty() && currency <= 0L && skillXp <= 0 && commands.isEmpty();
    }
}
