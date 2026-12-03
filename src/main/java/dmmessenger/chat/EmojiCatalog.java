package dmmessenger.chat;

import java.util.List;

/** Small text-only emoji palette shared by the picker and server chat normalization. */
public final class EmojiCatalog {
    public record Entry(String alias, String glyph, String labelRu, String labelEn) { }

    // Single BMP symbols: no variation selectors, formatting codes, or resource pack required.
    private static final List<Entry> ENTRIES = List.of(
            new Entry(":smile:", "☺", "Улыбка", "Smile"),
            new Entry(":sad:", "☹", "Грусть", "Sad"),
            new Entry(":heart:", "♥", "Сердце", "Heart"),
            new Entry(":star:", "★", "Звезда", "Star"),
            new Entry(":sun:", "☀", "Солнце", "Sun"),
            new Entry(":cloud:", "☁", "Облако", "Cloud"),
            new Entry(":umbrella:", "☂", "Зонт", "Umbrella"),
            new Entry(":snow:", "❄", "Снежинка", "Snowflake"),
            new Entry(":lightning:", "⚡", "Молния", "Lightning"),
            new Entry(":note:", "♪", "Нота", "Note"),
            new Entry(":music:", "♫", "Музыка", "Music"),
            new Entry(":check:", "✓", "Готово", "Check"),
            new Entry(":cross:", "✗", "Крестик", "Cross"),
            new Entry(":coffee:", "☕", "Кофе", "Coffee"),
            new Entry(":mail:", "✉", "Письмо", "Mail"),
            new Entry(":warning:", "⚠", "Внимание", "Warning")
    );

    private EmojiCatalog() { }

    public static List<Entry> entries() {
        return ENTRIES;
    }

    /** Replaces exact, case-sensitive aliases; unknown aliases and literal Unicode stay intact. */
    public static String replaceAliases(String text) {
        if (text == null || text.indexOf(':') < 0) return text;
        StringBuilder result = null;
        int copiedThrough = 0;
        for (int offset = 0; offset < text.length(); offset++) {
            if (text.charAt(offset) != ':') continue;
            for (Entry entry : ENTRIES) {
                if (!text.startsWith(entry.alias(), offset)) continue;
                if (result == null) result = new StringBuilder(text.length());
                result.append(text, copiedThrough, offset).append(entry.glyph());
                offset += entry.alias().length() - 1;
                copiedThrough = offset + 1;
                break;
            }
        }
        return result == null ? text : result.append(text, copiedThrough, text.length()).toString();
    }
}
