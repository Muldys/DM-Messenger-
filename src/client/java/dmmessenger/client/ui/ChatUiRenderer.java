package dmmessenger.client.ui;

import static dmmessenger.client.ui.ModText.tr;

import dmmessenger.DMMessenger;
import dmmessenger.client.ClientTabStore;
import dmmessenger.network.TabsSyncPayload;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

/**
 * Renders Cristalix-inspired chat tabs, notification badges, and player context menus.
 */
public final class ChatUiRenderer {
    public static final int CLOSE_BUTTON_SIZE = 18;

    public static boolean closeButtonContains(int x, int y, double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + CLOSE_BUTTON_SIZE
                && mouseY >= y && mouseY < y + CLOSE_BUTTON_SIZE;
    }

    public static void renderCloseButton(GuiGraphics ctx, MessengerScreen.ThemePalette palette,
            int x, int y, int mouseX, int mouseY, int transparency) {
        boolean hovered = closeButtonContains(x, y, mouseX, mouseY);
        int hoverColor = 0xFFB34E59;
        int fill = MessengerScreen.background(hovered ? hoverColor : palette.buttonIdle(), transparency);
        fillRoundedRect(ctx, x, y, CLOSE_BUTTON_SIZE, CLOSE_BUTTON_SIZE, fill);
        drawRoundedBorder(ctx, x, y, CLOSE_BUTTON_SIZE, CLOSE_BUTTON_SIZE, hovered ? hoverColor : palette.divider());
        int color = hovered ? 0xFFFFFFFF : palette.text();
        for (int i = 0; i < 8; i++) {
            ctx.fill(x + 5 + i, y + 5 + i, x + 6 + i, y + 6 + i, color);
            ctx.fill(x + 12 - i, y + 5 + i, x + 13 - i, y + 6 + i, color);
        }
    }

    public static net.minecraft.network.chat.Component clipText(Font renderer, net.minecraft.network.chat.Component text, int width) {
        if (renderer.width(text) <= width) return text;
        int suffixWidth = renderer.width("...");
        if (width <= suffixWidth) return net.minecraft.network.chat.Component.empty();
        var result = net.minecraft.network.chat.Component.empty();
        renderer.substrByWidth(text, width - suffixWidth).visit((style, fragment) -> {
            result.append(net.minecraft.network.chat.Component.literal(fragment).setStyle(style));
            return java.util.Optional.empty();
        }, net.minecraft.network.chat.Style.EMPTY);
        return result.append("...");
    }

    public static final int TAB_HEIGHT = 17;
    public static final int TAB_GAP = 6;
    public static final int TAB_PADDING_X = 10;
    public static final int TAB_BASE_X = 4;
    private static final ResourceLocation MESSENGER_ICON =
            new ResourceLocation(DMMessenger.MOD_ID, "icon.png");

    public static final int MENU_WIDTH = 144;
    public static final int MENU_HEADER_HEIGHT = 20;
    public static final int MENU_ROW_HEIGHT = 18;
    public static final int MENU_ROW_GAP = 3;
    public static final int MENU_PADDING = 5;

    public enum IconKind {
        MSG, MESSENGER, IGNORE, MUTE, KICK, BAN, TWITCH, YOUTUBE
    }

    public record MenuOption(String label, String command, int textColor, int accentColor, IconKind icon) {
    }

    public record TabRect(TabsSyncPayload.TabEntry tab, int x, int y, int width, int height, String badge) {
        public boolean contains(double mx, double my) {
            return mx >= x && mx <= x + width && my >= y && my <= y + height;
        }
    }

    public record MenuLayout(
            int x, int y, int width, int height,
            int closeX, int closeY, int closeSize,
            List<MenuOption> options
    ) {
        public boolean contains(double mx, double my) {
            return mx >= x && mx <= x + width && my >= y && my <= y + height;
        }

        public boolean closeContains(double mx, double my) {
            return mx >= closeX && mx <= closeX + closeSize && my >= closeY && my <= closeY + closeSize;
        }

        public int rowTop(int index) {
            return y + MENU_HEADER_HEIGHT + MENU_PADDING + index * (MENU_ROW_HEIGHT + MENU_ROW_GAP);
        }

        public MenuOption optionAt(double mx, double my) {
            if (mx < x + MENU_PADDING || mx > x + width - MENU_PADDING) return null;
            for (int i = 0; i < options.size(); i++) {
                int top = rowTop(i);
                if (my >= top && my <= top + MENU_ROW_HEIGHT) {
                    return options.get(i);
                }
            }
            return null;
        }
    }

