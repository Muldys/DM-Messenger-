package dmmessenger.network;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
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
        StreamCodec<RegistryFriendlyByteBuf, TabMessagePayload> legacy = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, TabMessagePayload::tabId,
                ComponentSerialization.TRUSTED_CONTEXT_FREE_STREAM_CODEC, TabMessagePayload::message,
                TabMessagePayload::new
        );
        Component message = Component.literal("Группа").withStyle(style -> style.withColor(0x680CC3).withBold(true))
                .append(Component.literal(" 😀").withStyle(style -> style.withItalic(true)));
        assertCompatible(legacy, TabMessagePayload.CODEC, new TabMessagePayload("group:7", message),
                (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void messengerActionPreservesV4FieldOrderAndSignedCursor() {
        StreamCodec<RegistryFriendlyByteBuf, MessengerActionPayload> legacy = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(32), MessengerActionPayload::action,
                ByteBufCodecs.stringUtf8(64), MessengerActionPayload::targetUuid,
                ByteBufCodecs.VAR_LONG, MessengerActionPayload::beforeId,
                ByteBufCodecs.stringUtf8(2000), MessengerActionPayload::text,
                MessengerActionPayload::new
        );
        var action = new MessengerActionPayload("SEND_TEXT", "channel:global", -1, "Привет 😀");
        assertCompatible(legacy, MessengerActionPayload.CODEC, action, (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void voiceUploadPreservesV4BlobEncoding() {
        StreamCodec<RegistryFriendlyByteBuf, VoiceSendPayload> legacy = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), VoiceSendPayload::targetUuid,
                ByteBufCodecs.VAR_INT, VoiceSendPayload::durationMs,
                ByteBufCodecs.byteArray(1_048_576), VoiceSendPayload::audioData,
                VoiceSendPayload::new
        );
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
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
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

    private static <T> void assertCompatible(StreamCodec<RegistryFriendlyByteBuf, T> legacy,
                                             StreamCodec<RegistryFriendlyByteBuf, T> current, T payload,
                                             BiConsumer<T, T> assertPayloadEquals) {
        var oldBytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        var newBytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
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
