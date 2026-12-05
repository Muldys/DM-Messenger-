package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfiguredChannelsConfigTest {
    @TempDir Path path;
    @Test void worldListsAndNoticeAreLoadedAndOldFilesAreDocumented() throws Exception {
        ConfigLoader loader = new ConfigLoader(path, "ru", java.util.Locale.ROOT);
        loader.load();
        Path channels=path.resolve("channels.yml");
        String old=Files.readString(channels).replace("worlds: []", "worlds: [minecraft:overworld]")
                .replace("notify_no_receivers: true", "notify_no_receivers: false");
        Files.writeString(channels,old);
        var channel=loader.load().channels().get("local");
        assertFalse(channel.notifyNoReceivers());
        assertTrue(channel.allowsWorld("minecraft:overworld"));
        assertFalse(channel.allowsWorld("minecraft:the_nether"));
        Files.writeString(channels, old.replaceAll("(?m)^  worlds:.*\\R", ""));
        loader.load();
        assertTrue(Files.readString(channels).contains("worlds: []"));
    }
    @Test void malformedWorldListsAndChangedBuiltinRoutesRejectReload() throws Exception {
        ConfigLoader loader=new ConfigLoader(path); loader.load();
        Path file=path.resolve("channels.yml"); String original=Files.readString(file);
        for(String invalid: java.util.List.of("worlds: [world]", "worlds: [minecraft:overworld, minecraft:overworld]")) {
            Files.writeString(file, original.replace("worlds: []", invalid));
            assertThrows(ConfigException.class,loader::load);
        }
        Files.writeString(file,original.replace("routing: local_xz","routing: global"));
        assertThrows(ConfigException.class,loader::load);
    }
}
