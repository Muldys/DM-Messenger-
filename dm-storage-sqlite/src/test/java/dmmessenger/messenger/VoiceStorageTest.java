package dmmessenger.messenger;

import dmmessenger.security.InputRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class VoiceStorageTest {
    @TempDir Path directory;

    @Test
    void sizeLimitCanBeChangedForNewUploadsAndExistingPlayback() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        String file = storage.save(UUID.randomUUID(), new byte[2048], 16);
        storage.configureMaxBytes(1024);
        assertThrows(IOException.class, () -> storage.load(file));
        assertThrows(IOException.class, () -> storage.save(UUID.randomUUID(), new byte[1025], 16));
        storage.configureMaxBytes(4096);
        assertEquals(2048, storage.load(file).length);
    }

    @Test
    void constructionIsLazyAndExistingRecordingsCountTowardQuota() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        Path root = directory.resolve("voice");
        assertFalse(Files.exists(root));
        Files.createDirectory(root);
        Files.write(root.resolve("existing.dmv"), new byte[InputRules.MAX_VOICE_BYTES - 1]);

        String saved = storage.save(UUID.randomUUID(), new byte[]{42}, 1);
        assertArrayEquals(new byte[]{42}, storage.load(saved));
        assertThrows(IOException.class, () -> storage.save(UUID.randomUUID(), new byte[]{1}, 1));
        assertEquals(InputRules.MAX_VOICE_BYTES - 1, Files.size(root.resolve("existing.dmv")));
    }

    @Test
    void concurrentSavesCannotExceedQuota() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        var executor = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    try {
                        storage.save(UUID.randomUUID(), new byte[InputRules.MAX_VOICE_BYTES / 4], 1);
                        return true;
                    } catch (IOException full) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int saved = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) saved++;
            }
            assertEquals(4, saved);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
        try (var paths = Files.walk(directory.resolve("voice"))) {
            assertEquals(4, paths.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void rejectsTraversalAndAbsolutePathsWithoutTouchingOutsideFiles() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        Path outside = directory.resolve("outside.dmv");
        Files.writeString(outside, "keep");
        for (String invalid : List.of("../outside.dmv", "nested/../../outside.dmv", "nested/../outside.dmv",
                "./outside.dmv", "..\\outside.dmv", ".. /outside.dmv", "alias./outside.dmv",
                outside.toString(), "C:/outside.dmv", "")) {
            assertThrows(SecurityException.class, () -> storage.load(invalid), invalid);
        }
        assertThrows(SecurityException.class, () -> new VoiceStorage(directory, "../escape"));
        assertThrows(SecurityException.class, () -> new VoiceStorage(directory, outside.toString()));
        assertEquals("keep", Files.readString(outside));
    }

    @Test
    void rejectsOversizedUploadsAndFilesAndDirectories() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        assertThrows(IOException.class, () -> storage.save(UUID.randomUUID(),
                new byte[InputRules.MAX_VOICE_BYTES + 1], 10));
        assertFalse(Files.exists(directory.resolve("voice")));
        Files.createDirectories(directory.resolve("voice/folder"));
        Files.write(directory.resolve("voice/oversized.dmv"), new byte[InputRules.MAX_VOICE_BYTES + 1]);
        assertThrows(IOException.class, () -> storage.load("oversized.dmv"));
        assertThrows(IOException.class, () -> storage.load("folder"));
        Files.write(directory.resolve("voice/limit.dmv"), new byte[InputRules.MAX_VOICE_BYTES]);
        assertEquals(InputRules.MAX_VOICE_BYTES, storage.load("limit.dmv").length);
    }

    @Test
    void failedSaveDoesNotConsumeQuotaOrDeleteBlockingFile() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        UUID owner = UUID.randomUUID();
        Files.createDirectory(directory.resolve("voice"));
        Path blocker = directory.resolve("voice").resolve(owner.toString());
        Files.writeString(blocker, "keep");
        assertThrows(IOException.class, () -> storage.save(owner, new byte[100], 1));
        assertEquals("keep", Files.readString(blocker));
        Files.delete(blocker);
        // The initial scan conservatively retains the four externally removed bytes.
        assertNotNull(storage.save(owner, new byte[InputRules.MAX_VOICE_BYTES - 4], 1));
    }

    @Test
    void rejectsSymbolicRootOwnerAndRecordingWithoutDeletingTargets() throws Exception {
        Path outside = Files.createDirectory(directory.resolve("outside"));
        Files.writeString(outside.resolve("keep.dmv"), "keep");
        createSymbolicLink(directory.resolve("linked"), outside);
        VoiceStorage linkedRoot = new VoiceStorage(directory, "linked");
        assertThrows(IOException.class, () -> linkedRoot.save(UUID.randomUUID(), new byte[1], 1));
        assertThrows(IOException.class, () -> linkedRoot.load("keep.dmv"));

        Path root = Files.createDirectory(directory.resolve("voice"));
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        // Initialize accounting before introducing the owner link to test the save path itself.
        storage.save(UUID.randomUUID(), new byte[1], 1);
        UUID owner = UUID.randomUUID();
        createSymbolicLink(root.resolve(owner.toString()), outside);
        assertThrows(IOException.class, () -> storage.save(owner, new byte[1], 1));
        assertThrows(IOException.class, () -> storage.load(owner + "/keep.dmv"));
        createSymbolicLink(root.resolve("linked.dmv"), outside.resolve("keep.dmv"));
        assertThrows(IOException.class, () -> storage.load("linked.dmv"));
        assertEquals("keep", Files.readString(outside.resolve("keep.dmv")));
        try (var children = Files.list(outside)) {
            assertEquals(1, children.count());
        }
    }

    private static void createSymbolicLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException denied) {
            assumeTrue(false, "Symbolic links unavailable: " + denied.getMessage());
        }
    }
}
