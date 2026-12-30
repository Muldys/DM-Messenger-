package dmmessenger.network;

import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.protocol.WireLimits;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyPayloadTransportTest {
    @Test void maximumVoiceResponseUsesBoundedFramesAndRetainsEveryByte() {
        byte[] audio = new byte[WireLimits.MAX_VOICE_BYTES];
        Arrays.fill(audio, (byte) 0xA7);
        var frames = new ArrayList<byte[]>();
        PayloadRegistry.sendClientbound(new VoiceDataPayload(42, 30_000, audio), (id, buffer) -> {
            try {
                assertEquals(ServerFragmentPayload.ID.id(), id);
                assertTrue(buffer.readableBytes() <= V5Frames.MAX_FRAME_BYTES);
                frames.add(ServerFragmentPayload.CODEC.decode(buffer).bytes());
            } finally { buffer.release(); }
        });
        assertTrue(frames.size() > 1);
        var reader = new V5Frames.Reader(V5Protocol.Direction.SERVER_TO_CLIENT, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES));
        try {
            V5Protocol.Message<?> message = null;
            for (byte[] frame : frames) message = reader.accept(frame, true, 0);
            var restored = assertInstanceOf(Messages.VoiceData.class, assertNotNullMessage(message).value());
            assertEquals(42, restored.voiceId());
            assertEquals(30_000, restored.durationMs());
            assertArrayEquals(audio, restored.audioData());
        } finally { reader.close(); }
    }

    @Test void smallMessagesRetainTheOriginalChannelAndWireEncoding() {
        PayloadRegistry.sendClientbound(new WelcomePayload(4, 0), (id, buffer) -> {
            try {
                assertEquals(WelcomePayload.ID.id(), id);
                assertEquals(new WelcomePayload(4, 0), WelcomePayload.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
            } finally { buffer.release(); }
        });
    }

    @Test void oversizedAndEmptyUploadFramesAreNotAllocatedAsVoiceBodies() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeZero(V5Frames.MAX_FRAME_BYTES + 1);
            assertThrows(IllegalArgumentException.class, () -> VoiceFragmentPayload.CODEC.decode(buffer));
            assertThrows(IllegalArgumentException.class,
                    () -> ServerFragmentPayload.CODEC.encode(buffer, new ServerFragmentPayload(new byte[V5Frames.MAX_FRAME_BYTES + 1])));
        } finally { buffer.release(); }
        var reader = new V5Frames.Reader(V5Protocol.Direction.CLIENT_TO_SERVER, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES));
        assertThrows(dmmessenger.protocol.WireDecodeException.class, () -> reader.accept(new byte[0], true, 0));
        reader.close();
    }

    private static V5Protocol.Message<?> assertNotNullMessage(V5Protocol.Message<?> value) {
        assertNotNull(value);
        return value;
    }
}
