package dmmessenger.client.network;

import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Raw Plasmo control bytes; existing DM messenger frames keep their own transport. */
public record PlasmoFramePayload(byte[] bytes) implements CustomPacketPayload {
    public static final Type<PlasmoFramePayload> ID = new Type<>(new ResourceLocation("plasmo:voice/v2"));
    public static final StreamCodec<FriendlyByteBuf, PlasmoFramePayload> CODEC = StreamCodec.of(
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