    private ChatUiRenderer() {
    }

    public static void renderHangupIcon(GuiGraphics ctx, int x, int y, int color) {
        // A horizontal handset with downward earpieces, independent of the selected font.
        ctx.fill(x + 4, y, x + 11, y + 2, color);
        ctx.fill(x + 2, y + 1, x + 13, y + 3, color);
        ctx.fill(x + 1, y + 2, x + 5, y + 5, color);
        ctx.fill(x + 10, y + 2, x + 14, y + 5, color);
        ctx.fill(x, y + 3, x + 4, y + 6, color);
        ctx.fill(x + 11, y + 3, x + 15, y + 6, color);
        ctx.fill(x + 1, y + 6, x + 4, y + 7, color);
        ctx.fill(x + 11, y + 6, x + 14, y + 7, color);
    }

    public static int tabsTopY(int screenHeight) {
        return screenHeight - 34;
    }

    public record TabBarLayout(
            List<TabRect> tabs,
            int viewportX,
            int viewportWidth,
            int totalTabsWidth,
            int maxScroll,
            int clampedScroll,
            boolean showScrollButtons,
            int leftArrowX,
            int rightArrowX,
            int arrowY,
            int arrowSize,
            int groupsBtnX,
            int groupsBtnY,
            int groupsBtnW,
            int groupsBtnH,
            int messengerBtnX,
            int messengerBtnY,
            int messengerBtnSize
    ) {
        public boolean groupsButtonContains(double mx, double my) {
            return mx >= groupsBtnX && mx <= groupsBtnX + groupsBtnW && my >= groupsBtnY && my <= groupsBtnY + groupsBtnH;
        }

        public boolean messengerButtonContains(double mx, double my) {
            return mx >= messengerBtnX && mx <= messengerBtnX + messengerBtnSize
                    && my >= messengerBtnY && my <= messengerBtnY + messengerBtnSize;
        }

        public boolean leftArrowContains(double mx, double my) {
            return showScrollButtons && mx >= leftArrowX && mx <= leftArrowX + arrowSize
                    && my >= arrowY && my <= arrowY + arrowSize;
        }

        public boolean rightArrowContains(double mx, double my) {
            return showScrollButtons && mx >= rightArrowX && mx <= rightArrowX + arrowSize
                    && my >= arrowY && my <= arrowY + arrowSize;
        }

        public boolean tabsAreaContains(double mx, double my) {
            return mx >= viewportX && mx <= viewportX + viewportWidth
                    && my >= arrowY - 2 && my <= arrowY + TAB_HEIGHT + 2;
        }
    }

    public static TabBarLayout computeTabBarLayout(
            Font textRenderer, List<TabsSyncPayload.TabEntry> tabs,
            int screenWidth, int screenHeight, int scrollOffset) {
        int y = tabsTopY(screenHeight);
        String groupsLabel = tr("Группы", "Groups");
        int groupsBtnW = dmmessenger.client.ClientFallbackMessenger.active() ? 0 : TAB_PADDING_X * 2 + textRenderer.width(groupsLabel);
        int groupsBtnH = TAB_HEIGHT;

        int totalTabsWidth = 0;
        for (int i = 0; i < tabs.size(); i++) {
            TabsSyncPayload.TabEntry tab = tabs.get(i);
            totalTabsWidth += TAB_PADDING_X * 2 + textRenderer.width(ModText.tabText(tab));
            if (i + 1 < tabs.size()) totalTabsWidth += TAB_GAP;
        }

        int messengerBtnSize = 20;
        int messengerBtnX = screenWidth - messengerBtnSize - 4;
        int messengerBtnY = y - 2;

        int maxAvailable = Math.max(80, messengerBtnX - TAB_BASE_X - groupsBtnW - 18);
        boolean overflow = totalTabsWidth > maxAvailable;
        int arrowSize = TAB_HEIGHT;
        int viewportX = overflow ? TAB_BASE_X + arrowSize + 4 : TAB_BASE_X;
        int viewportWidth = overflow ? Math.max(40, maxAvailable - (arrowSize + 4) * 2) : totalTabsWidth;
        int maxScroll = overflow ? Math.max(0, totalTabsWidth - viewportWidth) : 0;
        int clampedScroll = Math.max(0, Math.min(scrollOffset, maxScroll));

        List<TabRect> rects = new ArrayList<>(tabs.size());
        int x = viewportX - clampedScroll;
        for (TabsSyncPayload.TabEntry tab : tabs) {
            int labelWidth = textRenderer.width(ModText.tabText(tab));
            int unread = tab.unreadCounter() ? ClientTabStore.get().unreadCount(tab.id()) : 0;
            String badge = unread > 0 ? (unread > 99 ? "99+" : Integer.toString(unread)) : null;
            int tabWidth = TAB_PADDING_X * 2 + labelWidth;
            rects.add(new TabRect(tab, x, y, tabWidth, TAB_HEIGHT, badge));
            x += tabWidth + TAB_GAP;
        }

        int leftArrowX = TAB_BASE_X;
        int rightArrowX = viewportX + viewportWidth + 4;
        int groupsBtnX = overflow ? rightArrowX + arrowSize + 6 : viewportX + viewportWidth + TAB_GAP;
        groupsBtnX = Math.min(groupsBtnX, messengerBtnX - groupsBtnW - 6);

        return new TabBarLayout(
                rects, viewportX, viewportWidth, totalTabsWidth, maxScroll, clampedScroll,
                overflow, leftArrowX, rightArrowX, y, arrowSize,
                groupsBtnX, y, groupsBtnW, groupsBtnH,
                messengerBtnX, messengerBtnY, messengerBtnSize);
    }

