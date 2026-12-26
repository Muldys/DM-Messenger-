package dmmessenger.client.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Raw Plasmo control bytes; existing DM messenger frames keep their own transport. */
public record PlasmoFramePayload(byte[] bytes) implements CustomPayload {
    public static final Id<PlasmoFramePayload> ID = new Id<>(Identifier.of("plasmo:voice/v2"));
    public static final PacketCodec<RegistryByteBuf, PlasmoFramePayload> CODEC = PacketCodec.ofStatic(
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
    @Override public Id<PlasmoFramePayload> getId() { return ID; }
}
