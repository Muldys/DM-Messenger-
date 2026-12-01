package dmmessenger.config;

import java.nio.file.Path;

/** Keeps this mod's server files separate from earlier installations. */
public final class ConfigPaths {
    private ConfigPaths() { }

    public static Path serverDirectory(Path configRoot) {
        return configRoot.resolve("dmmessenger");
    }
}
