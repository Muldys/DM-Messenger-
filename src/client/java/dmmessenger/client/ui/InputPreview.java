package dmmessenger.client.ui;

import dmmessenger.format.ChatFormatter;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import static dmmessenger.client.ui.ModText.tr;

import dmmessenger.client.ui.MessengerScreen.ThemePalette;

/** Displays the resulting message while its source markup remains editable in the input. */
public final class InputPreview {
    private InputPreview() {}

    public static Component formatted(String raw) {
        return raw == null ? null : formatted(raw, ChatInputText.plainBody(raw));
    }

    public static Component formatted(String raw, ChatInputText.Range message) {
        if (message == null) return null;
        String body = message.text(raw);
        if (body.isBlank()) return null;
        Component parsed = ChatFormatter.parseLegacy(body, true, true, true, true);
        return parsed.getString().equals(body) ? null : parsed;
    }

    public static int height(Font font, Component preview, int width) {
        return preview == null ? 0 : 16 + Math.min(2, font.split(preview, Math.max(12, width - 12)).size()) * 10;
    }

    public static void render(GuiGraphics ctx, Font font, Component preview, int x, int y, int width) {
        if (preview == null || width < 24) return;
        var p = MessengerScreen.theme();
        int height = height(font, preview, width);
        List<FormattedCharSequence> lines = font.split(preview, width - 12);
        ctx.pose().pushPose();
        ctx.pose().translate(0, 0, 100);
        ChatUiRenderer.fillRoundedRect(ctx, x, y, width, height, 0xFF000000 | p.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, height, p.divider());
        ctx.drawString(font, tr("Предпросмотр", "Preview"), x + 6, y + 4, p.muted(), p.shadowText());
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            ctx.drawString(font, lines.get(i), x + 6, y + 15 + i * 10, p.text(), p.shadowText());
        }
        ctx.pose().popPose();
    }
}
