package dmmessenger.security;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;

public final class InputRules {
    public static final int MAX_TEXT = 2000, MAX_TARGET = 64, MAX_ACTION = 32, MAX_PASSWORD = 128;
    private InputRules() { }
    public static PacketCodec<RegistryByteBuf, String> string(int max) {
        return PacketCodec.ofStatic((buf, text) -> buf.writeString(text, max), buf -> buf.readString(max));
    }
    public static boolean text(String text, int max, boolean emptyAllowed) {
        if (text == null || text.length() > max || (!emptyAllowed && text.isBlank())) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c) || c == '\u007f' || c == '\u2028' || c == '\u2029'
                    || (c >= '\u202a' && c <= '\u202e') || (c >= '\u2066' && c <= '\u2069')) return false;
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }
}
