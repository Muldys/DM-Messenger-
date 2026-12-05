package dmmessenger.client.ui;

import dmmessenger.client.mixin.TextFieldWidgetAccessor;
import dmmessenger.format.ChatFormatter;
import dmmessenger.groups.GroupAppearance;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;
import java.util.regex.Pattern;

import static dmmessenger.client.ui.ModText.tr;

/** Shared modal palette. It edits the captured selection without reopening its parent screen. */
public final class TextColorPicker {
    private static final int WIDTH = 272, HEIGHT = 222;
    private static final int[] PRESETS = {0xFFFFFF, 0xAAAAAA, 0x555555, 0x000000,
            0xFF5555, 0xFFAA00, 0xFFFF55, 0x55FF55, 0x55FFFF, 0x5555FF, 0xAA00AA, 0xFF55FF};
    private static final Pattern COLOR_CODES = Pattern.compile(
            "(?i)&#[0-9a-f]{6}|&[0-9a-fr]|</?gradient(?::#[0-9a-f]{6}:#[0-9a-f]{6})?>|</?color(?::(?:#[0-9a-f]{6}|[a-z_]+))?>|</?#[0-9a-f]{6}>"
                    + "|</?(?:black|dark_blue|dark_green|dark_aqua|dark_red|dark_purple|gold|gray|dark_gray|blue|green|aqua|red|light_purple|yellow|white)>");
    private TextFieldWidget target, first, last;
    private ChatInputText.Range editRange;
    private String original, fragment, hint, error = "";
    private int x, y, limit, activeColor;
    private boolean gradient, name;
    private Runnable onApplied;
    private int nameBaseColor;

    public boolean isOpen() { return target != null; }

    public void open(TextRenderer font, TextFieldWidget target, int limit, boolean name) {
        String text = target.getText();
        open(font, target, limit, name, name ? new ChatInputText.Range(0, text.length()) : ChatInputText.plainBody(text));
    }

    public void openChat(TextRenderer font, TextFieldWidget target, int limit, ChatInputText.Range body) {
        open(font, target, limit, false, body);
    }

    private void open(TextRenderer font, TextFieldWidget target, int limit, boolean name, ChatInputText.Range body) {
        this.onApplied = null;
        this.nameBaseColor = GroupAppearance.DEFAULT_COLOR;
        this.target = target;
        this.original = target.getText();
        int cursor = target.getCursor();
        int anchor = ((TextFieldWidgetAccessor) target).dmmessenger$getSelectionEnd();
        this.editRange = body == null ? null : body.withSelection(cursor, anchor);
        this.fragment = editRange == null ? "" : editRange.text(original);
        if (body == null) this.hint = tr("Нет доступного текста команды", "No command message to format");
        else if (editRange == null) this.hint = tr("Выделите текст сообщения", "Select part of the message");
        else if (cursor != anchor) this.hint = tr("Выделенный фрагмент", "Selected text");
        else if (body.start() > 0) this.hint = tr("Текст сообщения · HEX: #RRGGBB", "Message text · HEX: #RRGGBB");
        else this.hint = tr("Весь текст · HEX: #RRGGBB", "All text · HEX: #RRGGBB");
        this.limit = limit;
        this.name = name;
        this.error = "";
        this.activeColor = 0;
        first = new TextFieldWidget(font, 0, 0, 112, 18, Text.literal(tr("Первый цвет", "First color")));
        last = new TextFieldWidget(font, 0, 0, 112, 18, Text.literal(tr("Конечный цвет", "End color")));
        first.setMaxLength(7);
        last.setMaxLength(7);
        first.setDrawsBackground(false);
        last.setDrawsBackground(false);
        first.setText("#55FFFF");
        last.setText("#D200FF");
        var existing = Pattern.compile("^<gradient:(#[0-9A-Fa-f]{6}):(#[0-9A-Fa-f]{6})>.*</gradient>$", Pattern.DOTALL).matcher(fragment);
        gradient = existing.matches();
        if (gradient) {
            first.setText(existing.group(1));
            last.setText(existing.group(2));
        } else if (fragment.matches("(?s)^&#[0-9A-Fa-f]{6}.*")) {
            first.setText(fragment.substring(1, 8));
        }
        target.setFocused(false);
        first.setFocused(true);
    }

