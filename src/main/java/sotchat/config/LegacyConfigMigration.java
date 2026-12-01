package sotchat.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

/** Copies an existing installation before opening its database in the new location. */
public final class LegacyConfigMigration {
    private LegacyConfigMigration() { }

    public static Path prepare(Path configRoot) {
        Path target = configRoot.resolve("dm_messenger");
        Path legacy = configRoot.resolve("sotchat");
        Path marker = target.resolve(".legacy-migration-complete");
        if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS) || Files.exists(marker)) return target;
        try (Stream<Path> entries = Files.walk(legacy)) {
            for (Path source : entries.toList()) {
                if (Files.isSymbolicLink(source)) continue;
                Path destination = target.resolve(legacy.relativize(source));
                if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(destination);
                } else if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                        && !Files.exists(destination)) {
                    Files.createDirectories(destination.getParent());
                    Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
            Files.writeString(marker, "Migrated from config/sotchat; original files retained.\n");
            return target;
        } catch (IOException e) {
            throw new IllegalStateException("DM Messenger: не удалось перенести config/sotchat", e);
        }
    }
}
