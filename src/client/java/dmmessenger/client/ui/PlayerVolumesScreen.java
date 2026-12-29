package dmmessenger.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.MouseButtonEvent;
import dmmessenger.client.LiveVoiceClientController;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.ui.MessengerScreen.ThemePalette;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import static dmmessenger.client.ui.ModText.tr;

/** Local live-voice mixer using the messenger's palette and transparency. */
public final class PlayerVolumesScreen extends Screen {
    private static final int ROW_HEIGHT = 46;
    private final List<RowHit> rows = new ArrayList<>();
    private List<PlayerInfo> players = List.of();
    private EditBox search;
    private int refreshTicks, scroll, scrollMax;
    private UUID dragging;
    private int dragX, dragWidth;

    private record RowHit(UUID id, int x, int y, int width, int sliderX, int sliderWidth) {
        boolean sliderContains(double mx, double my) {
            return mx >= sliderX && mx < sliderX + sliderWidth && my >= y + 22 && my < y + 38;
        }
        boolean muteContains(double mx, double my) {
            return mx >= x + width - 92 && mx < x + width - 8 && my >= y + 13 && my < y + 33;
        }
    }

    public PlayerVolumesScreen() { super(Component.literal(tr("Громкость игроков", "Player volume"))); }

    private int panelW() { return Math.min(480, this.width - 24); }
    private int panelH() { return Math.min(300, this.height - 24); }
    private int panelX() { return (this.width - panelW()) / 2; }
    private int panelY() { return (this.height - panelH()) / 2; }
    private int listTop() { return panelY() + 72; }
    private int listBottom() { return panelY() + panelH() - 38; }

    @Override protected void init() {
        String query = search == null ? "" : search.getValue();
        search = new EditBox(font, panelX() + 17, panelY() + 46,
                panelW() - 34, 16, Component.literal(tr("Поиск игрока", "Search player")));
        search.setBordered(false);
        search.setHint(Component.literal(tr("Поиск игрока...", "Search player...")));
        search.setMaxLength(32);
        search.setValue(query);
        search.setResponder(value -> scroll = 0);
        addRenderableWidget(search);
        refreshPlayers();
    }

    @Override public void tick() {
        if (++refreshTicks >= 10) { refreshTicks = 0; refreshPlayers(); }
    }

    private void refreshPlayers() {
        players = minecraft == null || minecraft.getConnection() == null ? List.of()
                : minecraft.getConnection().getOnlinePlayers().stream()
                .filter(entry -> minecraft.player == null || !entry.getProfile().id().equals(minecraft.player.getUUID()))
                .sorted(Comparator.comparing(entry -> entry.getProfile().name(), String.CASE_INSENSITIVE_ORDER))
                .toList();
        if (dragging != null && players.stream().noneMatch(entry -> entry.getProfile().id().equals(dragging))) {
            finishDragging();
        }
    }

    private int background(int color) {
        return MessengerScreen.background(color, VoiceAudioEngine.get().messengerBackgroundTransparency());
    }

    private void fill(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int color) {
        ChatUiRenderer.fillRoundedRect(ctx, x, y, w, h, background(color));
    }

    @Override public void extractBackground(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        int x = panelX(), y = panelY(), w = panelW(), h = panelH(), dim = 0x70080C12;
        ctx.fill(0, 0, width, y, dim);
        ctx.fill(0, y + h, width, height, dim);
        ctx.fill(0, y, x, y + h, dim);
        ctx.fill(x + w, y, width, y + h, dim);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        var theme = MessengerScreen.theme();
        int x = panelX(), y = panelY(), w = panelW(), h = panelH();
        ChatUiRenderer.drawDropShadow(ctx, x, y, w, h, 5);
        fill(ctx, x, y, w, h, theme.bgDark());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, h, theme.divider());
        ctx.text(font, title, x + 16, y + 12, theme.text(), theme.shadowText());
        ctx.text(font, tr("Живой голос · настройки только для вас", "Live voice · only affects your listening"),
                x + 16, y + 27, theme.muted(), theme.shadowText());
        ChatUiRenderer.renderCloseButton(ctx, theme, x + w - 27, y + 9, mouseX, mouseY,
                VoiceAudioEngine.get().messengerBackgroundTransparency());
        fill(ctx, x + 14, y + 43, w - 28, 22, theme.bubbleIn());
        ChatUiRenderer.drawRoundedBorder(ctx, x + 14, y + 43, w - 28, 22,
                search.isFocused() ? theme.accent() : theme.divider());
        search.setTextColor(theme.text());

