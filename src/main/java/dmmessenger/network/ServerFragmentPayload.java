package dmmessenger.network;

import dmmessenger.protocol.V5Frames;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** V5 server responses keep even maximum-sized audio within vanilla's packet caps. */
public record ServerFragmentPayload(byte[] bytes) implements CustomPacketPayload {
    public static final Type<ServerFragmentPayload> ID = new Type<>(new ResourceLocation("dm_messenger", "server_fragment"));
    public static final StreamCodec<FriendlyByteBuf, ServerFragmentPayload> CODEC = StreamCodec.of(
            (buffer, value) -> {
                if (value.bytes.length > V5Frames.MAX_FRAME_BYTES) throw new IllegalArgumentException("Server fragment too large");
                buffer.writeBytes(value.bytes);
            }, buffer -> {
                if (buffer.readableBytes() > V5Frames.MAX_FRAME_BYTES) throw new IllegalArgumentException("Server fragment too large");
                byte[] bytes = new byte[buffer.readableBytes()]; buffer.readBytes(bytes);
                return new ServerFragmentPayload(bytes);
            });
    @Override public Type<ServerFragmentPayload> type() { return ID; }
}
