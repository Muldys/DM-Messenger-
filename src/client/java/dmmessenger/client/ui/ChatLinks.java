package dmmessenger.client.ui;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;

/** Supplies vanilla link actions for plain HTTP(S) URLs without replacing existing actions. */
public final class ChatLinks {
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s<>\"\\p{Cntrl}]+", Pattern.UNICODE_CHARACTER_CLASS);
    private record Link(int start, int end, String url) { }
    private ChatLinks() { }

    public static Component linkify(Component original) {
        String plain = original.getString();
        List<Link> links = new ArrayList<>();
        var matcher = URL.matcher(plain);
        while (matcher.find()) {
            int end = matcher.end();
            int[] balance = new int[3];
            for (int i = matcher.start(); i < end; i++) {
                int opening = "([{".indexOf(plain.charAt(i));
                int closing = ")]}".indexOf(plain.charAt(i));
                if (opening >= 0) balance[opening]++;
                if (closing >= 0) balance[closing]--;
            }
            while (end > matcher.start()) {
                char last = plain.charAt(end - 1);
                int closing = ")]}".indexOf(last);
                if (closing >= 0 && balance[closing] < 0) { balance[closing]++; end--; }
                else if (".,!?;:".indexOf(last) >= 0) end--;
                else break;
            }
            String url = plain.substring(matcher.start(), end);
            try {
                URI uri = new URI(url);
                if (uri.getHost() != null && !uri.getHost().isBlank() && uri.getPort() <= 65535
                        && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
                    links.add(new Link(matcher.start(), end, url));
            } catch (java.net.URISyntaxException ignored) { }
        }
        return links.isEmpty() ? original : rewrite(original, Style.EMPTY, links, new int[]{0});
    }

    private static Component rewrite(Component original, Style parent, List<Link> links, int[] offset) {
        Style effective = original.getStyle().applyTo(parent);
        String literal = MutableComponent.create(original.getContents()).getString();
        int start = offset[0], end = start + literal.length();
        offset[0] = end;
        MutableComponent result = MutableComponent.create(original.getContents()).setStyle(original.getStyle());
        boolean changed = false;
        if (original.getContents() instanceof PlainTextContents && effective.getClickEvent() == null) {
            MutableComponent replacement = Component.empty().setStyle(original.getStyle());
            int cursor = start;
            for (Link link : links) {
                int left = Math.max(start, link.start), right = Math.min(end, link.end);
                if (left >= right) continue;
                changed = true;
                if (cursor < left) replacement.append(Component.literal(literal.substring(cursor - start, left - start)));
                Style action = Style.EMPTY.withClickEvent(new ClickEvent.OpenUrl(java.net.URI.create(link.url))).withUnderlined(true);
                if (effective.getInsertion() == null) action = action.withInsertion(link.url);
                replacement.append(Component.literal(literal.substring(left - start, right - start)).setStyle(action));
                cursor = right;
            }
            if (changed) {
                if (cursor < end) replacement.append(Component.literal(literal.substring(cursor - start)));
                result = replacement;
            }
        }
        for (Component child : original.getSiblings()) {
            Component rewritten = rewrite(child, effective, links, offset);
            if (rewritten != child) changed = true;
            result.append(rewritten);
        }
        return changed ? result : original;
    }
}
