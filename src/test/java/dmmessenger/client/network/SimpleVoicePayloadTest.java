package dmmessenger.client.network;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SimpleVoicePayloadTest {
    @Test void nativeControlBytesRoundTripWithoutLengthPrefixAndAreCopied() {
        byte[] source = {0, 0, 0, 20};
        var payload = new SimpleVoicePayload(SimpleVoicePayload.REQUEST_SECRET, source);
        source[3] = 0;
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var codec = SimpleVoicePayload.codec(SimpleVoicePayload.REQUEST_SECRET);
            codec.encode(buffer, payload);
            assertEquals(4, buffer.readableBytes());
            var decoded = codec.decode(buffer);
            assertEquals(SimpleVoicePayload.REQUEST_SECRET, decoded.channel());
            assertArrayEquals(new byte[]{0, 0, 0, 20}, decoded.bytes());
            decoded.bytes()[3] = 0;
            assertEquals(20, decoded.bytes()[3]);
        } finally { buffer.release(); }
    }

    @Test void oversizedControlIsConsumedWithoutAllocationOrProtocolDispatch() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            buffer.writeZero(65_537);
            assertEquals(0, SimpleVoicePayload.codec("voicechat:secret").decode(buffer).bytes().length);
            assertEquals(0, buffer.readableBytes());
        } finally { buffer.release(); }
        assertThrows(IllegalArgumentException.class, () -> SimpleVoicePayload.type("voicechat:unknown"));
    }
}
