package dmmessenger.client.ui;

import static dmmessenger.client.ui.ModText.tr;

import dmmessenger.chat.EmojiCatalog;
import dmmessenger.chat.EmojiCatalog.Entry;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Shared picker: uses the same font glyphs as messages and text fields. */
final class EmojiPicker {
    private int x, y, columns;

    void render(GuiGraphics ctx, Font font, MessengerScreen.ThemePalette palette,
                int x, int y, int columns, int mouseX, int mouseY) {
        this.x = x;
        this.y = y;
        this.columns = columns;
        int width = width(columns);
        int height = height(columns);
        ctx.pose().pushPose();
        ctx.pose().translate(0, 0, 100);
        ChatUiRenderer.drawDropShadow(ctx, x, y, width, height, 4);
        ChatUiRenderer.fillRoundedRect(ctx, x, y, width, height, 0xFF000000 | palette.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, height, palette.divider());
        ctx.drawString(font, tr("Эмоджи", "Emoji"), x + 7, y + 5, palette.text(), palette.shadowText());
        String hint = tr("Выберите символ", "Choose a symbol");
        String hoveredGlyph = glyphAt(mouseX, mouseY);
        for (int i = 0; i < EmojiCatalog.entries().size(); i++) {
            var emoji = EmojiCatalog.entries().get(i);
            int bx = x + 6 + (i % columns) * 24;
            int by = y + 17 + (i / columns) * 24;
            boolean hovered = emoji.glyph().equals(hoveredGlyph);
            ChatUiRenderer.fillRoundedRect(ctx, bx, by, 22, 22, hovered ? palette.dialogHover() : palette.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, bx, by, 22, 22, hovered ? palette.accent() : palette.divider());
            ctx.drawString(font, emoji.glyph(), bx + 11 - font.width(emoji.glyph()) / 2,
                    by + 7, palette.text(), palette.shadowText());
            if (hovered) hint = emoji.alias() + " " + tr(emoji.labelRu(), emoji.labelEn());
        }
        ctx.drawString(font, font.plainSubstrByWidth(hint, width - 12), x + 6, y + height - 11,
                palette.muted(), palette.shadowText());
        ctx.pose().popPose();
    }

    String glyphAt(double mouseX, double mouseY) {
        if (columns <= 0) return null;
        double dx = mouseX - x - 6, dy = mouseY - y - 17;
        if (dx < 0 || dy < 0 || dx >= columns * 24 || dx % 24 >= 22 || dy % 24 >= 22) return null;
        int index = (int) (dy / 24) * columns + (int) (dx / 24);
        return index < EmojiCatalog.entries().size() ? EmojiCatalog.entries().get(index).glyph() : null;
    }

    static int width(int columns) { return columns * 24 + 12; }
    static int height(int columns) { return (EmojiCatalog.entries().size() + columns - 1) / columns * 24 + 32; }
}
