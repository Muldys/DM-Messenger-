package dmmessenger.network;

import dmmessenger.protocol.CreatorProfileWire;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record CreatorProfilePayload(CreatorProfileWire.Profile profile) implements CustomPacketPayload {
    public static final Type<CreatorProfilePayload> ID = new Type<>(Identifier.parse(CreatorProfileWire.CHANNEL));
    public static final StreamCodec<RegistryFriendlyByteBuf, CreatorProfilePayload> CODEC = StreamCodec.of(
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
