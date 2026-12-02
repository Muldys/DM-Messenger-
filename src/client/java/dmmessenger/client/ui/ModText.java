package dmmessenger.client.ui;

import dmmessenger.client.audio.VoiceAudioEngine;
import net.minecraft.client.MinecraftClient;

public final class ModText {
    private ModText() {}

    public static String tr(String russian, String english) {
        return isEnglish() ? english : russian;
    }

    static String tabTitle(String id, String fallback) {
        return switch (id) {
            case "general" -> tr("Общий", "General");
            case "admin" -> tr("Модерация", "Admin");
            default -> fallback;
        };
    }

    static String dialogTitle(String id, String fallback) {
        return switch (id) {
            case "general" -> tr("Общий чат", "General Chat");
            case "admin" -> tr("Админ-чат", "Admin Chat");
            default -> fallback;
        };
    }

    static String localizePreview(String preview) {
        if (preview == null || !isEnglish()) {
            return preview == null ? "" : preview;
        }
        if (preview.startsWith("Вы: ")) {
            return "You: " + preview.substring(4);
        }
        if (preview.equals("Голосовое сообщение")) {
            return "Voice message";
        }
        return preview;
    }

    private static boolean isEnglish() {
        return switch (VoiceAudioEngine.get().selectedLanguage()) {
            case "en" -> true;
            case "ru" -> false;
            default -> {
                MinecraftClient client = MinecraftClient.getInstance();
                String language = client != null && client.getLanguageManager() != null
                        ? client.getLanguageManager().getLanguage() : null;
                yield language != null && !language.startsWith("ru")
                        && !language.startsWith("uk") && !language.startsWith("be");
            }
        };
    }
}
