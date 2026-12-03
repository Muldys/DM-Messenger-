package dmmessenger.client.network;

import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

record PaperFramePayload(byte[] bytes) implements CustomPayload {
    static final Id<PaperFramePayload> ID = new Id<>(Identifier.of(V5Protocol.CHANNEL));
    static final PacketCodec<RegistryByteBuf, PaperFramePayload> CODEC = PacketCodec.ofStatic(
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
    public Id<PaperFramePayload> getId() {
        return ID;
    }
}
