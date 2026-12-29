package dmmessenger.client.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Raw Plasmo control bytes; existing DM messenger frames keep their own transport. */
public record PlasmoFramePayload(byte[] bytes) implements CustomPacketPayload {
    public static final Type<PlasmoFramePayload> ID = new Type<>(Identifier.parse("plasmo:voice/v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, PlasmoFramePayload> CODEC = StreamCodec.of(
            (buffer, payload) -> buffer.writeBytes(payload.bytes),
            buffer -> {
                int size = buffer.readableBytes();
                if (size < 1 || size > 32767) {
                    buffer.skipBytes(size);
                    return new PlasmoFramePayload(new byte[0]);
                }
                byte[] bytes = new byte[size];
                buffer.readBytes(bytes);
                return new PlasmoFramePayload(bytes);
            });
    @Override public Type<PlasmoFramePayload> type() { return ID; }
}
