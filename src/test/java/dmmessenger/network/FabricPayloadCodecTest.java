package dmmessenger.network;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import dmmessenger.network.StreamCodec;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.Test;

import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FabricPayloadCodecTest {
    @Test
    void formattedTabMessagePreservesTheOriginalTextCodec() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        StreamCodec<FriendlyByteBuf, TabMessagePayload> legacy = StreamCodec.of(
                (buffer, value) -> { buffer.writeUtf(value.tabId()); buffer.writeComponent(value.message()); },
                buffer -> new TabMessagePayload(buffer.readUtf(), buffer.readComponent()));
        Component message = Component.literal("Группа").withStyle(style -> style.withColor(0x680CC3).withBold(true))
                .append(Component.literal(" 😀").withStyle(style -> style.withItalic(true)));
        assertCompatible(legacy, TabMessagePayload.CODEC, new TabMessagePayload("group:7", message),
                (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void messengerActionPreservesV4FieldOrderAndSignedCursor() {
        StreamCodec<FriendlyByteBuf, MessengerActionPayload> legacy = StreamCodec.of(
                (buffer, value) -> {
                    buffer.writeUtf(value.action(), 32); buffer.writeUtf(value.targetUuid(), 64);
                    buffer.writeVarLong(value.beforeId()); buffer.writeUtf(value.text(), 2000);
                }, buffer -> new MessengerActionPayload(buffer.readUtf(32), buffer.readUtf(64),
                        buffer.readVarLong(), buffer.readUtf(2000)));
        var action = new MessengerActionPayload("SEND_TEXT", "channel:global", -1, "Привет 😀");
        assertCompatible(legacy, MessengerActionPayload.CODEC, action, (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void voiceUploadPreservesV4BlobEncoding() {
        StreamCodec<FriendlyByteBuf, VoiceSendPayload> legacy = StreamCodec.of(
                (buffer, value) -> {
                    buffer.writeUtf(value.targetUuid(), 64); buffer.writeVarInt(value.durationMs());
                    buffer.writeByteArray(value.audioData());
                }, buffer -> new VoiceSendPayload(buffer.readUtf(64), buffer.readVarInt(), buffer.readByteArray(1_048_576)));
        byte[] audio = new byte[128];
        audio[127] = -1;
        var upload = new VoiceSendPayload("channel:global", 5_000, audio);
        assertCompatible(legacy, VoiceSendPayload.CODEC, upload, (expected, actual) -> {
            assertEquals(expected.targetUuid(), actual.targetUuid());
            assertEquals(expected.durationMs(), actual.durationMs());
            assertArrayEquals(expected.audioData(), actual.audioData());
        });
    }

    @Test void serverboundPayloadRejectsTrailingBytesAndOversizedDeclaredAudioBeforeAllocation() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            HelloPayload.CODEC.encode(buffer, new HelloPayload(4, 0));
            buffer.writeByte(0);
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> HelloPayload.CODEC.decode(buffer));
            buffer.clear();
            buffer.writeUtf("general:local");
            buffer.writeVarInt(1000);
            buffer.writeVarInt(Integer.MAX_VALUE);
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> VoiceSendPayload.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }

    private static <T> void assertCompatible(StreamCodec<FriendlyByteBuf, T> legacy,
                                             StreamCodec<FriendlyByteBuf, T> current, T payload,
                                             BiConsumer<T, T> assertPayloadEquals) {
        var oldBytes = new FriendlyByteBuf(Unpooled.buffer());
        var newBytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            legacy.encode(oldBytes, payload);
            current.encode(newBytes, payload);
            assertArrayEquals(ByteBufUtil.getBytes(oldBytes), ByteBufUtil.getBytes(newBytes));
            assertPayloadEquals.accept(payload, current.decode(oldBytes));
            assertPayloadEquals.accept(payload, legacy.decode(newBytes));
            assertEquals(0, oldBytes.readableBytes());
            assertEquals(0, newBytes.readableBytes());
        } finally {
            oldBytes.release();
            newBytes.release();
        }
    }
}