    public static void renderTabBar(
            GuiGraphics ctx, Font textRenderer,
            TabBarLayout layout, String activeId, int mouseX, int mouseY) {
        if (layout.showScrollButtons()) {
            renderScrollButton(ctx, textRenderer, layout.leftArrowX(), layout.arrowY(), layout.arrowSize(),
                    "<", layout.clampedScroll() > 0, layout.leftArrowContains(mouseX, mouseY));
            renderScrollButton(ctx, textRenderer, layout.rightArrowX(), layout.arrowY(), layout.arrowSize(),
                    ">", layout.clampedScroll() < layout.maxScroll(), layout.rightArrowContains(mouseX, mouseY));
        }

        int scissorTop = layout.arrowY() - 8;
        int scissorBottom = layout.arrowY() + TAB_HEIGHT + 4;
        ctx.enableScissor(layout.viewportX() - 2, scissorTop,
                layout.viewportX() + layout.viewportWidth() + 6, scissorBottom);

        for (TabRect rect : layout.tabs()) {
            boolean active = rect.tab().id().equals(activeId);
            boolean hovered = layout.tabsAreaContains(mouseX, mouseY) && rect.contains(mouseX, mouseY);
            drawDropShadow(ctx, rect.x(), rect.y(), rect.width(), rect.height(), 3);

            if (active) {
                int top = hovered ? 0xF25288F0 : 0xDC24262D;
                int bottom = hovered ? 0xF2386AD0 : 0xDC1B1D23;
                fillRoundedGradient(ctx, rect.x(), rect.y(), rect.width(), rect.height(), top, bottom);
                ctx.fill(rect.x() + 2, rect.y() + 1, rect.x() + rect.width() - 2, rect.y() + 2, 0x45FFFFFF);
                drawRoundedBorder(ctx, rect.x(), rect.y(), rect.width(), rect.height(), 0xFF6B9EFF);
            } else {
                int top = hovered ? 0xE631343D : 0xDC24262D;
                int bottom = hovered ? 0xE625272F : 0xDC1B1D23;
                fillRoundedGradient(ctx, rect.x(), rect.y(), rect.width(), rect.height(), top, bottom);
                ctx.fill(rect.x() + 2, rect.y() + 1, rect.x() + rect.width() - 2, rect.y() + 2, 0x16FFFFFF);
                drawRoundedBorder(ctx, rect.x(), rect.y(), rect.width(), rect.height(), hovered ? 0xFF565B6B : 0xFF3A3D47);
            }

            int textX = rect.x() + TAB_PADDING_X;
            int textY = rect.y() + (rect.height() - textRenderer.lineHeight) / 2 + 1;
            int textColor = active ? 0xFFFFFFFF : (hovered ? 0xFFF2F4F8 : 0xFFC5C9D3);
            ctx.drawString(textRenderer, ModText.tabText(rect.tab()), textX, textY, textColor);
        }

        ctx.pose().pushPose();
        ctx.pose().translate(0, 0, 100);
        for (TabRect rect : layout.tabs()) {
            if (rect.badge() == null) continue;
            int badgeTextW = textRenderer.width(rect.badge());
            int radius = Math.max(5, badgeTextW / 2 + 3);
            int cx = rect.x() + rect.width() - 2;
            int cy = rect.y() + 1;
            drawCircle(ctx, cx, cy, radius + 1, 0xE816171C);
            drawCircle(ctx, cx, cy, radius, 0xFFE53935);
            ctx.fill(cx - radius + 2, cy - radius + 1, cx + radius - 1, cy - radius + 2, 0x35FFFFFF);
            ctx.drawString(textRenderer, rect.badge(), cx - badgeTextW / 2 + 1, cy - textRenderer.lineHeight / 2 + 1, 0xFFFFFFFF, false);
        }
        ctx.pose().popPose();
        ctx.disableScissor();

        if (!dmmessenger.client.ClientFallbackMessenger.active()) {
            // Groups button right next to tabs.
            boolean grpHovered = layout.groupsButtonContains(mouseX, mouseY);
            int gx = layout.groupsBtnX();
            int gy = layout.groupsBtnY();
            int gw = layout.groupsBtnW();
            int gh = layout.groupsBtnH();
            drawDropShadow(ctx, gx, gy, gw, gh, 3);
            fillRoundedGradient(ctx, gx, gy, gw, gh,
                    grpHovered ? 0xEE3B4152 : 0xDD272B36,
                    grpHovered ? 0xEE2B303D : 0xDD1E2029);
            ctx.fill(gx + 2, gy + 1, gx + gw - 2, gy + 2, 0x22FFFFFF);
            drawRoundedBorder(ctx, gx, gy, gw, gh, grpHovered ? 0xFF6B9EFF : 0xFF454B5C);
            int gty = gy + (gh - textRenderer.lineHeight) / 2 + 1;
            ctx.drawString(textRenderer, tr("Группы", "Groups"), gx + TAB_PADDING_X, gty, grpHovered ? 0xFFFFFFFF : 0xFFD8DEE9);
        }

        // Messenger icon button at the far right above the chat bar.
        boolean msgHovered = layout.messengerButtonContains(mouseX, mouseY);
        int mx = layout.messengerBtnX();
        int my = layout.messengerBtnY();
        int ms = layout.messengerBtnSize();
        drawDropShadow(ctx, mx, my, ms, ms, 3);
        fillRoundedGradient(ctx, mx, my, ms, ms,
                msgHovered ? 0xEE35455C : 0xDD222630,
                msgHovered ? 0xEE253244 : 0xDD181B22);
        drawRoundedBorder(ctx, mx, my, ms, ms, msgHovered ? 0xFF6B9EFF : 0xFF3E4454);
        ctx.blit(MESSENGER_ICON, mx + 2, my + 2, 16, 16, 0.0F, 0.0F, 64, 64, 64, 64);
    }