    public void openGroupAppearance(TextRenderer font, TextFieldWidget target, int limit,
                                    int baseColor, Runnable onApplied) {
        open(font, target, limit, true);
        this.onApplied = onApplied;
        this.nameBaseColor = baseColor;
        if (!gradient && !fragment.matches("(?s)^&#[0-9A-Fa-f]{6}.*")) {
            int[] color = {baseColor};
            GroupAppearance.renderName(fragment, baseColor).visit((style, part) -> {
                if (!part.isEmpty() && style.getColor() != null) {
                    color[0] = style.getColor().getRgb();
                    return java.util.Optional.of(true);
                }
                return java.util.Optional.empty();
            }, net.minecraft.text.Style.EMPTY);
            first.setText(GroupAppearance.colorHex(color[0]));
        }
    }

    public void close() {
        if (target != null) target.setFocused(true);
        target = null;
    }

    public void render(DrawContext ctx, TextRenderer font, int width, int height, int mouseX, int mouseY, float delta) {
        if (!isOpen()) return;
        x = (width - WIDTH) / 2;
        y = Math.max(0, (height - HEIGHT) / 2);
        var p = MessengerScreen.theme();
        ctx.getMatrices().push();
        ctx.getMatrices().translate(0, 0, 450);
        ctx.fill(0, 0, width, height, 0x80000000);
        ChatUiRenderer.drawDropShadow(ctx, x, y, WIDTH, HEIGHT, 5);
        ChatUiRenderer.fillRoundedRect(ctx, x, y, WIDTH, HEIGHT, 0xFF000000 | p.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, WIDTH, HEIGHT, p.divider());
        ctx.drawText(font, onApplied == null ? tr("Цвет текста", "Text color")
                : tr("Оформление группы", "Group appearance"), x + 12, y + 11, p.text(), p.shadowText());
        ChatUiRenderer.renderCloseButton(ctx, p, x + WIDTH - 28, y + 6, mouseX, mouseY, 0);
        button(ctx, font, 12, 31, 120, tr("Один цвет", "Single color"), !gradient, mouseX, mouseY);
        button(ctx, font, 140, 31, 120, tr("Градиент", "Gradient"), gradient, mouseX, mouseY);
        ctx.drawText(font, gradient ? tr("Первый цвет", "First color") : tr("Цвет HEX", "HEX color"), x + 12, y + 57, p.text(), p.shadowText());
        if (gradient) ctx.drawText(font, tr("Конечный цвет", "End color"), x + 148, y + 57, p.text(), p.shadowText());
        first.setX(x + 12);
        first.setY(y + 69);
        last.setX(x + 148);
        last.setY(y + 69);
        first.setEditableColor(p.text());
        last.setEditableColor(p.text());
        drawField(ctx, first);
        first.render(ctx, mouseX, mouseY, delta);
        if (gradient) {
            drawField(ctx, last);
            last.render(ctx, mouseX, mouseY, delta);
        }
        // A continuous hue/brightness palette; HEX remains available for precise colors.
        for (int dx = 0; dx < 248; dx += 4) {
            for (int dy = 0; dy < 24; dy += 4) {
                ctx.fill(x + 12 + dx, y + 97 + dy, x + 16 + dx, y + 101 + dy,
                        0xFF000000 | spectrum(dx, dy));
            }
        }
        for (int i = 0; i < PRESETS.length; i++) {
            int sx = x + 12 + i * 21;
            ctx.fill(sx, y + 127, sx + 17, y + 144, 0xFF000000 | PRESETS[i]);
            ctx.drawBorder(sx, y + 127, 17, 17, p.divider());
        }
        if (editRange != null) {
            String text = stripColors(fragment);
            if (text.isBlank()) text = tr("Пример текста ☺ ♥", "Sample text ☺ ♥");
            Integer start = rgb(first.getText()), end = rgb(last.getText());
            Text preview = Text.literal(text);
            if (start != null && (!gradient || end != null)) {
                String decorated = decorate(text, start, gradient ? end : null);
                preview = name ? GroupAppearance.renderName(decorated, nameBaseColor)
                        : ChatFormatter.parseLegacy(decorated, true, true, true, true);
            }
            ctx.drawText(font, ChatUiRenderer.clipText(font, preview, WIDTH - 24), x + 12, y + 152, p.text(), p.shadowText());
        }
        ctx.drawText(font, font.trimToWidth(error.isEmpty() ? hint : error, WIDTH - 24), x + 12, y + 172,
                error.isEmpty() ? p.muted() : 0xFFFF7777, p.shadowText());
        button(ctx, font, 12, 192, 120, tr("Убрать цвет", "Clear color"), false, mouseX, mouseY);
        button(ctx, font, 140, 192, 120, onApplied == null ? tr("Применить", "Apply")
                : tr("Сохранить", "Save"), false, mouseX, mouseY);
        ctx.getMatrices().pop();
    }

