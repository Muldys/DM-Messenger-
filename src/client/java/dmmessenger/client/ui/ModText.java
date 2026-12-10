package dmmessenger.client.ui;

import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.format.NoticeText;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import dmmessenger.groups.GroupAppearance;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.client.ClientTabStore;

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
            case "admin" -> tabTitle(id, fallback);
            default -> fallback;
        };
    }

    static Text tabText(TabsSyncPayload.TabEntry tab) {
        return tab.id().startsWith("group:") ? GroupAppearance.renderName(tab.displayName(), tab.chatColor())
                : Text.literal(tabTitle(tab.id(), tab.displayName()));
    }

    static Text dialogText(String id, String fallback) {
        if (id.startsWith("group:")) {
            for (var tab : ClientTabStore.get().tabs()) {
                if (tab.id().equals(id)) return tabText(tab);
            }
            return GroupAppearance.renderName(fallback, GroupAppearance.DEFAULT_COLOR);
        }
        return Text.literal(dialogTitle(id, fallback));
    }

    static String localizePreview(String preview) {
        if ("Голосовое сообщение".equals(preview) || "Voice message".equals(preview)) {
            return tr("Голосовое сообщение", "Voice message");
        }
        if (preview == null || !isEnglish()) {
            return preview == null ? "" : preview;
        }
        if (preview.startsWith("Вы: ")) {
            return "You: " + preview.substring(4);
        }
        return preview;
    }

    /** Translate only structured mod labels, keeping player text and click styles intact. */
    public static Text localizeChatMessage(Text message) {
        return ChatLinks.linkify(localizeChatMessage(message, isEnglish()));
    }

    static Text localizeChatMessage(Text message, boolean english) {
        MutableText localized;
        if (message.getContent() instanceof TranslatableTextContent content) {
            String notice = switch (content.getKey()) {
                case "dmmessenger.protocol.incompatible" -> english
                        ? "[DM] Incompatible DM Messenger versions. Update your client or use regular chat."
                        : "[DM] Версии DM Messenger несовместимы. Обновите клиент или пользуйтесь обычным чатом.";
                case "dmmessenger.security.throttled" -> english
                        ? "[DM] Too many requests. Please try again later." : "[DM] Слишком много запросов. Повторите позже.";
                case "dmmessenger.voice.disabled_group" -> english
                        ? "[DM] Voice messages are disabled in this group." : "[DM] В этой группе голосовые сообщения отключены.";
                case "dmmessenger.voice.disabled_groups" -> english
                        ? "[DM] Voice messages are disabled in group chats." : "[DM] Голосовые сообщения в групповых чатах отключены.";
                case "dmmessenger.voice.disabled_chat" -> english
                        ? "[DM] Voice messages are disabled in this chat." : "[DM] В этом чате голосовые сообщения отключены.";
                case "dmmessenger.local.no_receivers" -> english ? "Nobody is close enough to hear you."
                        : content.getFallback() != null ? content.getFallback() : "Поблизости нет игроков, которые могли бы вас услышать";
                default -> null;
            };
            if ("dmmessenger.voice.play".equals(content.getKey()) && content.getArgs().length == 1) {
                localized = Text.literal("[▶ " + (english ? "Voice" : "Голосовое") + " " + content.getArgs()[0] + "]");
            } else {
                localized = notice == null ? MutableText.of(message.getContent()) : localizedNotice(notice);
            }
        } else {
            localized = MutableText.of(message.getContent());
        }
        localized.setStyle(message.getStyle());
        for (Text child : message.getSiblings()) localized.append(localizeChatMessage(child, english));
        return localized;
    }

    private static MutableText localizedNotice(String notice) {
        if (!notice.startsWith(NoticeText.PREFIX)) return Text.literal(notice);
        return Text.empty()
                .append(Text.literal(NoticeText.PREFIX).styled(style -> style.withColor(NoticeText.PREFIX_COLOR)))
                .append(Text.literal(notice.substring(NoticeText.PREFIX.length())));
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