    private static void renderScrollButton(
            GuiGraphics ctx, Font textRenderer,
            int x, int y, int size, String label, boolean enabled, boolean hovered) {
        int top = !enabled ? 0x881A1B20 : (hovered ? 0xE6363A46 : 0xDC24262D);
        int bot = !enabled ? 0x8815161A : (hovered ? 0xE6282B34 : 0xDC1B1D23);
        fillRoundedGradient(ctx, x, y, size, size, top, bot);
        drawRoundedBorder(ctx, x, y, size, size, !enabled ? 0x6630333B : (hovered ? 0xFF6B9EFF : 0xFF3A3D47));
        int tx = x + (size - textRenderer.width(label)) / 2;
        int ty = y + (size - textRenderer.lineHeight) / 2 + 1;
        ctx.drawString(textRenderer, label, tx, ty, enabled ? 0xFFFFFFFF : 0xFF606573);
    }

    public static List<MenuOption> buildContextOptions(String targetPlayer) {
        List<MenuOption> options = new ArrayList<>();
        if (dmmessenger.client.ClientFallbackMessenger.active()) {
            options.add(new MenuOption(tr("Открыть диалог", "Open dialog"), "__open_messenger:" + targetPlayer,
                    0xFFEAF3FF, 0xFF5288C1, IconKind.MESSENGER));
            return options;
        }
        options.add(new MenuOption(tr("Написать в ЛС", "Send PM"), "/msg " + targetPlayer + " ", 0xFFF0F2F7, 0xFF5FA3FF, IconKind.MSG));
        options.add(new MenuOption(tr("Открыть диалог", "Open dialog"), "__open_messenger:" + targetPlayer, 0xFFEAF3FF, 0xFF5288C1, IconKind.MESSENGER));
        if (dmmessenger.client.ClientCreatorStore.channel(targetPlayer, false) != null)
            options.add(new MenuOption("Twitch", "__creator_twitch:" + targetPlayer, 0xFFE6D7FF, 0xFF9146FF, IconKind.TWITCH));
        if (dmmessenger.client.ClientCreatorStore.channel(targetPlayer, true) != null)
            options.add(new MenuOption("YouTube", "__creator_youtube:" + targetPlayer, 0xFFFFDDDD, 0xFFFF3B30, IconKind.YOUTUBE));
        options.add(new MenuOption(tr("Игнорировать", "Ignore"), "/ignore " + targetPlayer, 0xFFE4E7EE, 0xFF9BA3B5, IconKind.IGNORE));
        boolean isStaff = ClientTabStore.get().tabs().stream().anyMatch(t -> "admin".equals(t.id()));
        if (isStaff) {
            options.add(new MenuOption(tr("Замутить", "Mute"), "/mute " + targetPlayer + " ", 0xFFF2C964, 0xFFE6B84C, IconKind.MUTE));
            options.add(new MenuOption(tr("Кикнуть", "Kick"), "/kick " + targetPlayer + " ", 0xFFF29C5E, 0xFFE68A4C, IconKind.KICK));
            options.add(new MenuOption(tr("Забанить", "Ban"), "/ban " + targetPlayer + " ", 0xFFF06C6C, 0xFFE65C5C, IconKind.BAN));
        }
        return options;
    }

