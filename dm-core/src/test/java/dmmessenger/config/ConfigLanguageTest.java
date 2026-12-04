package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ConfigLanguageTest {
    private static final List<String> FILES = List.of("config.yml", "channels.yml", "tabs.yml", "messages.yml",
            "reports.yml", "permissions.yml", "messenger.yml", "security.yml");
    @TempDir Path directory;

    @Test void allTemplateValuesAreIdenticalInBothLanguages() throws Exception {
        for (String file : FILES) {
            String en = ConfigComments.template(file, "en"), ru = ConfigComments.template(file, "ru");
            Object enValues = ConfigComments.yaml().load(en), ruValues = ConfigComments.yaml().load(ru);
            assertEquals(enValues, ruValues, file);
            assertEquals(en, ConfigComments.translate(ru, file, "en"), file);
            assertEquals(ru, ConfigComments.translate(en, file, "ru"), file);
        }
    }
    @Test void bootChoiceCreatesRussianCommentsAndIsPersistedAcrossBoots() throws Exception {
        new ConfigLoader(directory, "ru", Locale.ENGLISH).load();
        assertEquals(ConfigComments.template("security.yml", "ru"), Files.readString(directory.resolve("security.yml")));
        assertTrue(Files.readString(directory.resolve("config.yml")).contains("config_language: ru"));
        new ConfigLoader(directory, "en", Locale.ENGLISH).load();
        assertEquals(ConfigComments.template("security.yml", "ru"), Files.readString(directory.resolve("security.yml")));
        Files.delete(directory.resolve("messenger.yml"));
        new ConfigLoader(directory, "en", Locale.ENGLISH).load();
        assertEquals(ConfigComments.template("messenger.yml", "ru"), Files.readString(directory.resolve("messenger.yml")));
    }
    @Test void autoUsesJavaLanguageWithEnglishFallback() {
        assertEquals("ru", ConfigComments.resolve("auto", Locale.forLanguageTag("ru-RU")));
        assertEquals("en", ConfigComments.resolve("auto", Locale.forLanguageTag("de-DE")));
        assertEquals("en", ConfigComments.resolve("en", Locale.forLanguageTag("ru-RU")));
        assertThrows(ConfigException.class, () -> ConfigComments.resolve("de", Locale.ENGLISH));
    }
    @Test void languageChangePreservesValuesCustomCommentsAndHashesInsideScalars() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        String source = Files.readString(security).replace("player_budget_percent: 100", "player_budget_percent: 150")
                + "\n# My own note stays exactly as written\ncustom_emoji: \"😀 # literal\" # private note\n"
                + "custom_block: |\n  # DM Messenger security settings.\n  keep: this is a string\n"
                + "custom_multiline: \"first\n  # DM Messenger security settings.\n  last\"\n";
        Files.writeString(security, source);
        Object before = ConfigComments.yaml().load(source);
        loader.changeCommentLanguage("ru");
        String translated = Files.readString(security);
        assertEquals(before, ConfigComments.yaml().load(translated));
        assertTrue(translated.contains("# My own note stays exactly as written"));
        assertTrue(translated.contains("\"😀 # literal\" # private note"));
        assertTrue(translated.contains("  # DM Messenger security settings."));
        assertTrue(Files.readString(directory.resolve("config.yml")).contains("config_language: ru"));
        loader.changeCommentLanguage("en");
        assertEquals(source, Files.readString(security));
    }
    @Test void manualLanguageSettingWinsOverBootPropertyAndSurvivesReload() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path config = directory.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("config_language: en", "config_language: ru"));
        loader.load();
        assertEquals(ConfigComments.template("security.yml", "ru"), Files.readString(directory.resolve("security.yml")));
    }
    @Test void invalidLanguageOrInvalidConfigurationDoesNotRewriteExistingFiles() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        String before = Files.readString(directory.resolve("config.yml"));
        assertThrows(ConfigException.class, () -> loader.changeCommentLanguage("invalid"));
        assertEquals(before, Files.readString(directory.resolve("config.yml")));
        Path security = directory.resolve("security.yml");
        Files.writeString(security, Files.readString(security).replace("player_budget_percent: 100", "player_budget_percent: 0"));
        assertThrows(ConfigException.class, () -> loader.changeCommentLanguage("ru"));
        assertEquals(before, Files.readString(directory.resolve("config.yml")));
    }
    @Test void addingLanguageSupportsDocumentMarkersAndFlowMappings() {
        for (String source : List.of("---\nschema_version: 1\n...\n", "{schema_version: 1}\n")) {
            String updated = ConfigComments.withLanguage(source, "ru");
            Map<?, ?> values = ConfigComments.yaml().load(updated);
            assertEquals(1, values.get("schema_version"));
            assertEquals("ru", values.get("config_language"));
        }
    }
    @Test void crlfFormattingIsPreservedWhenTranslatingComments() throws Exception {
        String source = ConfigComments.template("security.yml", "en").replace("\r\n", "\n").replace("\n", "\r\n");
        String result = ConfigComments.translate(source, "security.yml", "ru");
        assertEquals(ConfigComments.template("security.yml", "ru").replace("\r\n", "\n").replace("\n", "\r\n"), result);
    }

    @Test void missingInlineDocumentationIsAddedWithoutChangingPermissionValuesOrCustomNotes() throws Exception {
        String source = "schema_version: 1\ndefaults:\n  dmmessenger.general: false\n"
                + "  dmmessenger.local.send: true # My custom policy\n"
                + "  dmmessenger.format.color: false # &0-&f\n"
                + "  dmmessenger.format.hex: false # Reserved permission for &#RRGGBB; formatting is currently available to everyone.\n"
                + "  dmmessenger.format.gradient: false # Резерв права на <gradient:#A:#B>; оформление сейчас доступно всем.\n"
                + "  dmmessenger.format.style: false # Styles reserved for our moderation team\n";
        Object before = ConfigComments.yaml().load(source);
        String ru = ConfigComments.translate(source, "permissions.yml", "ru");
        assertEquals(before, ConfigComments.yaml().load(ru));
        assertTrue(ru.contains("dmmessenger.general: false  # Чтение общего чата"));
        assertTrue(ru.contains("dmmessenger.local.send: true # My custom policy"));
        assertTrue(ru.contains("dmmessenger.format.color: false # Однотонные цвета"));
        assertTrue(ru.contains("dmmessenger.format.hex: false # Дополнительное право"));
        assertTrue(ru.contains("dmmessenger.format.gradient: false # Двухцветные градиенты"));
        assertTrue(ru.contains("dmmessenger.format.style: false # Styles reserved for our moderation team"));
        String en = ConfigComments.translate(ru, "permissions.yml", "en");
        assertEquals(before, ConfigComments.yaml().load(en));
        assertTrue(en.contains("dmmessenger.general: false  # Read general chat"));
        assertTrue(en.contains("# My custom policy"));
        assertEquals(en, ConfigComments.translate(en, "permissions.yml", "en"));
    }

    @Test void inlineDocsDoNotEnterMultilineStringsOrFlowMappings() throws Exception {
        String source = "schema_version: 1\nmessages:\n  local.no_receivers: \"first\n    second\"\n";
        Object before = ConfigComments.yaml().load(source);
        String translated = ConfigComments.translate(source, "messages.yml", "ru");
        assertEquals(before, ConfigComments.yaml().load(translated));
        assertTrue(translated.contains("local.no_receivers: \"first\n    second\""));
        String flow = "{schema_version: 1, defaults: {dmmessenger.general: true}}\n";
        assertEquals(flow, ConfigComments.translate(flow, "permissions.yml", "ru"));
    }
}
