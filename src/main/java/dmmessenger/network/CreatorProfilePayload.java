package dmmessenger.network;

import dmmessenger.protocol.CreatorProfileWire;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record CreatorProfilePayload(CreatorProfileWire.Profile profile) implements CustomPacketPayload {
    public static final Type<CreatorProfilePayload> ID = new Type<>(new ResourceLocation(CreatorProfileWire.CHANNEL));
    public static final StreamCodec<FriendlyByteBuf, CreatorProfilePayload> CODEC = StreamCodec.of(
            (buffer, value) -> buffer.writeBytes(CreatorProfileWire.encode(value.profile())),
            buffer -> {
                if (buffer.readableBytes() > CreatorProfileWire.MAX_BYTES)
                    throw new IllegalArgumentException("Creator profile is too large");
                byte[] bytes = new byte[buffer.readableBytes()];
                buffer.readBytes(bytes);
                return new CreatorProfilePayload(CreatorProfileWire.decode(bytes));
            });
    @Override public Type<CreatorProfilePayload> type() { return ID; }
}