    public static MenuLayout computeMenuLayout(String targetPlayer, int rawX, int rawY, int screenW, int screenH) {
        List<MenuOption> options = buildContextOptions(targetPlayer);
        int bodyHeight = options.size() * MENU_ROW_HEIGHT + Math.max(0, options.size() - 1) * MENU_ROW_GAP;
        int totalHeight = MENU_HEADER_HEIGHT + MENU_PADDING * 2 + bodyHeight;
        int mx = Math.max(4, Math.min(rawX + 4, screenW - MENU_WIDTH - 4));
        int my = Math.max(4, Math.min(rawY - totalHeight / 2, screenH - totalHeight - 38));
        int closeSize = 12;
        int closeX = mx + MENU_WIDTH - closeSize - 5;
        int closeY = my + 4;
        return new MenuLayout(mx, my, MENU_WIDTH, totalHeight, closeX, closeY, closeSize, options);
    }

    public static void renderContextMenu(
            GuiGraphics ctx, Font textRenderer,
            String targetPlayer, Integer nameColorRgb, MenuLayout layout, int mouseX, int mouseY) {
        ctx.pose().pushPose();
        ctx.pose().translate(0, 0, 100);

        int x = layout.x();
        int y = layout.y();
        int w = layout.width();
        int h = layout.height();

        drawDropShadow(ctx, x, y, w, h, 4);
        fillRoundedGradient(ctx, x, y, w, h, 0xF51D1F25, 0xF516171C);
        ctx.fill(x + 2, y + 1, x + w - 2, y + 2, 0x1AFFFFFF);
        drawRoundedBorder(ctx, x, y, w, h, 0xFF393C47);

        // Header: status dot + player name + close button.
        int dotColor = nameColorRgb != null ? (0xFF000000 | nameColorRgb) : 0xFF55E67A;
        drawCircle(ctx, x + 10, y + 10, 2, dotColor);
        int nameColor = nameColorRgb != null ? (0xFF000000 | nameColorRgb) : 0xFFFFFFFF;
        ctx.drawString(textRenderer, targetPlayer, x + 17, y + 6, nameColor);

        boolean closeHovered = layout.closeContains(mouseX, mouseY);
        if (closeHovered) {
            fillRoundedRect(ctx, layout.closeX(), layout.closeY(), layout.closeSize(), layout.closeSize(), 0x80E55B5B);
        }
        ctx.drawString(textRenderer, "×", layout.closeX() + 3, layout.closeY() + 2,
                closeHovered ? 0xFFFFFFFF : 0xFF8C92A3, false);

        // Divider line.
        ctx.fill(x + 6, y + MENU_HEADER_HEIGHT, x + w - 6, y + MENU_HEADER_HEIGHT + 1, 0xFF2D3039);

        // Action rows.
        List<MenuOption> options = layout.options();
        for (int i = 0; i < options.size(); i++) {
            MenuOption opt = options.get(i);
            int rx = x + MENU_PADDING;
            int ry = layout.rowTop(i);
            int rw = w - MENU_PADDING * 2;
            int rh = MENU_ROW_HEIGHT;
            boolean hovered = mouseX >= rx && mouseX <= rx + rw && mouseY >= ry && mouseY <= ry + rh;

            int rowBgTop = hovered ? 0xEE313540 : 0xCC24262D;
            int rowBgBot = hovered ? 0xEE282B35 : 0xCC1F2127;
            fillRoundedGradient(ctx, rx, ry, rw, rh, rowBgTop, rowBgBot);
            drawRoundedBorder(ctx, rx, ry, rw, rh, hovered ? withAlpha(opt.accentColor(), 0xAA) : 0xFF2F323C);

            if (hovered) {
                ctx.fill(rx + 1, ry + 3, rx + 3, ry + rh - 3, opt.accentColor());
            }

            drawIcon(ctx, rx + 8, ry + 5, opt.icon(), opt.accentColor());
            ctx.drawString(textRenderer, opt.label(), rx + 21, ry + 5,
                    hovered ? 0xFFFFFFFF : opt.textColor());
        }

        ctx.pose().popPose();
    }

