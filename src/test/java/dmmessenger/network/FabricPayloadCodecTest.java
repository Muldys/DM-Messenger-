package dmmessenger.network;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.text.Text;
import net.minecraft.text.TextCodecs;
import org.junit.jupiter.api.Test;

import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FabricPayloadCodecTest {
    @Test
    void formattedTabMessagePreservesTheOriginalTextCodec() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        PacketCodec<RegistryByteBuf, TabMessagePayload> legacy = PacketCodec.tuple(
                PacketCodecs.STRING, TabMessagePayload::tabId,
                TextCodecs.PACKET_CODEC, TabMessagePayload::message,
                TabMessagePayload::new
        );
        Text message = Text.literal("Группа").styled(style -> style.withColor(0x680CC3).withBold(true))
                .append(Text.literal(" 😀").styled(style -> style.withItalic(true)));
        assertCompatible(legacy, TabMessagePayload.CODEC, new TabMessagePayload("group:7", message),
                (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void messengerActionPreservesV4FieldOrderAndSignedCursor() {
        PacketCodec<RegistryByteBuf, MessengerActionPayload> legacy = PacketCodec.tuple(
                PacketCodecs.string(32), MessengerActionPayload::action,
                PacketCodecs.string(64), MessengerActionPayload::targetUuid,
                PacketCodecs.VAR_LONG, MessengerActionPayload::beforeId,
                PacketCodecs.string(2000), MessengerActionPayload::text,
                MessengerActionPayload::new
        );
        var action = new MessengerActionPayload("SEND_TEXT", "channel:global", -1, "Привет 😀");
        assertCompatible(legacy, MessengerActionPayload.CODEC, action, (expected, actual) -> assertEquals(expected, actual));
    }

    @Test
    void voiceUploadPreservesV4BlobEncoding() {
        PacketCodec<RegistryByteBuf, VoiceSendPayload> legacy = PacketCodec.tuple(
                PacketCodecs.string(64), VoiceSendPayload::targetUuid,
                PacketCodecs.VAR_INT, VoiceSendPayload::durationMs,
                PacketCodecs.byteArray(1_048_576), VoiceSendPayload::audioData,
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
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            HelloPayload.CODEC.encode(buffer, new HelloPayload(4, 0));
            buffer.writeByte(0);
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> HelloPayload.CODEC.decode(buffer));
            buffer.clear();
            buffer.writeString("general:local");
            buffer.writeVarInt(1000);
            buffer.writeVarInt(Integer.MAX_VALUE);
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> VoiceSendPayload.CODEC.decode(buffer));
        } finally { buffer.release(); }
    }

    private static <T> void assertCompatible(PacketCodec<RegistryByteBuf, T> legacy,
                                             PacketCodec<RegistryByteBuf, T> current, T payload,
                                             BiConsumer<T, T> assertPayloadEquals) {
        var oldBytes = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        var newBytes = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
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
