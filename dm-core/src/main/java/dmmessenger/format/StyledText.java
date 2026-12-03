package dmmessenger.format;

import java.util.List;
import java.util.function.BiConsumer;

/** A literal or a group of text nodes with inherited styling. */
public record StyledText(String literal, TextStyle style, List<StyledText> children) {
    public StyledText {
        children = List.copyOf(children);
    }

    static StyledText literal(String literal, TextStyle style) {
        return new StyledText(literal, style, List.of());
    }

    static StyledText group(TextStyle style, List<StyledText> children) {
        return new StyledText("", style, children);
    }

    public String plainText() {
        StringBuilder plain = new StringBuilder();
        appendPlain(plain);
        return plain.toString();
    }

    private void appendPlain(StringBuilder plain) {
        plain.append(literal);
        children.forEach(child -> child.appendPlain(plain));
    }

    public void visit(BiConsumer<TextStyle, String> consumer) {
        visit(consumer, TextStyle.EMPTY);
    }

    private void visit(BiConsumer<TextStyle, String> consumer, TextStyle parent) {
        TextStyle effectiveStyle = style.inherit(parent);
        if (!literal.isEmpty()) {
            consumer.accept(effectiveStyle, literal);
        }
        children.forEach(child -> child.visit(consumer, effectiveStyle));
    }
}