    public boolean mouseClicked(double mx, double my, int button) {
        if (!isOpen()) return false;
        if (button != 0) return true;
        if (ChatUiRenderer.closeButtonContains(x + WIDTH - 28, y + 6, mx, my)) { close(); return true; }
        if (hit(mx, my, 12, 31, 120, 18)) { gradient = false; activeColor = 0; focus(0); }
        else if (hit(mx, my, 140, 31, 120, 18)) { gradient = true; }
        else if (hit(mx, my, 12, 69, 112, 18)) { focus(0); first.mouseClicked(mx, my, button); }
        else if (gradient && hit(mx, my, 148, 69, 112, 18)) { focus(1); last.mouseClicked(mx, my, button); }
        else if (hit(mx, my, 12, 97, 248, 24)) setColor(spectrum((int) mx - x - 12, (int) my - y - 97));
        else if (hit(mx, my, 12, 127, 248, 17)) {
            int index = ((int) mx - x - 12) / 21;
            if (((int) mx - x - 12) % 21 < 17 && index < PRESETS.length) setColor(PRESETS[index]);
        } else if (hit(mx, my, 12, 192, 120, 18)) apply(true);
        else if (hit(mx, my, 140, 192, 120, 18)) apply(false);
        return true;
    }

    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button == 0 && hit(mx, my, 12, 97, 248, 24)) setColor(spectrum((int) mx - x - 12, (int) my - y - 97));
        return true;
    }

    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) close();
        else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) apply(false);
        else if (key == GLFW.GLFW_KEY_TAB) focus(gradient && activeColor == 0 ? 1 : 0);
        else (activeColor == 0 ? first : last).keyPressed(key, scan, modifiers);
        return true;
    }

    public boolean charTyped(char character, int modifiers) {
        (activeColor == 0 ? first : last).charTyped(character, modifiers);
        error = "";
        return true;
    }

    private void focus(int index) {
        activeColor = index;
        first.setFocused(index == 0);
        last.setFocused(index == 1);
    }

    private void drawField(DrawContext ctx, TextFieldWidget field) {
        var p = MessengerScreen.theme();
        ChatUiRenderer.fillRoundedRect(ctx, field.getX() - 3, field.getY() - 3, field.getWidth() + 6, 20,
                0xFF000000 | p.bgDark());
        ChatUiRenderer.drawRoundedBorder(ctx, field.getX() - 3, field.getY() - 3, field.getWidth() + 6, 20,
                field.isFocused() ? p.accent() : p.divider());
    }

    private void setColor(int color) {
        (activeColor == 0 ? first : last).setText(String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF));
        error = "";
    }

    private void apply(boolean clear) {
        if (editRange == null) {
            error = hint;
            return;
        }
        Integer start = rgb(first.getText()), end = rgb(last.getText());
        if (!clear && (start == null || (gradient && end == null))) {
            error = tr("Введите цвет #RRGGBB", "Enter a #RRGGBB color");
            return;
        }
        String plain = stripColors(fragment);
        String replacement = clear ? plain : decorate(plain, start, gradient ? end : null);
        if (original.length() - fragment.length() + replacement.length() > limit) {
            error = tr("Недостаточно места для оформления", "Not enough room for formatting");
            return;
        }
        if (onApplied != null && (GroupAppearance.plainName(replacement).isBlank()
                || GroupAppearance.visibleNameLength(replacement) > 16)) {
            error = tr("Название: от 1 до 16 символов", "Name: 1 to 16 characters");
            return;
        }
        if (!original.equals(target.getText())) { close(); return; }
        target.setSelectionStart(editRange.start());
        target.setSelectionEnd(editRange.end());
        target.write(replacement);
        if (!clear && plain.isEmpty()) target.setCursor(target.getCursor() - (gradient ? 11 : 2), false);
        Runnable save = onApplied;
        close();
        if (save != null) save.run();
    }

    static String decorate(String text, int start, Integer end) {
        return end == null ? String.format(Locale.ROOT, "&#%06X%s&r", start, text)
                : String.format(Locale.ROOT, "<gradient:#%06X:#%06X>%s</gradient>", start, end, text);
    }

    static String stripColors(String text) { return COLOR_CODES.matcher(text).replaceAll(""); }

    private static Integer rgb(String text) {
        return text.matches("#[0-9a-fA-F]{6}") ? Integer.parseInt(text.substring(1), 16) : null;
    }

    private static int spectrum(int dx, int dy) {
        return MathHelper.hsvToRgb(Math.clamp(dx / 247F, 0F, 0.999F), 0.85F,
                1F - Math.clamp(dy / 23F, 0F, 1F) * 0.75F);
    }

    private boolean hit(double mx, double my, int bx, int by, int w, int h) {
        return mx >= x + bx && mx < x + bx + w && my >= y + by && my < y + by + h;
    }

    private void button(DrawContext ctx, TextRenderer font, int bx, int by, int w, String label,
                        boolean selected, int mx, int my) {
        var p = MessengerScreen.theme();
        boolean hover = hit(mx, my, bx, by, w, 18);
        ChatUiRenderer.fillRoundedRect(ctx, x + bx, y + by, w, 18, 0xFF000000 | (hover ? p.dialogHover() : p.buttonIdle()));
        ChatUiRenderer.drawRoundedBorder(ctx, x + bx, y + by, w, 18, selected || hover ? p.accent() : p.divider());
        ctx.drawText(font, label, x + bx + (w - font.getWidth(label)) / 2, y + by + 5, p.text(), p.shadowText());
    }

    /** Pixel palette icon avoids dependence on an unavailable Unicode emoji font. */
    public static void renderButton(DrawContext ctx, int x, int y, int w, int h, int mx, int my) {
        var p = MessengerScreen.theme();
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        ChatUiRenderer.fillRoundedRect(ctx, x, y, w, h,
                MessengerScreen.background(hover ? p.dialogHover() : p.buttonIdle(),
                        dmmessenger.client.audio.VoiceAudioEngine.get().messengerBackgroundTransparency()));
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, h, hover ? p.accent() : p.divider());
        int cx = x + w / 2 - 5, cy = y + h / 2 - 5;
        ChatUiRenderer.fillRoundedRect(ctx, cx, cy, 10, 10, p.text());
        ctx.fill(cx + 2, cy + 2, cx + 4, cy + 4, 0xFFFF5555);
        ctx.fill(cx + 6, cy + 2, cx + 8, cy + 4, 0xFF55FF55);
        ctx.fill(cx + 2, cy + 6, cx + 4, cy + 8, 0xFF5555FF);
        ctx.fill(cx + 6, cy + 6, cx + 10, cy + 10, p.buttonIdle());
    }
}