    private static void drawIcon(GuiGraphics ctx, int x, int y, IconKind kind, int color) {
        switch (kind) {
            case TWITCH -> {
                int left = x - 3, top = y - 3;
                int purple = 0xFF9146FF;
                // Glitch: bevelled purple silhouette, white face and two vertical eyes.
                ctx.fill(left + 2, top, left + 14, top + 9, purple);
                ctx.fill(left + 1, top + 1, left + 14, top + 10, purple);
                ctx.fill(left, top + 2, left + 12, top + 12, purple);
                ctx.fill(left + 3, top + 12, left + 5, top + 14, purple);
                ctx.fill(left + 5, top + 11, left + 7, top + 13, purple);
                ctx.fill(left + 3, top + 1, left + 13, top + 8, 0xFFFFFFFF);
                ctx.fill(left + 3, top + 8, left + 12, top + 9, 0xFFFFFFFF);
                ctx.fill(left + 3, top + 9, left + 11, top + 10, 0xFFFFFFFF);
                ctx.fill(left + 5, top + 10, left + 7, top + 11, 0xFFFFFFFF);
                ctx.fill(left + 6, top + 3, left + 7, top + 7, purple);
                ctx.fill(left + 10, top + 3, left + 11, top + 7, purple);
            }
            case YOUTUBE -> {
                int left = x - 3, top = y - 1;
                fillRoundedRect(ctx, left, top, 14, 10, 0xFFFF0033);
                ctx.fill(left + 5, top + 2, left + 6, top + 8, 0xFFFFFFFF);
                ctx.fill(left + 6, top + 3, left + 8, top + 7, 0xFFFFFFFF);
                ctx.fill(left + 8, top + 4, left + 10, top + 6, 0xFFFFFFFF);
            }
            case MSG -> {
                ctx.fill(x, y + 1, x + 8, y + 6, color);
                ctx.fill(x + 1, y, x + 7, y + 1, color);
                ctx.fill(x + 1, y + 6, x + 3, y + 8, color);
                ctx.fill(x + 2, y + 2, x + 6, y + 3, 0xFF1D1F25);
                ctx.fill(x + 2, y + 4, x + 5, y + 5, 0xFF1D1F25);
            }
            case MESSENGER -> {
                ctx.fill(x + 5, y, x + 8, y + 3, color);
                ctx.fill(x + 1, y + 2, x + 7, y + 5, color);
                ctx.fill(x, y + 3, x + 5, y + 6, color);
                ctx.fill(x + 3, y + 5, x + 6, y + 8, color);
            }
            case IGNORE -> {
                ctx.fill(x + 2, y, x + 6, y + 1, color);
                ctx.fill(x + 2, y + 7, x + 6, y + 8, color);
                ctx.fill(x, y + 2, x + 1, y + 6, color);
                ctx.fill(x + 7, y + 2, x + 8, y + 6, color);
                for (int i = 1; i <= 6; i++) {
                    ctx.fill(x + i, y + i, x + i + 1, y + i + 1, color);
                }
            }
            case MUTE -> {
                ctx.fill(x, y + 3, x + 2, y + 5, color);
                ctx.fill(x + 2, y + 2, x + 3, y + 6, color);
                ctx.fill(x + 3, y + 1, x + 4, y + 7, color);
                ctx.fill(x + 5, y + 2, x + 6, y + 3, color);
                ctx.fill(x + 7, y + 2, x + 8, y + 3, color);
                ctx.fill(x + 6, y + 3, x + 7, y + 5, color);
                ctx.fill(x + 5, y + 5, x + 6, y + 6, color);
                ctx.fill(x + 7, y + 5, x + 8, y + 6, color);
            }
            case KICK -> {
                ctx.fill(x, y, x + 4, y + 1, color);
                ctx.fill(x, y + 7, x + 4, y + 8, color);
                ctx.fill(x, y, x + 1, y + 8, color);
                ctx.fill(x + 3, y + 3, x + 8, y + 5, color);
                ctx.fill(x + 6, y + 2, x + 7, y + 6, color);
            }
            case BAN -> {
                ctx.fill(x + 1, y, x + 7, y + 1, color);
                ctx.fill(x, y + 1, x + 8, y + 5, color);
                ctx.fill(x + 1, y + 5, x + 7, y + 6, color);
                ctx.fill(x + 2, y + 6, x + 6, y + 7, color);
                ctx.fill(x + 3, y + 7, x + 5, y + 8, color);
                ctx.fill(x + 2, y + 2, x + 6, y + 4, 0xFF1D1F25);
            }
        }
    }

