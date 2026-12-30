package dmmessenger.network;

import dmmessenger.config.SecurityOptions;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.protocol.WireDecodeException;
import dmmessenger.protocol.WireLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VoiceUploadAssemblerTest {
    private static VoiceUploadAssembler assembler() {
        return new VoiceUploadAssembler(() -> new SecurityOptions.Transport(V5Protocol.MAX_BODY_BYTES, 1, 0));
    }

    @Test void completeUploadChargesBytesOnceBeforeAllocationAndPreservesAudio() {
        byte[] audio = new byte[70_000];
        audio[69_999] = 123;
        var frames = frames(audio);
        var charged = new AtomicInteger();
        try (var assembler = assembler()) {
            Object connection = new Object();
            Messages.VoiceSend complete = null;
            for (byte[] frame : frames)
                complete = assembler.accept(connection, 11, frame, 0, bytes -> {
                    charged.addAndGet(bytes);
                    return true;
                });
            assertNotNull(complete);
            assertArrayEquals(audio, complete.audioData());
            assertEquals(audio.length, charged.get());
        }
    }

    @Test void revocationThenGrantCannotFinishAnEarlierUpload() {
        var frames = frames(new byte[70_000]);
        Object connection = new Object();
        try (var assembler = assembler()) {
            assertNull(assembler.accept(connection, 11, frames.get(0), 0, bytes -> true));
            assertNull(assembler.accept(connection, 0, frames.get(1), 0, bytes -> fail("Revoked upload must not reserve bytes")));
            assertThrows(WireDecodeException.class, () -> assembler.accept(connection, 12, frames.get(1), 0, bytes -> true));
            assertNull(assembler.accept(connection, 12, frames.get(0), 0, bytes -> true));
            assertNull(assembler.accept(connection, 12, frames.get(1), 0, bytes -> true));
            assertNotNull(assembler.accept(connection, 12, frames.get(2), 0, bytes -> true));
        }
    }

    @Test void revisionChangeWithoutAnObservedBlockedTickAlsoDiscardsOldAssembly() {
        var frames = frames(new byte[70_000]);
        Object connection = new Object();
        try (var assembler = assembler()) {
            assembler.accept(connection, 11, frames.get(0), 0, bytes -> true);
            assertThrows(WireDecodeException.class, () -> assembler.accept(connection, 13, frames.get(1), 0, bytes -> true));
        }
    }

    @Test void reconnectNeverInheritsAnotherConnectionAssembly() {
        var frames = frames(new byte[70_000]);
        try (var assembler = assembler()) {
            Object first = new Object(), replacement = new Object();
            assembler.accept(first, 11, frames.get(0), 0, bytes -> true);
            assertThrows(WireDecodeException.class, () -> assembler.accept(replacement, 11, frames.get(1), 0, bytes -> true));
            assertNotNull(finish(assembler, first, 11, frames.subList(1, frames.size()), 0));
        }
    }

    @Test void quotaIsSharedAndReleasedByDisconnectExpiryAndClose() {
        var frames = frames(new byte[WireLimits.MAX_VOICE_BYTES]);
        Object first = new Object(), next = new Object();
        try (var assembler = assembler()) {
            assembler.accept(first, 1, frames.get(0), 0, bytes -> true);
            assertThrows(WireDecodeException.class, () -> assembler.accept(next, 2, frames.get(0), 0, bytes -> true));
            assembler.discard(first);
            assertNull(assembler.accept(next, 2, frames.get(0), 0, bytes -> true));
            assembler.expire(1_000_000_001L, (connection, revision) -> true);
            assertNull(assembler.accept(first, 3, frames.get(0), 1_000_000_001L, bytes -> true));
            assembler.close();
            assertNull(assembler.accept(next, 4, frames.get(0), 1_000_000_001L, bytes -> true));
        }
    }

    @Test void deniedUploadAndForeignMessageTypeAreRejectedBeforeAssembly() {
        var frames = frames(new byte[70_000]);
        try (var assembler = assembler()) {
            Object connection = new Object();
            assertThrows(WireDecodeException.class, () -> assembler.accept(connection, 1, frames.get(0), 0, bytes -> false));
            byte[] wrong = frames.get(0).clone();
            wrong[0] = (byte) V5Protocol.MESSENGER_ACTION.id();
            assertThrows(WireDecodeException.class, () -> assembler.accept(connection, 1, wrong, 0, bytes -> fail("Foreign message")));
            assertNull(assembler.accept(connection, 1, frames.get(0), 0, bytes -> true));
        }
    }

    private static Messages.VoiceSend finish(VoiceUploadAssembler assembler, Object connection, long revision,
            List<byte[]> frames, long now) {
        Messages.VoiceSend result = null;
        for (byte[] frame : frames) result = assembler.accept(connection, revision, frame, now, bytes -> true);
        return result;
    }

    private static List<byte[]> frames(byte[] audio) {
        var frames = new ArrayList<byte[]>();
        new V5Frames.Sender(V5Protocol.Direction.CLIENT_TO_SERVER).send(V5Protocol.VOICE_SEND,
                new Messages.VoiceSend("channel:global", 30_000, audio), frames::add);
        return frames;
    }
}
