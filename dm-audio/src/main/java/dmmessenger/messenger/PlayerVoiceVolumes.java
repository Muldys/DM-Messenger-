package dmmessenger.messenger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Properties;
import java.util.UUID;

/** Local preferences, keyed by player identity rather than a mutable display name. */
public final class PlayerVoiceVolumes {
    public static final int MAX_PLAYERS = 256;
    private record Level(int volume, int audible) { }
    private final LinkedHashMap<UUID, Level> levels = new LinkedHashMap<>();

    public int volume(UUID player) { return levels.getOrDefault(player, new Level(100, 100)).volume; }

    public void set(UUID player, int percent) {
        int volume = Math.max(0, Math.min(100, percent));
        Level previous = levels.remove(player);
        levels.put(player, new Level(volume, volume > 0 ? volume : previous == null ? 100 : previous.audible));
        while (levels.size() > MAX_PLAYERS) levels.remove(levels.keySet().iterator().next());
    }

    public int toggleMuted(UUID player) {
        Level level = levels.getOrDefault(player, new Level(100, 100));
        set(player, level.volume > 0 ? 0 : level.audible);
        return volume(player);
    }

    public java.util.Map<UUID, Integer> snapshot() {
        var result = new LinkedHashMap<UUID, Integer>();
        levels.forEach((id, level) -> result.put(id, level.volume));
        return result;
    }

    public void load(Path path) throws IOException {
        if (!Files.exists(path)) return;
        if (Files.size(path) > 65_536) throw new IOException("Player volume preferences are too large");
        var properties = new Properties();
        try (var input = Files.newInputStream(path)) { properties.load(input); }
        levels.clear();
        for (String key : properties.stringPropertyNames()) {
            try {
                UUID player = UUID.fromString(key);
                String[] parts = properties.getProperty(key).split(",", 2);
                int volume = Integer.parseInt(parts[0]);
                int audible = parts.length == 2 ? Integer.parseInt(parts[1]) : Math.max(1, volume);
                if (volume < 0 || volume > 100 || audible < 1 || audible > 100) continue;
                levels.put(player, new Level(volume, audible));
                if (levels.size() == MAX_PLAYERS) break;
            } catch (IllegalArgumentException ignored) { }
        }
    }

    public void save(Path path) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        var properties = new Properties();
        levels.forEach((id, level) -> properties.setProperty(id.toString(), level.volume + "," + level.audible));
        Path temporary = Files.createTempFile(path.toAbsolutePath().getParent(), "dm-player-volumes-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) {
                properties.store(output, "DM Messenger local live voice volumes");
            }
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
}
