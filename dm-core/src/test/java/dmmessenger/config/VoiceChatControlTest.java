package dmmessenger.config;

import dmmessenger.permissions.PermissionPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class VoiceChatControlTest {
    @TempDir Path directory;

    @Test void savesIndependentSwitchesAndPreservesCommentsAndOtherSettings() throws Exception {
        var loader = new ConfigLoader(directory, "ru", Locale.forLanguageTag("ru"));
        var initial = loader.load();
        Path file = directory.resolve("messenger.yml");
        String before = Files.readString(file);
        loader.setChatVoice(false, false);
        assertEquals(before.replace("local_chat: true", "local_chat: false").replace("global_chat: true", "global_chat: false"), Files.readString(file));
        var generalOff = loader.load().messenger();
        assertFalse(generalOff.localChatVoice());
        assertFalse(generalOff.globalChatVoice());
        assertTrue(generalOff.adminChatVoice());
        loader.setChatVoice(true, false);
        assertFalse(loader.load().messenger().adminChatVoice());
        loader.setChatVoice(false, true);
        var persisted = new ConfigLoader(directory).load().messenger();
        assertTrue(persisted.localChatVoice());
        assertTrue(persisted.globalChatVoice());
        assertFalse(persisted.adminChatVoice());
        assertEquals(initial.messenger().maxVoiceSeconds(), persisted.maxVoiceSeconds());
        assertEquals(initial.messenger().groupsChatsVoice(), persisted.groupsChatsVoice());
    }

    @Test void changingActiveSnapshotDoesNotApplyOtherFileEdits() {
        var initial = new ConfigLoader(directory).load();
        var next = initial.withChatVoice(true, false);
        assertEquals(initial.security(), next.security());
        assertEquals(initial.database(), next.database());
        assertEquals(initial.channels(), next.channels());
        assertEquals(initial.messenger().withChatVoice(true, false), next.messenger());
        assertTrue(initial.messenger().adminChatVoice());
    }

    @Test void supportsFlowYamlAndMissingLegacySwitches() throws Exception {
        String source = "voice: {enabled: true, local_chat: true, global_chat: false, admin_chat: true}\n";
        assertEquals(source.replace("local_chat: true", "local_chat: false"), ConfigComments.withChatVoice(source, false, false));
        String legacy = "voice:\n  enabled: true\n";
        String edited = ConfigComments.withChatVoice(legacy, false, false);
        assertTrue(edited.contains("local_chat: false"));
        assertTrue(edited.contains("global_chat: false"));
        assertFalse(edited.contains("admin_chat:"));
    }

    @Test void rejectsInvalidOrSharedSettingsWithoutWriting() throws Exception {
        new ConfigLoader(directory).load();
        Path file = directory.resolve("messenger.yml");
        String shared = Files.readString(file).replace("local_chat: true", "local_chat: &same true") + "other: *same\n";
        Files.writeString(file, shared);
        assertThrows(ConfigException.class, () -> new ConfigLoader(directory).setChatVoice(false, false));
        assertEquals(shared, Files.readString(file));
        String invalid = shared.replace("enabled: true", "enabled: incorrect");
        Files.writeString(file, invalid);
        assertThrows(ConfigException.class, () -> new ConfigLoader(directory).setChatVoice(true, false));
        assertEquals(invalid, Files.readString(file));
        assertThrows(ConfigException.class, () -> ConfigComments.withChatVoice("voice: &shared {admin_chat: true}\nother: *shared\n", true, false));
    }

    @Test void upgradesLocalizedPermissionCommentsWithSeparateExplicitGrants() throws Exception {
        for (String language : new String[]{"ru", "en"}) {
            var loader = new ConfigLoader(directory, language, Locale.ENGLISH);
            loader.load();
            Path file = directory.resolve("permissions.yml");
            Files.writeString(file, Files.readString(file).replaceAll("(?m)^.*dmmessenger\\.voice\\..*\\R?", ""));
            var updated = loader.changeCommentLanguage(language);
            for (String node : Set.of("dmmessenger.voicemessages.general.toggle", "dmmessenger.voicemessages.admin.toggle")) {
                assertEquals(false, updated.permissionDefaults().get(node));
                assertFalse(PermissionPolicy.allowed(node, null, updated.permissionDefaults()));
                assertTrue(PermissionPolicy.allowed(node, true, updated.permissionDefaults()));
            }
            String content = Files.readString(file);
            assertTrue(content.contains(language.equals("ru") ? "голосовые чата модерации" : "control moderation voice messages"));
        }
    }

    @Test void addsMissingVoiceSwitchesUsingPersistedCommentLanguage() throws Exception {
        var loader = new ConfigLoader(directory, "ru", Locale.ENGLISH);
        loader.load();
        Path file = directory.resolve("messenger.yml");
        Files.writeString(file, Files.readString(file).replaceAll("(?m)^  (local_chat|global_chat):.*\\R?", ""));
        loader.setChatVoice(false, false);
        String updated = Files.readString(file);
        assertTrue(updated.contains("local_chat: false  # Разрешить отправку голосовых в локальный чат."));
        assertFalse(loader.load().messenger().localChatVoice());
    }
}
