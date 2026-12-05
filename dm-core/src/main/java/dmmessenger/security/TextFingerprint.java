package dmmessenger.security;

import dmmessenger.chat.EmojiCatalog;
import dmmessenger.format.TextFormatter;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Locale;

/** Fixed-size fingerprint of the player-visible text. */
record TextFingerprint(long first, long second) {
    static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }

    static TextFingerprint of(String message, MessageDigest digest) {
        String visible = TextFormatter.parseLegacy(EmojiCatalog.replaceAliases(message), true, true, true, true)
                .plainText();
        String folded = Normalizer.normalize(visible, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder normalized = new StringBuilder(folded.length());
        boolean pendingSpace = false;
        for (int i = 0; i < folded.length();) {
            int codePoint = folded.codePointAt(i);
            i += Character.charCount(codePoint);
            // Ignore emoji presentation selectors and invisible separators.
            if (codePoint == '\uFE0E' || codePoint == '\uFE0F' || codePoint == '\u200B'
                    || codePoint == '\u2060' || codePoint == '\uFEFF' || codePoint == '\u00AD') continue;
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                pendingSpace = !normalized.isEmpty();
                continue;
            }
            if (pendingSpace) {
                normalized.append(' ');
                pendingSpace = false;
            }
            normalized.appendCodePoint(codePoint == '\u03C2' ? '\u03C3' : codePoint);
        }
        ByteBuffer hash = ByteBuffer.wrap(digest.digest(normalized.toString().getBytes(StandardCharsets.UTF_8)));
        return new TextFingerprint(hash.getLong(), hash.getLong());
    }
}