        String query = search.getValue().trim().toLowerCase(Locale.ROOT);
        var visible = players.stream().filter(entry -> entry.getProfile().name().toLowerCase(Locale.ROOT).contains(query)).toList();
        int top = listTop(), bottom = listBottom();
        scrollMax = Math.max(0, visible.size() * ROW_HEIGHT - (bottom - top));
        scroll = Math.max(0, Math.min(scroll, scrollMax));
        rows.clear();
        ctx.enableScissor(x + 10, top, x + w - 9, bottom);
        if (visible.isEmpty()) {
            String empty = players.isEmpty() ? tr("Других игроков нет", "No other players")
                    : tr("Игрок не найден", "Player not found");
            ctx.text(font, empty, x + (w - font.width(empty)) / 2,
                    top + 18, theme.muted(), theme.shadowText());
        }
        for (int i = 0; i < visible.size(); i++) {
            int rowY = top + i * ROW_HEIGHT - scroll;
            if (rowY + ROW_HEIGHT <= top || rowY >= bottom) continue;
            renderRow(ctx, theme, visible.get(i), x + 12, rowY, w - 24, mouseX, mouseY);
        }
        ctx.disableScissor();
        if (scrollMax > 0) {
            int viewport = bottom - top;
            int thumb = Math.max(16, viewport * viewport / (viewport + scrollMax));
            int thumbY = top + (viewport - thumb) * scroll / scrollMax;
            ctx.fill(x + w - 6, thumbY, x + w - 3, thumbY + thumb, theme.accent());
        }
        boolean doneHover = contains(mouseX, mouseY, x + w - 114, y + h - 29, 100, 20);
        fill(ctx, x + w - 114, y + h - 29, 100, 20, doneHover ? theme.dialogHover() : theme.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x + w - 114, y + h - 29, 100, 20,
                doneHover ? theme.accent() : theme.divider());
        String done = tr("Готово", "Done");
        ctx.text(font, done, x + w - 64 - font.width(done) / 2,
                y + h - 23, theme.text(), theme.shadowText());
        super.extractRenderState(ctx, mouseX, mouseY, delta);
    }

    private void renderRow(GuiGraphicsExtractor ctx, MessengerScreen.ThemePalette theme, PlayerInfo entry,
                           int x, int y, int w, int mouseX, int mouseY) {
        UUID id = entry.getProfile().id();
        int volume = LiveVoiceClientController.playerVolume(id);
        boolean hovered = contains(mouseX, mouseY, x, Math.max(y, listTop()), w,
                Math.min(y + ROW_HEIGHT - 3, listBottom()) - Math.max(y, listTop()));
        fill(ctx, x, y, w, ROW_HEIGHT - 3, hovered ? theme.dialogHover() : theme.panelBar());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, ROW_HEIGHT - 3, theme.divider());
        PlayerFaceExtractor.extractRenderState(ctx, entry.getSkin(), x + 8, y + 9, 24);
        int sliderX = x + 40, sliderWidth = w - 144;
        String percent = volume + "%";
        ctx.text(font, ChatUiRenderer.clipText(font, Component.literal(entry.getProfile().name()),
                        sliderWidth - 35), sliderX, y + 7, theme.text(), theme.shadowText());
        ctx.text(font, percent, sliderX + sliderWidth - font.width(percent), y + 7,
                volume == 0 ? theme.muted() : theme.text(), theme.shadowText());
        var hit = new RowHit(id, x, y, w, sliderX, sliderWidth);
        rows.add(hit);
        boolean sliderHover = id.equals(dragging) || (mouseY >= listTop() && mouseY < listBottom()
                && hit.sliderContains(mouseX, mouseY));
        fill(ctx, sliderX, y + 27, sliderWidth, 6, theme.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, sliderX, y + 27, sliderWidth, 6,
                sliderHover ? theme.accent() : theme.divider());
        int knobX = sliderX + Math.round((sliderWidth - 10) * volume / 100F);
        fill(ctx, knobX, y + 23, 10, 14, volume == 0 ? theme.muted() : theme.accent());
        ChatUiRenderer.drawRoundedBorder(ctx, knobX, y + 23, 10, 14,
                sliderHover ? theme.accent() : theme.divider());
        boolean muteHover = mouseY >= listTop() && mouseY < listBottom() && hit.muteContains(mouseX, mouseY);
        fill(ctx, x + w - 92, y + 13, 84, 20, muteHover ? theme.dialogHover() : theme.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x + w - 92, y + 13, 84, 20,
                muteHover ? theme.accent() : theme.divider());
        String mute = volume == 0 ? tr("Включить", "Unmute") : tr("Заглушить", "Mute");
        ctx.text(font, mute, x + w - 50 - font.width(mute) / 2, y + 19,
                volume == 0 ? theme.muted() : theme.text(), theme.shadowText());
    }

    private static boolean contains(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private void clickSound() {
        if (minecraft != null) minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1F));
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            if (ChatUiRenderer.closeButtonContains(panelX() + panelW() - 27, panelY() + 9, mouseX, mouseY)
                    || contains(mouseX, mouseY, panelX() + panelW() - 114, panelY() + panelH() - 29, 100, 20)) {
                clickSound(); onClose(); return true;
            }
            if (mouseY >= listTop() && mouseY < listBottom()) for (RowHit row : rows) {
                if (row.muteContains(mouseX, mouseY)) {
                    clickSound(); LiveVoiceClientController.togglePlayerMuted(row.id); return true;
                }
                if (row.sliderContains(mouseX, mouseY)) {
                    dragging = row.id; dragX = row.sliderX; dragWidth = row.sliderWidth;
                    updateVolume(mouseX); return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    private void updateVolume(double mouseX) {
        int percent = (int) Math.round((mouseX - dragX - 5) * 100 / Math.max(1, dragWidth - 10));
        LiveVoiceClientController.playerVolume(dragging, percent);
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT && dragging != null) { updateVolume(mouseX); return true; }
        return super.mouseDragged(event, dx, dy);
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT && dragging != null) { finishDragging(); return true; }
        return super.mouseReleased(event);
    }

    private void finishDragging() {
        if (dragging != null) LiveVoiceClientController.savePlayerVolumes();
        dragging = null;
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (contains(mouseX, mouseY, panelX(), listTop(), panelW(), listBottom() - listTop())) {
            if (dragging == null) scroll = Math.max(0, Math.min(scrollMax, scroll - (int) Math.round(vertical * 30)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override public void removed() { finishDragging(); super.removed(); }
    @Override public boolean isPauseScreen() { return false; }
}