    public static void drawDropShadow(GuiGraphics ctx, int x, int y, int w, int h, int layers) {
        for (int i = 1; i <= layers; i++) {
            int alpha = Math.max(0x0C, 0x3C - i * 0x0C);
            fillRoundedRect(ctx, x - i + 1, y - i + 2, w + (i - 1) * 2, h + (i - 1) * 2, alpha << 24);
        }
    }

    public static void fillRoundedRect(GuiGraphics ctx, int x, int y, int w, int h, int color) {
        if (w < 4 || h < 4) {
            ctx.fill(x, y, x + w, y + h, color);
            return;
        }
        ctx.fill(x + 2, y, x + w - 2, y + 1, color);
        ctx.fill(x + 1, y + 1, x + w - 1, y + 2, color);
        ctx.fill(x, y + 2, x + w, y + h - 2, color);
        ctx.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, color);
        ctx.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
    }

    public static void fillRoundedGradient(GuiGraphics ctx, int x, int y, int w, int h, int topColor, int bottomColor) {
        if (w < 4 || h < 4) {
            ctx.fillGradient(x, y, x + w, y + h, topColor, bottomColor);
            return;
        }
        ctx.fill(x + 2, y, x + w - 2, y + 1, topColor);
        ctx.fill(x + 1, y + 1, x + w - 1, y + 2, topColor);
        ctx.fillGradient(x, y + 2, x + w, y + h - 2, topColor, bottomColor);
        ctx.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, bottomColor);
        ctx.fill(x + 2, y + h - 1, x + w - 2, y + h, bottomColor);
    }

    public static void drawRoundedBorder(GuiGraphics ctx, int x, int y, int w, int h, int color) {
        if (w < 4 || h < 4) {
            ctx.renderOutline(x, y, w, h, color);
            return;
        }
        ctx.fill(x + 2, y, x + w - 2, y + 1, color);
        ctx.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
        ctx.fill(x, y + 2, x + 1, y + h - 2, color);
        ctx.fill(x + w - 1, y + 2, x + w, y + h - 2, color);
        ctx.fill(x + 1, y + 1, x + 2, y + 2, color);
        ctx.fill(x + w - 2, y + 1, x + w - 1, y + 2, color);
        ctx.fill(x + 1, y + h - 2, x + 2, y + h - 1, color);
        ctx.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, color);
    }

    public static void drawCircle(GuiGraphics ctx, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int dxLimit = (int) Math.floor(Math.sqrt(r * r - dy * dy + 0.25));
            ctx.fill(cx - dxLimit, cy + dy, cx + dxLimit + 1, cy + dy + 1, color);
        }
    }

    private static int withAlpha(int rgb, int alpha) {
        return (alpha << 24) | (rgb & 0x00FFFFFF);
    }
}
