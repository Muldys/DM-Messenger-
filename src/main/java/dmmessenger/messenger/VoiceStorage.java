package dmmessenger.messenger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Manages disk storage for compressed voice recordings with directory traversal and quota guards.
 */
public final class VoiceStorage {
    private final Path rootDir;

    public VoiceStorage(Path configDir, String storageSubdir) {
        Path base = configDir.toAbsolutePath().normalize();
        Path resolved = base.resolve(storageSubdir).normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException("Директория голосовых сообщений выходит за пределы config/dmmessenger");
        }
        this.rootDir = resolved;
    }

    public String save(UUID ownerUuid, byte[] audioData, int maxStorageMb) throws IOException {
        Files.createDirectories(rootDir);
        long maxBytes = (long) maxStorageMb * 1024L * 1024L;
        if (currentTotalBytes() + audioData.length > maxBytes) {
            throw new IOException("Хранилище голосовых сообщений заполнено");
        }
        String fileName = ownerUuid + "/" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8) + ".dmv";
        Path target = resolveSafe(fileName);
        Files.createDirectories(target.getParent());
        Files.write(target, audioData);
        return fileName;
    }

    public byte[] load(String fileName) throws IOException {
        Path target = resolveSafe(fileName);
        if (!Files.exists(target)) {
            throw new IOException("Файл голосового сообщения не найден");
        }
        return Files.readAllBytes(target);
    }

    private Path resolveSafe(String relative) {
        Path target = rootDir.resolve(relative).normalize();
        if (!target.startsWith(rootDir)) {
            throw new SecurityException("Некорректный путь к файлу голосового сообщения");
        }
        return target;
    }

    private long currentTotalBytes() throws IOException {
        if (!Files.exists(rootDir)) return 0L;
        try (Stream<Path> walk = Files.walk(rootDir)) {
            return walk.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try { return Files.size(p); } catch (IOException e) { return 0L; }
                    })
                    .sum();
        }
    }
}
