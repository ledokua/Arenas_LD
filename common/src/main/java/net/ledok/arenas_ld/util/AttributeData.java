package net.ledok.arenas_ld.util;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.CompoundTag;

public record AttributeData(String id, double value, double maxValue) {
    public static final Codec<AttributeData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        Codec.STRING.fieldOf("id").forGetter(AttributeData::id),
        Codec.DOUBLE.fieldOf("value").forGetter(AttributeData::value),
        Codec.DOUBLE.optionalFieldOf("maxValue", Double.MAX_VALUE).forGetter(AttributeData::maxValue)
    ).apply(instance, AttributeData::new));
    
    /**
     * A list of them on the wire, for the spawner menus: the attribute editor is built from the server's list, not
     * the client's copy of the block entity (stale, or missing when the chunk isn't loaded on the client).
     */
    public static final net.minecraft.network.codec.StreamCodec<io.netty.buffer.ByteBuf, java.util.List<AttributeData>> LIST_STREAM_CODEC =
        net.minecraft.network.codec.StreamCodec.composite(
            net.minecraft.network.codec.ByteBufCodecs.STRING_UTF8, AttributeData::id,
            net.minecraft.network.codec.ByteBufCodecs.DOUBLE, AttributeData::value,
            net.minecraft.network.codec.ByteBufCodecs.DOUBLE, AttributeData::maxValue,
            AttributeData::new
        ).apply(net.minecraft.network.codec.ByteBufCodecs.list(256));

    public AttributeData(String id, double value) {
        this(id, value, Double.MAX_VALUE);
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putString("Id", id);
        tag.putDouble("Value", value);
        tag.putDouble("MaxValue", maxValue);
        return tag;
    }

    public static AttributeData fromNbt(CompoundTag tag) {
        double max = tag.contains("MaxValue") ? tag.getDouble("MaxValue") : Double.MAX_VALUE;
        return new AttributeData(tag.getString("Id"), tag.getDouble("Value"), max);
    }
}
