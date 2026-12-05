package dmmessenger.client.ui;

import dmmessenger.format.ChatFormatter;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

import java.util.List;

import static dmmessenger.client.ui.ModText.tr;

/** Displays the resulting message while its source markup remains editable in the input. */
public final class InputPreview {
    private InputPreview() {}

    public static Text formatted(String raw) {
        return raw == null ? null : formatted(raw, ChatInputText.plainBody(raw));
    }

    public static Text formatted(String raw, ChatInputText.Range message) {
        if (message == null) return null;
        String body = message.text(raw);
        if (body.isBlank()) return null;
        Text parsed = ChatFormatter.parseLegacy(body, true, true, true, true);
        return parsed.getString().equals(body) ? null : parsed;
    }

    public static int height(TextRenderer font, Text preview, int width) {
        return preview == null ? 0 : 16 + Math.min(2, font.wrapLines(preview, Math.max(12, width - 12)).size()) * 10;
    }

    public static void render(DrawContext ctx, TextRenderer font, Text preview, int x, int y, int width) {
        if (preview == null || width < 24) return;
        var p = MessengerScreen.theme();
        int height = height(font, preview, width);
        List<OrderedText> lines = font.wrapLines(preview, width - 12);
        ctx.getMatrices().push();
        ctx.getMatrices().translate(0, 0, 220);
        ChatUiRenderer.fillRoundedRect(ctx, x, y, width, height, 0xFF000000 | p.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, height, p.divider());
        ctx.drawText(font, tr("Предпросмотр", "Preview"), x + 6, y + 4, p.muted(), p.shadowText());
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            ctx.drawText(font, lines.get(i), x + 6, y + 15 + i * 10, p.text(), p.shadowText());
        }
        ctx.getMatrices().pop();
    }
}
