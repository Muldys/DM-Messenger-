package dmmessenger.messenger;

import dmmessenger.network.VoiceSendPayload;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.UUID;

/**
 * Own one instance per configured root, and invoke disk operations on the file worker.
 * The constructor does no I/O; quota accounting is initialized by the first save.
 */
public final class VoiceStorage {
    private final Path rootDir;
    private boolean quotaInitialized;
    private long totalBytes;
    private volatile int maxBytes = VoiceSendPayload.MAX_BYTES;

    public void configureMaxBytes(int bytes) {
        if (bytes < 1024 || bytes > VoiceSendPayload.MAX_BYTES) throw new IllegalArgumentException("Invalid voice size limit");
        maxBytes = bytes;
    }

    public VoiceStorage(Path configDir, String storageSubdir) {
        Path base = configDir.toAbsolutePath().normalize();
        Path relative = checkedRelative(storageSubdir);
        this.rootDir = base.resolve(relative).normalize();
        if (!rootDir.startsWith(base)) {
            throw new IllegalArgumentException("Voice storage must be inside the configuration directory");
        }
    }

    /** Serializes quota checks and writes, including failures, without rescanning after each save. */
    public synchronized String save(UUID ownerUuid, byte[] audioData, int maxStorageMb) throws IOException {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(audioData, "audioData");
        if (audioData.length > maxBytes) {
            throw new IOException("Voice recording exceeds the upload limit");
        }
        if (maxStorageMb <= 0) {
            throw new IOException("Voice storage is full");
        }
        ensureDirectories(rootDir);
        initializeQuota();
        long maxBytes = (long) maxStorageMb * 1024L * 1024L;
        if (totalBytes > maxBytes - audioData.length) {
            throw new IOException("Voice storage is full");
        }
        String fileName = ownerUuid + "/" + UUID.randomUUID() + ".dmv";
        Path target = resolveSafe(fileName);
        ensureDirectories(target.getParent());

        // Reserve before opening. If cleanup cannot safely remove our file, keep the
        // reservation rather than undercount a partial recording.
        totalBytes += audioData.length;
        boolean created = false;
        Object fileKey = null;
        try {
            try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                created = true;
                fileKey = attributes(target).fileKey();
                ByteBuffer buffer = ByteBuffer.wrap(audioData);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
            }
            return fileName;
        } catch (IOException | RuntimeException failure) {
            if (!created) {
                totalBytes -= audioData.length;
            } else {
                try {
                    rejectLinks(target.getParent());
                    BasicFileAttributes current = attributes(target);
                    // Only clean up while the path still identifies our regular file.
                    if (fileKey != null && current.isRegularFile() && fileKey.equals(current.fileKey())) {
                        Files.delete(target);
                        totalBytes -= audioData.length;
                    }
                } catch (java.nio.file.NoSuchFileException removed) {
                    totalBytes -= audioData.length;
                } catch (IOException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }

    public byte[] load(String fileName) throws IOException {
        int limit = maxBytes;
        Path target = resolveSafe(fileName);
        rejectLinks(target);
        BasicFileAttributes attrs = attributes(target);
        if (!attrs.isRegularFile() || attrs.size() > limit) {
            throw new IOException("Invalid voice recording file or size");
        }
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            // Read at most MAX_BYTES + 1 even if the file grows after its size check.
            ByteBuffer data = ByteBuffer.allocate(limit + 1);
            while (data.hasRemaining() && channel.read(data) != -1) {
                // Continue until EOF or the bounded buffer fills.
            }
            if (!data.hasRemaining()) {
                throw new IOException("Voice recording exceeds the upload limit");
            }
            byte[] result = new byte[data.position()];
            data.flip();
            data.get(result);
            return result;
        }
    }

    private Path resolveSafe(String relative) {
        Path target = rootDir.resolve(checkedRelative(relative)).normalize();
        if (!target.startsWith(rootDir) || target.equals(rootDir)) {
            throw new SecurityException("Invalid voice recording path");
        }
        return target;
    }

    private static Path checkedRelative(String value) {
        if (value == null || value.isBlank() || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0) {
            throw new SecurityException("Invalid voice storage path");
        }
        Path path;
        try {
            path = Path.of(value);
        } catch (InvalidPathException invalid) {
            throw new SecurityException("Invalid voice storage path", invalid);
        }
        if (path.isAbsolute()) {
            throw new SecurityException("Absolute voice storage paths are forbidden");
        }
        for (Path part : path) {
            String name = part.toString();
            // Windows can alias trailing dots/spaces to another path component.
            if (name.equals("..") || name.equals(".") || name.endsWith(".") || name.endsWith(" ")) {
                throw new SecurityException("Voice storage traversal is forbidden");
            }
        }
        return path;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static void rejectLinks(Path target) throws IOException {
        Path current = target.getRoot();
        for (Path part : target) {
            current = current.resolve(part);
            BasicFileAttributes attrs = attributes(current);
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("Symbolic links are forbidden in voice storage paths");
            }
        }
    }

    private static void ensureDirectories(Path directory) throws IOException {
        Path current = directory.getRoot();
        for (Path part : directory) {
            current = current.resolve(part);
            try {
                Files.createDirectory(current);
            } catch (FileAlreadyExistsException exists) {
                // Inspect without following links, including existing ancestors.
            }
            BasicFileAttributes attrs = attributes(current);
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("Voice storage path is not a real directory");
            }
        }
    }

    private void initializeQuota() throws IOException {
        if (quotaInitialized) {
            return;
        }
        long[] bytes = {0L};
        Files.walkFileTree(rootDir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink()) {
                    throw new IOException("Symbolic links are forbidden in voice storage");
                }
                if (attrs.isRegularFile()) {
                    try {
                        bytes[0] = Math.addExact(bytes[0], attrs.size());
                    } catch (ArithmeticException overflow) {
                        throw new IOException("Voice storage size overflow", overflow);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        totalBytes = bytes[0];
        quotaInitialized = true;
    }
}
