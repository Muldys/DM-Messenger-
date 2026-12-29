package dmmessenger.client.network;

import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

record PaperFramePayload(byte[] bytes) implements CustomPacketPayload {
    static final Type<PaperFramePayload> ID = new Type<>(Identifier.parse(V5Protocol.CHANNEL));
    static final StreamCodec<RegistryFriendlyByteBuf, PaperFramePayload> CODEC = StreamCodec.of(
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
