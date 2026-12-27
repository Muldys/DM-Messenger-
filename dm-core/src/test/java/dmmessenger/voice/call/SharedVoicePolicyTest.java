package dmmessenger.voice.call;

import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class SharedVoicePolicyTest {
    @Test void generalUsesEitherEnabledLocalOrGlobalRightsWithoutTextModeOrRecordedVoiceSettings() {
        var config = config(Map.of("local", channel("local", true, Set.of()), "global", channel("global", true, Set.of())))
                .withChatVoice(false, false).withChatVoice(true, false);
        var rights = Set.of("dmmessenger.general", "dmmessenger.global.send", "dmmessenger.voice.send", "dmmessenger.voice.receive");
        var access = SharedVoicePolicy.permissions(config, "general", "world", rights::contains);
        assertTrue(access.canSend()); assertTrue(access.canReceive());
        assertFalse(SharedVoicePolicy.permissions(config, "admin", "world", rights::contains).accessible());
    }

    @Test void moderationReadAndSendStayIndependentAndTabFlagCannotGrantListening() {
        var config = config(Map.of("admin", channel("admin", true, Set.of())));
        var reader = Set.of("dmmessenger.admin.read", "dmmessenger.voice.receive");
        var read = SharedVoicePolicy.permissions(config, "admin", "world", reader::contains);
        assertFalse(read.canSend()); assertTrue(read.canReceive());
        var sender = Set.of("dmmessenger.admin.send", "dmmessenger.voice.send");
        var send = SharedVoicePolicy.permissions(config, "admin", "world", sender::contains);
        assertTrue(send.canSend()); assertFalse(send.canReceive());
        var tabOnly = Set.of("dmmessenger.admin", "dmmessenger.general", "dmmessenger.voice.send", "dmmessenger.voice.receive");
        assertFalse(SharedVoicePolicy.permissions(config, "admin", "world", tabOnly::contains).accessible());
        var crossed = Set.of("dmmessenger.admin.read", "dmmessenger.voice.send");
        assertFalse(SharedVoicePolicy.permissions(config, "admin", "world", crossed::contains).accessible());
    }

    @Test void configuredPermissionWorldAndEnabledStateAreAuthoritativeAndOnlyTwoKeysExist() {
        var custom = new ChannelDefinition("admin", true, "authorized_broadcast", "custom.read", "custom.send",
                "modded_only", "", 0, "", true, false, Set.of("world"));
        var config = config(Map.of("admin", custom, "local", channel("local", false, Set.of())));
        var defaults = Set.of("dmmessenger.admin.read", "dmmessenger.admin.send", "dmmessenger.voice.send", "dmmessenger.voice.receive");
        assertFalse(SharedVoicePolicy.permissions(config, "admin", "world", defaults::contains).accessible());
        assertTrue(SharedVoicePolicy.permissions(config, "admin", "world", node -> true).accessible());
        assertFalse(SharedVoicePolicy.permissions(config, "admin", "nether", node -> true).accessible());
        assertFalse(SharedVoicePolicy.permissions(config, "general", "world", node -> true).accessible());
        assertFalse(SharedVoicePolicy.permissions(config(Map.of("admin", channel("admin", false, Set.of()))),
                "admin", "world", node -> true).accessible());
        for (String key : List.of("Admin", "private", "group:1", "custom", ""))
            assertFalse(SharedVoicePolicy.permissions(config, key, "world", node -> true).accessible());
    }

    private static ConfigSnapshot config(Map<String, ChannelDefinition> channels) {
        return new ConfigSnapshot(null, channels, List.of(), Map.of(), Map.of(), Map.of());
    }
    private static ChannelDefinition channel(String id, boolean enabled, Set<String> worlds) {
        return new ChannelDefinition(id, enabled, id.equals("admin") ? "authorized_broadcast" : id.equals("local") ? "local_xz" : "global",
                id.equals("admin") ? "dmmessenger.admin.read" : "dmmessenger.general",
                id.equals("admin") ? "dmmessenger.admin.send" : "dmmessenger." + id + ".send", "all", "", 100, "!", true, false, worlds);
    }
}
