package dmmessenger.client.ui;

import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.format.NoticeText;
import dmmessenger.groups.GroupAppearance;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.TabsSyncPayload.TabEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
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

    static Component tabText(TabsSyncPayload.TabEntry tab) {
        return tab.id().startsWith("group:") ? GroupAppearance.renderName(tab.displayName(), tab.chatColor())
                : Component.literal(tabTitle(tab.id(), tab.displayName()));
    }

    static Component dialogText(String id, String fallback) {
        if (id.startsWith("group:")) {
            for (var tab : ClientTabStore.get().tabs()) {
                if (tab.id().equals(id)) return tabText(tab);
            }
            return GroupAppearance.renderName(fallback, GroupAppearance.DEFAULT_COLOR);
        }
        return Component.literal(dialogTitle(id, fallback));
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
    public static Component localizeChatMessage(Component message) {
        return ChatLinks.linkify(localizeChatMessage(message, isEnglish()));
    }

    static Component localizeChatMessage(Component message, boolean english) {
        MutableComponent localized;
        if (message.getContents() instanceof TranslatableContents content) {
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
                Object duration = content.getArgs()[0];
                String durationText = duration instanceof Component component ? component.getString() : String.valueOf(duration);
                localized = Component.literal("[▶ " + (english ? "Voice" : "Голосовое") + " " + durationText + "]");
            } else {
                localized = notice == null ? MutableComponent.create(message.getContents()) : localizedNotice(notice);
            }
        } else {
            localized = MutableComponent.create(message.getContents());
        }
        localized.setStyle(message.getStyle());
        for (Component child : message.getSiblings()) localized.append(localizeChatMessage(child, english));
        return localized;
    }

    private static MutableComponent localizedNotice(String notice) {
        if (!notice.startsWith(NoticeText.PREFIX)) return Component.literal(notice);
        return Component.empty()
                .append(Component.literal(NoticeText.PREFIX).withStyle(style -> style.withColor(NoticeText.PREFIX_COLOR)))
                .append(Component.literal(notice.substring(NoticeText.PREFIX.length())));
    }

    private static boolean isEnglish() {
        return switch (VoiceAudioEngine.get().selectedLanguage()) {
            case "en" -> true;
            case "ru" -> false;
            default -> {
                Minecraft client = Minecraft.getInstance();
                String language = client != null && client.getLanguageManager() != null
                        ? client.getLanguageManager().getSelected() : null;
                yield language != null && !language.startsWith("ru")
                        && !language.startsWith("uk") && !language.startsWith("be");
            }
        };
    }
}
