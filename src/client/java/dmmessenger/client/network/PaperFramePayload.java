package dmmessenger.client.network;

import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

record PaperFramePayload(byte[] bytes) implements CustomPacketPayload {
    static final Type<PaperFramePayload> ID = new Type<>(new ResourceLocation(V5Protocol.CHANNEL));
    static final StreamCodec<FriendlyByteBuf, PaperFramePayload> CODEC = StreamCodec.of(
            (buffer, payload) -> buffer.writeBytes(payload.bytes),
            buffer -> {
                int size = buffer.readableBytes();
                if (size > V5Frames.MAX_FRAME_BYTES) {
                    buffer.skipBytes(size);
                    return new PaperFramePayload(new byte[0]);
                }
                byte[] bytes = new byte[size];
                buffer.readBytes(bytes);
                return new PaperFramePayload(bytes);
            });

    @Override
    public Type<PaperFramePayload> type() {
        return ID;
    }
}
