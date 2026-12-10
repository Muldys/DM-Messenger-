package dmmessenger.format;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Styling shared by the Paper and Fabric notice renderers. */
public final class NoticeText {
    public static final String PREFIX = "[DM]";
    public static final int PREFIX_COLOR = 0xFFAA00;
    private static final String OLD_REPORT_PREFIX = "[SoT]";
    private static final Pattern SECTION_CODE = Pattern.compile("§(?=[0-9a-fk-or])", Pattern.CASE_INSENSITIVE);

    private NoticeText() {}

    public static StyledText parse(String input) {
        return parse(input, false);
    }

    public static StyledText parseReportNotification(String input) {
        return parse(input, true);
    }

    private static StyledText parse(String input, boolean reportNotification) {
        String legacy = input == null ? null : SECTION_CODE.matcher(input).replaceAll("&");
        StyledText parsed = TextFormatter.parseLegacy(legacy, true, true, true, true);
        String plain = parsed.plainText();
        boolean oldReportPrefix = reportNotification && plain.startsWith(OLD_REPORT_PREFIX);
        if (!plain.startsWith(PREFIX) && !oldReportPrefix) return parsed;

        List<StyledText> parts = new ArrayList<>();
        int[] prefixRemaining = {oldReportPrefix ? OLD_REPORT_PREFIX.length() : PREFIX.length()};
        parsed.visit((style, part) -> {
            int prefixLength = Math.min(prefixRemaining[0], part.length());
            if (prefixLength > 0) {
                if (!oldReportPrefix) {
                    parts.add(StyledText.literal(part.substring(0, prefixLength), style.withColor(PREFIX_COLOR)));
                } else if (parts.isEmpty()) {
                    parts.add(StyledText.literal(PREFIX, style.withColor(PREFIX_COLOR)));
                }
                prefixRemaining[0] -= prefixLength;
            }
            if (prefixLength < part.length()) {
                parts.add(StyledText.literal(part.substring(prefixLength), style));
            }
        });
        return StyledText.group(TextStyle.EMPTY, parts);
    }
}
