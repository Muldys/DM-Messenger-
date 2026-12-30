package dmmessenger.network;

import dmmessenger.protocol.V5Frames;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** Bounded V5 upload fragments, below the legacy serverbound 32 KiB packet cap. */
public record VoiceFragmentPayload(byte[] bytes) implements CustomPacketPayload {
    public static final Type<VoiceFragmentPayload> ID = new Type<>(new ResourceLocation("dm_messenger", "voice_upload_fragment"));
    public static final StreamCodec<FriendlyByteBuf, VoiceFragmentPayload> CODEC = StreamCodec.of(
            (buffer, value) -> {
                if (value.bytes.length > V5Frames.MAX_FRAME_BYTES) throw new IllegalArgumentException("Voice fragment too large");
                buffer.writeBytes(value.bytes);
            }, buffer -> {
                if (buffer.readableBytes() > V5Frames.MAX_FRAME_BYTES) throw new IllegalArgumentException("Voice fragment too large");
                byte[] bytes = new byte[buffer.readableBytes()]; buffer.readBytes(bytes);
                return new VoiceFragmentPayload(bytes);
            });
    @Override public Type<VoiceFragmentPayload> type() { return ID; }
}
