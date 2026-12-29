package dmmessenger.client.ui;

import dmmessenger.client.ClientFallbackMessenger;

import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.KeyEvent;
import static dmmessenger.client.ui.ModText.tr;

import dmmessenger.client.network.ClientTransport;
import com.mojang.blaze3d.platform.InputConstants;
import dmmessenger.client.ClientMessengerStore;
import dmmessenger.client.ClientCallStore;
import dmmessenger.client.ClientGroupsStore;
import dmmessenger.client.ClientGroupsStore.VoiceAvailability;
import dmmessenger.client.ClientVoiceAvailabilityStore;
import dmmessenger.client.LiveVoiceClientController;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.format.ChatFormatter;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.messenger.VoiceMessageAuthor;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerDialogsPayload.DialogEntry;
import dmmessenger.network.MessengerDialogsPayload.PlayerSearchEntry;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.MessengerHistoryPayload.MessageEntry;
import dmmessenger.network.VoiceRequestPayload;
import dmmessenger.network.VoiceSendPayload;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;

/**
 * Horizontal two-pane messenger UI.
 */
public final class MessengerScreen extends Screen {
    private static final int VOICE_BUBBLE_HEIGHT = 58;
    private String voiceDetailsPeer = "";
    private long voiceDetailsRetryAt;
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.systemDefault());

    static record ThemePalette(
            int bgDark, int panelBar, int divider, int dialogHover, int dialogActive,
            int bubbleIn, int bubbleInBorder, int bubbleOut, int bubbleOutBorder,
            int text, int activeText, int muted, int online, int accent, int read,
            int buttonIdle, int datePillBg, int datePillText, boolean shadowText
    ) { }

    private static final ThemePalette THEME_DARK = new ThemePalette(
            0xFF0E1621, 0xFF17212B, 0xFF33475B, 0xFF26384B, 0xFF2B5278,
            0xFF182533, 0xFF213142, 0xFF2B5278, 0xFF366593,
            0xFFF5F5F5, 0xFFFFFFFF, 0xFF708499, 0xFF5CE07B, 0xFF5288C1, 0xFF64B5F6,
            0xFF1E2D3D, 0xFF17212B, 0xFFB8C9D9, true
    );

    private static final ThemePalette THEME_BRIGHT_LIGHT = new ThemePalette(
            0xFFE8EEF5, 0xFFF5F7FA, 0xFFD1DBE5, 0xFFE1EAF3, 0xFF2F719F,
            0xFFFFFFFF, 0xFFD6DDE6, 0xFFEEFFDE, 0xFFC5E3AE,
            0xFF1A1D21, 0xFFFFFFFF, 0xFF5D6E7D, 0xFF247A43, 0xFF2F719F, 0xFF286F9F,
            0xFFE2E8F0, 0xCCFFFFFF, 0xFF5D6A78, false
    );

    private static final ThemePalette THEME_DUSK = new ThemePalette(
            0xF52A3542, 0xF5374453, 0xFF526275, 0xFF405163, 0xFF416D91,
            0xFF354658, 0xFF586D80, 0xFF416D91, 0xFF5B85A7,
            0xFFF1F5F9, 0xFFFFFFFF, 0xFFB6C6D5, 0xFF76DB93, 0xFF74AED8, 0xFF8CC8F1,
            0xFF415265, 0xCC263440, 0xFFE0EAF2, true
    );

    private static final ThemePalette THEME_LIGHT = new ThemePalette(
            0xFFAEB8C3, 0xFFBEC9D4, 0xFF8799AA, 0xFFCCD8E3, 0xFF2B668F,
            0xFFD4DEE7, 0xFF9BABB9, 0xFFD1E7D5, 0xFF9FC4A9,
            0xFF172838, 0xFFFFFFFF, 0xFF34495C, 0xFF175C34, 0xFF2B668F, 0xFF275E87,
            0xFFACBDCC, 0xFFD3DDE6, 0xFF344B5F, false
    );

    private static final ThemePalette THEME_AMOLED = new ThemePalette(
            0xFA000000, 0xFA070709, 0xFF1A1A20, 0xFF111116, 0xFF1D3247,
            0xFF111115, 0xFF22222A, 0xFF1A2D42, 0xFF2A4869,
            0xFFF5F5F5, 0xFFFFFFFF, 0xFF788292, 0xFF5CE07B, 0xFF4E86C8, 0xFF64B5F6,
            0xFF16161C, 0xAA0C0C10, 0xFF9FB1C4, true
    );

    static ThemePalette theme() {
        return switch (VoiceAudioEngine.get().selectedTheme()) {
            case "BRIGHT_LIGHT" -> THEME_BRIGHT_LIGHT;
            case "LIGHT" -> THEME_LIGHT;
            case "DUSK" -> THEME_DUSK;
            case "AMOLED" -> THEME_AMOLED;
            default -> THEME_DARK;
        };
    }

    private EditBox searchField;
    private EditBox messageField;
    private String lastSearchSent = "";

    private int dialogScroll;
    private int chatScroll; // 0 = bottom (latest messages)
    private boolean loadingOlder;
    private long lastLoadedBeforeId = -1L;
    private boolean showAudioSettings;
    private boolean audioSettingsTab;
    private boolean hudSettingsTab;
    private int settingsScroll;
    private int settingsScrollMax;
    private boolean draggingBackgroundTransparency;
    private int transparencyPreview = -1;
    private SliderHit transparencyHit;
    private SliderHit volumeHit;
    private SettingsActionHit voiceLeaveHit;
    private SettingsActionHit voiceJoinHit;
    private SliderHit micGainHit;
    private boolean draggingMicGain;
    private int micGainPreview = -1;
    private SliderHit micThresholdHit;
    private boolean draggingMicThreshold;
    private Integer micThresholdPreview;
    private boolean draggingVolume;
    private int volumePreview = -1;
    private int sidebarWidth = -1;
    private boolean draggingDivider;
    private double dividerDragOffset;
    private final List<VoiceBubbleHit> voiceHits = new ArrayList<>();
    private final List<VoiceSeekHit> seekHits = new ArrayList<>();
    private VoiceSeekHit draggingSeek;
    private boolean resumeAfterSeek;
    private float seekPreview;
    private long nextWaveformPrefetch;
    private boolean emojiPickerOpen;
    private final EmojiPicker emojiPicker = new EmojiPicker();
    private final TextColorPicker textColorPicker = new TextColorPicker();
    private record VoiceSeekHit(long voiceId, int durationMs, int x, int y, int w, int h,
                                int visibleTop, int visibleBottom) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h
                    && my >= visibleTop && my < visibleBottom;
        }
        float fraction(double mx) {
            return Math.max(0F, Math.min(1F, (float) ((mx - x) / Math.max(1, w - 1))));
        }
    }
    private boolean generalVoiceGlobal;
    private boolean generalTextGlobal;
    private final List<DialogHitbox> dialogHits = new ArrayList<>();
    private final List<MessageHitbox> messageHits = new ArrayList<>();

    private record DialogHitbox(int x, int y, int w, int h, String dialogId, String dialogName) {}
    private record MessageHitbox(int x, int y, int w, int h, long messageId, boolean outgoing) {}

    private boolean ctxMenuOpen;
    private int ctxMenuX, ctxMenuY;
    private boolean ctxMenuIsDialog;
    private String ctxDialogId = "";
    private String ctxDialogName = "";
    private long ctxMessageId = -1;
    private boolean ctxMessageOutgoing;
    private String confirmDialogAction = "";
    private String confirmDialogId = "";
    private String confirmDialogName = "";
    private final List<DeviceHit> deviceHits = new ArrayList<>();
    private final List<ThemeHit> themeHits = new ArrayList<>();
    private final List<ThemeHit> languageHits = new ArrayList<>();
    private final List<RateHit> rateHits = new ArrayList<>();
    private final List<SettingsActionHit> settingsTabHits = new ArrayList<>();
    private final List<SettingsActionHit> liveVoiceHits = new ArrayList<>();

    private record SettingsActionHit(Runnable action, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record RateHit(boolean input, int rate, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record ThemeHit(String themeId, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private record SliderHit(int x, int y, int w, int h, int visibleTop, int visibleBottom) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h
                    && my >= visibleTop && my < visibleBottom;
        }
    }

    private record VoiceBubbleHit(long voiceId, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    private record DeviceHit(boolean isInput, String deviceName, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx <= x + w && my >= y && my <= y + h;
        }
    }

    public MessengerScreen() {
        super(Component.literal("DM Messenger"));
    }

    public static MessengerScreen audioSettings() {
        MessengerScreen screen = new MessengerScreen();
        screen.showAudioSettings = true;
        screen.audioSettingsTab = true;
        return screen;
    }

    public void scrollToBottom() {
        this.chatScroll = 0;
        this.loadingOlder = false;
    }

    public void onNewMessage(MessengerHistoryPayload.MessageEntry msg) {
        if (msg.outgoing() || this.chatScroll <= 12) {
            this.chatScroll = 0;
        } else {
            int rw = panelW() - leftW(panelW()) - 1;
            int maxBubbleW = Math.max(120, (int) (rw * 0.66));
            int addedH;
            if (msg.voiceId() > 0) {
                addedH = VOICE_BUBBLE_HEIGHT + 6;
            } else {
                Component parsed = ClientFallbackMessenger.active() ? ClientFallbackMessenger.messageComponent(msg) : ChatFormatter.parseLegacy(msg.body(), true, true, true, true);
                int lineCount = Math.max(1, this.font.split(parsed, maxBubbleW - 18).size());
                addedH = (lineCount * 10 + 18) + 6;
            }
            this.chatScroll += addedH;
        }
        this.loadingOlder = false;
    }

    /** Switch an already-open native-chat screen after the negotiated DM welcome. */
    public void onServerReady() {
        this.ctxMenuOpen = false;
        this.confirmDialogId = "";
        this.confirmDialogAction = "";
        this.confirmDialogName = "";
        this.emojiPickerOpen = false;
        this.textColorPicker.close();
        this.dialogHits.clear();
        this.messageHits.clear();
        this.dialogScroll = 0;
        this.lastLoadedBeforeId = -1L;
        scrollToBottom();
        // Keep the existing widgets: rebuilding them would discard the unsent draft and search.
        if (this.messageField != null) this.messageField.setMaxLength(500);
        String search = this.searchField == null ? "" : this.searchField.getValue().trim();
        this.lastSearchSent = search;
        sendAction("LOAD_DIALOGS", "", 0L, search);
    }

    public void markActiveRead() {
        String peer = ClientMessengerStore.get().activePeerUuid();
        if (!peer.isEmpty() && ClientTransport.canSend(MessengerActionPayload.ID)) {
            ClientTransport.send(new MessengerActionPayload("MARK_READ", peer, 0L, ""));
        }
    }

    @Override
    protected void init() {
        super.init();
        this.textColorPicker.close();
        if (this.sidebarWidth < 0) this.sidebarWidth = VoiceAudioEngine.get().messengerSidebarWidth();
        int px = panelX();
        int py = panelY();
        int pw = panelW();
        int ph = panelH();
        int lw = leftW(pw);

        this.searchField = new EditBox(
                this.font, px + 10, py + 28, lw - 20, 16, Component.literal(tr("Поиск", "Search")));
        this.searchField.setHint(Component.literal(tr("Поиск игрока...", "Search player...")));
        this.searchField.setBordered(false);
        this.searchField.setMaxLength(32);
        this.searchField.setResponder(text -> {
            String q = text != null ? text.trim() : "";
            if (!q.equals(this.lastSearchSent)) {
                this.lastSearchSent = q;
                this.dialogScroll = 0;
                sendAction("LOAD_DIALOGS", "", 0L, q);
            }
        });
        this.addRenderableWidget(this.searchField);

        int inputX = px + lw + 10;
        int inputW = pw - lw - 122;
        this.messageField = new EditBox(
                this.font, inputX, py + ph - 25, inputW, 18, Component.literal(tr("Сообщение", "Message")));
        this.messageField.setHint(Component.literal(tr("Написать сообщение...", "Write a message...")));
        this.messageField.setBordered(false);
        this.messageField.setMaxLength(ClientFallbackMessenger.active() ? 256 : 500);
        this.addRenderableWidget(this.messageField);

        if (ClientMessengerStore.get().activePeerUuid().isEmpty()) {
            this.setInitialFocus(this.searchField);
        } else {
            this.setInitialFocus(this.messageField);
        }
        sendAction("LOAD_DIALOGS", "", 0L, "");
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
        int px = panelX();
        int py = panelY();
        int right = px + panelW();
        int bottom = py + panelH();
        int dim = 0x70080C12;
        context.fill(0, 0, this.width, py, dim);
        context.fill(0, bottom, this.width, this.height, dim);
        context.fill(0, py, px, bottom, dim);
        context.fill(right, py, this.width, bottom, dim);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor ctx, int mouseX, int mouseY, float delta) {
        refreshVoiceAvailability();
        this.voiceHits.clear();
        this.seekHits.clear();
        this.volumeHit = null;
        this.micGainHit = null;
        this.micThresholdHit = null;
        this.voiceLeaveHit = null;
        this.voiceJoinHit = null;
        ThemePalette t = theme();
        int px = panelX();
        int py = panelY();
        int pw = panelW();
        int ph = panelH();
        int lw = leftW(pw);

        ChatUiRenderer.drawDropShadow(ctx, px, py, pw, ph, 5);
        fillBackground(ctx, px, py, pw, ph, t.bgDark());
        ChatUiRenderer.drawRoundedBorder(ctx, px, py, pw, ph, t.divider());

        // Left sidebar bar & divider
        ctx.fill(px + 1, py + 1, px + lw, py + 50, background(t.panelBar()));
        int dividerX = px + lw;
        boolean dividerHover = this.draggingDivider || (Math.abs(mouseX - dividerX) <= 4
                && mouseY >= py + 36 && mouseY <= py + ph - 2);
        ctx.fill(dividerX, py + 1, dividerX + 1, py + ph - 1,
                dividerHover ? t.accent() : t.divider());
        ctx.fill(px + 1, py + 50, px + lw, py + 51, t.divider());
        ctx.text(this.font, clipPlain("DM Messenger", Math.max(20, lw - (ClientCallStore.active() ? 72 : 47))), px + 10, py + 10, t.text(), t.shadowText());

        // Settings gear button
        int gearX = px + lw - 22;
        int gearY = py + 7;
        int leaveX = gearX - 25;
        boolean leaveHover = ClientCallStore.active() && mouseX >= leaveX && mouseX < leaveX + 21 && mouseY >= gearY && mouseY < gearY + 14;
        if (ClientCallStore.active()) {
            fillBackground(ctx, leaveX, gearY, 21, 14, leaveHover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, leaveX, gearY, 21, 14, leaveHover ? t.accent() : t.divider());
            ctx.text(this.font, "■", leaveX + 7, gearY + 3, t.text(), false);
            if (!ClientCallStore.transitionPending()) this.voiceLeaveHit = new SettingsActionHit(ClientCallStore::endOrLeave, leaveX, gearY, 21, 14);
        }
        boolean gearHover = mouseX >= gearX && mouseX <= gearX + 16 && mouseY >= gearY && mouseY <= gearY + 14;
        fillBackground(ctx, gearX, gearY, 16, 14,
                gearHover ? t.dialogHover() : t.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, gearX, gearY, 16, 14,
                this.showAudioSettings ? t.accent() : t.divider());
        ctx.text(this.font, "⚙", gearX + 5, gearY + 3,
                this.showAudioSettings ? t.text() : t.muted(), false);

        renderLeftList(ctx, t, px, py, lw, ph, mouseX, mouseY);
        if (this.showAudioSettings) {
            renderAudioSettings(ctx, t, px + lw + 1, py, pw - lw - 1, ph, mouseX, mouseY);
        } else {
            renderRightChat(ctx, t, px + lw + 1, py, pw - lw - 1, ph,
                    this.emojiPickerOpen || this.textColorPicker.isOpen() ? -1 : mouseX,
                    this.emojiPickerOpen || this.textColorPicker.isOpen() ? -1 : mouseY);
        }

        fillBackground(ctx, dividerX - 2, py + ph / 2 - 13, 5, 26,
                dividerHover ? t.accent() : t.buttonIdle());
        ctx.fill(dividerX, py + ph / 2 - 6, dividerX + 1, py + ph / 2 + 7, t.muted());

        boolean hasPeer = !ClientMessengerStore.get().activePeerUuid().isEmpty();
        boolean voiceActive = VoiceAudioEngine.get().isRecording() || VoiceAudioEngine.get().isEncoding()
                || VoiceAudioEngine.get().hasPreview();
        if (this.messageField != null) {
            this.messageField.visible = hasPeer && !voiceActive && !this.showAudioSettings;
            this.messageField.active = hasPeer && !voiceActive && !this.showAudioSettings;
        }

        int fieldBg = t == THEME_BRIGHT_LIGHT ? 0xFFFCFDFE
                : (t == THEME_LIGHT ? 0xFFE4EBF1 : 0xFF0B121B);
        if (this.searchField != null) {
            this.searchField.setTextColor(t.text());
            drawFieldBackground(ctx, this.searchField, fieldBg, t.divider());
        }
        if (this.messageField != null) {
            this.messageField.setTextColor(t.text());
            if (this.messageField.visible) {
                drawFieldBackground(ctx, this.messageField, fieldBg, t.divider());
            }
        }

        super.extractRenderState(ctx, mouseX, mouseY, delta);
        if (this.emojiPickerOpen && hasPeer && !voiceActive && !this.showAudioSettings) {
            renderEmojiPicker(ctx, t, mouseX, mouseY);
        } else {
            this.emojiPickerOpen = false;
        }
        this.textColorPicker.render(ctx, this.font, this.width, this.height, mouseX, mouseY, delta);
        if (!this.ctxMenuOpen && this.confirmDialogId.isEmpty() && leaveHover)
            ctx.setTooltipForNextFrame(this.font, Component.literal(tr("Выйти из голоса", "Leave voice")), mouseX, mouseY);
        renderDialogOverlays(ctx, t, mouseX, mouseY);
    }

    private record PopupBox(int x, int y, int width, int height) { }

    private int contextMenuCount() {
        if (ClientFallbackMessenger.active()) return 1;
        return this.ctxMenuIsDialog ? (dmmessenger.messenger.DialogOrder.pinned(this.ctxDialogId) ? 1 : 2)
                : this.ctxMessageOutgoing && !dmmessenger.messenger.DialogOrder.isChannelDialog(
                        ClientMessengerStore.get().activePeerUuid()) ? 2 : 1;
    }

    private String contextMenuItem(boolean second) {
        if (second) return this.ctxMenuIsDialog ? tr("Удалить диалог из списка", "Remove dialog from list")
                : tr("Удалить у всех", "Delete for everyone");
        return this.ctxMenuIsDialog ? tr("Очистить историю у себя", "Clear history for me")
                : tr("Удалить у себя", "Delete for me");
    }

    private PopupBox contextMenuBox() {
        int contentWidth = this.font.width(contextMenuItem(false));
        if (contextMenuCount() == 2) contentWidth = Math.max(contentWidth, this.font.width(contextMenuItem(true)));
        int w = Math.min(this.width - 8, Math.max(152, contentWidth + 16));
        int h = contextMenuCount() * 18 + 6;
        return new PopupBox(Math.max(4, Math.min(this.ctxMenuX, this.width - w - 4)),
                Math.max(4, Math.min(this.ctxMenuY, this.height - h - 4)), w, h);
    }

    private void renderDialogOverlays(GuiGraphicsExtractor ctx, ThemePalette t, int mouseX, int mouseY) {
        if (!this.ctxMenuOpen && this.confirmDialogId.isEmpty()) return;
        ctx.pose().pushMatrix();
        ctx.nextStratum();
        if (!this.confirmDialogId.isEmpty()) {
            int mw = 230, mh = 80;
            int mx = (this.width - mw) / 2, my = (this.height - mh) / 2;
            ctx.fill(0, 0, this.width, this.height, 0x80000000);
            ctx.fill(mx, my, mx + mw, my + mh, t.bubbleIn() | 0xFF000000);
            ChatUiRenderer.drawRoundedBorder(ctx, mx, my, mw, mh, t.divider());
            String title = "DELETE_DIALOG".equals(this.confirmDialogAction)
                    ? tr("Удалить диалог «", "Delete dialog «") + this.confirmDialogName + "»?"
                    : tr("Очистить историю «", "Clear history «") + this.confirmDialogName + "»?";
            ctx.centeredText(this.font, clipPlain(title, mw - 16), mx + mw / 2, my + 14, t.text());
            for (int i = 0; i < 2; i++) {
                int bx = mx + (i == 0 ? 20 : mw - 106);
                boolean hover = mouseX >= bx && mouseX < bx + 86 && mouseY >= my + 46 && mouseY < my + 66;
                ctx.fill(bx, my + 46, bx + 86, my + 66, (hover ? t.dialogHover() : t.buttonIdle()) | 0xFF000000);
                ChatUiRenderer.drawRoundedBorder(ctx, bx, my + 46, 86, 20, hover ? t.accent() : t.divider());
                ctx.centeredText(this.font, i == 0 ? tr("Подтвердить", "Confirm") : tr("Отмена", "Cancel"),
                        bx + 43, my + 52, t.text());
            }
        } else {
            PopupBox box = contextMenuBox();
            ctx.fill(box.x(), box.y(), box.x() + box.width(), box.y() + box.height(), t.bubbleIn() | 0xFF000000);
            ChatUiRenderer.drawRoundedBorder(ctx, box.x(), box.y(), box.width(), box.height(), t.divider());
            for (int i = 0; i < contextMenuCount(); i++) {
                int y = box.y() + 3 + i * 18;
                boolean hover = mouseX >= box.x() + 2 && mouseX < box.x() + box.width() - 2 && mouseY >= y && mouseY < y + 18;
                if (hover) ctx.fill(box.x() + 2, y, box.x() + box.width() - 2, y + 18, t.dialogHover() | 0xFF000000);
                ctx.text(this.font, clipPlain(contextMenuItem(i == 1), box.width() - 16),
                        box.x() + 8, y + 5, i == 1 ? 0xFFE05252 : t.text(), t.shadowText());
            }
        }
        ctx.pose().popMatrix();
    }

    static int background(int color, int transparency) {
        int alpha = Math.round(255F * (100 - Math.max(0, Math.min(100, transparency))) / 100F);
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    private int background(int color) {
        int transparency = this.transparencyPreview >= 0
                ? this.transparencyPreview : VoiceAudioEngine.get().messengerBackgroundTransparency();
        return background(color, transparency);
    }

    private void fillBackground(GuiGraphicsExtractor ctx, int x, int y, int w, int h, int color) {
        ChatUiRenderer.fillRoundedRect(ctx, x, y, w, h, background(color));
    }

    private void drawFieldBackground(GuiGraphicsExtractor ctx, EditBox field, int background, int border) {
        fillBackground(ctx, field.getX() - 3, field.getY() - 2,
                field.getWidth() + 6, field.getHeight() + 4, background);
        ChatUiRenderer.drawRoundedBorder(ctx, field.getX() - 3, field.getY() - 2,
                field.getWidth() + 6, field.getHeight() + 4, border);
    }

    private void renderAudioSettings(
            GuiGraphicsExtractor ctx, ThemePalette t, int rx, int py, int rw, int ph, int mouseX, int mouseY) {
        ctx.fill(rx, py + 1, rx + rw - 1, py + 36, background(t.panelBar()));
        ctx.fill(rx, py + 36, rx + rw - 1, py + 37, t.divider());
        ctx.text(this.font, tr("Настройки мессенджера", "Messenger Settings"), rx + 14, py + 14, t.text(), t.shadowText());

        renderCloseButton(ctx, t, rx + rw - 27, py + 9, mouseX, mouseY);

        VoiceAudioEngine audio = VoiceAudioEngine.get();
        this.deviceHits.clear();
        this.themeHits.clear();
        this.languageHits.clear();
        this.rateHits.clear();
        this.settingsTabHits.clear();
        this.liveVoiceHits.clear();
        this.transparencyHit = null;
        this.volumeHit = null;
        this.micGainHit = null;
        this.micThresholdHit = null;

        int tabWidth = (rw - 36) / 3;
        renderSettingsChoice(ctx, t, clipPlain(tr("Оформление", "Appearance"), tabWidth - 8), !this.audioSettingsTab && !this.hudSettingsTab,
                rx + 14, py + 43, tabWidth, mouseX, mouseY);
        renderSettingsChoice(ctx, t, clipPlain(tr("Звук", "Audio"), tabWidth - 8), this.audioSettingsTab,
                rx + 18 + tabWidth, py + 43, tabWidth, mouseX, mouseY);
        this.settingsTabHits.add(new SettingsActionHit(() -> selectSettingsTab(false), rx + 14, py + 43, tabWidth, 20));
        this.settingsTabHits.add(new SettingsActionHit(() -> selectSettingsTab(true), rx + 18 + tabWidth, py + 43, tabWidth, 20));
        renderSettingsChoice(ctx, t, "HUD", this.hudSettingsTab, rx + 22 + tabWidth * 2, py + 43, tabWidth, mouseX, mouseY);
        this.settingsTabHits.add(new SettingsActionHit(this::selectHudTab, rx + 22 + tabWidth * 2, py + 43, tabWidth, 20));

        int top = py + 72;
        int bottom = py + ph - 10;
        ctx.enableScissor(rx + 1, top, rx + rw - 1, bottom);
        int y = top - this.settingsScroll;

        if (this.hudSettingsTab) {
            y = renderHudControls(ctx, t, rx + 14, y, rw - 28, top, bottom, mouseX, mouseY);
        } else if (!this.audioSettingsTab) {
            ctx.text(this.font, tr("Тема оформления:", "Theme:"), rx + 14, y + 2, t.accent(), t.shadowText());
            y += 15;
            String currentTheme = audio.selectedTheme();
            int btnW = (rw - 36) / 3;
            y = renderThemeButtons(ctx, t, currentTheme, rx + 14, y, btnW, mouseX, mouseY);

            ctx.text(this.font, tr("Язык:", "Language:"), rx + 14, y + 2, t.accent(), t.shadowText());
            y += 15;
            String[] languageIds = {"auto", "ru", "en"};
            String[] languageLabels = {tr("Авто", "Auto"), "Русский", "English"};
            for (int index = 0; index < languageIds.length; index++) {
                int x = rx + 14 + index * (btnW + 4);
                String id = languageIds[index];
                renderSettingsChoice(ctx, t, languageLabels[index], id.equals(audio.selectedLanguage()),
                        x, y, btnW, mouseX, mouseY);
                if (y + 20 > top && y < bottom) {
                    int hitTop = Math.max(y, top);
                    this.languageHits.add(new ThemeHit(id, x, hitTop, btnW, Math.min(y + 20, bottom) - hitTop));
                }
            }
            y += 24;

            y += 10;
            int transparency = this.transparencyPreview >= 0
                    ? this.transparencyPreview : audio.messengerBackgroundTransparency();
            ctx.text(this.font, tr("Прозрачность фона: ", "Background transparency: ") + transparency + "%",
                    rx + 14, y + 2, t.accent(), t.shadowText());
            y += 17;
            int sliderX = rx + 14;
            int sliderW = rw - 28;
            int sliderY = y;
            fillBackground(ctx, sliderX, sliderY + 3, sliderW, 8, t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, sliderX, sliderY + 3, sliderW, 8, t.divider());
            int knobX = sliderX + (int) Math.round((sliderW - 10) * transparency / 100.0);
            fillBackground(ctx, knobX, sliderY, 10, 14, t.accent());
            ChatUiRenderer.drawRoundedBorder(ctx, knobX, sliderY, 10, 14, t.accent());
            ctx.text(this.font, "0%", sliderX, sliderY + 17, t.muted(), t.shadowText());
            ctx.text(this.font, "100%", sliderX + sliderW - this.font.width("100%"),
                    sliderY + 17, t.muted(), t.shadowText());
            this.transparencyHit = new SliderHit(sliderX, sliderY, sliderW, 14, top, bottom);

            y += 34;
        } else {
            List<String> inputs = audio.listInputDevices();
            List<String> outputs = audio.listOutputDevices();
            y = renderLiveVoiceControls(ctx, t, rx + 14, y, rw - 28, top, bottom, mouseX, mouseY);
            ctx.text(this.font, tr("Микрофон (устройство ввода):", "Microphone (input device):"), rx + 14, y + 2, t.accent(), t.shadowText());
            y += 16;
            y = renderDeviceOption(ctx, t, true, "", tr("По умолчанию (система)", "Default (system)"),
                    audio.selectedInputDevice().isEmpty(), rx + 14, y, rw - 28, mouseX, mouseY);
            for (String dev : inputs) {
                y = renderDeviceOption(ctx, t, true, dev, dev,
                        dev.equals(audio.selectedInputDevice()), rx + 14, y, rw - 28, mouseX, mouseY);
            }
            y = renderSampleRates(ctx, t, true, audio.supportedInputSampleRates(), audio.selectedInputSampleRate(),
                    rx + 14, y + 4, rw - 28, top, bottom, mouseX, mouseY);

            y += 10;
            ctx.text(this.font, tr("Наушники / Динамики (вывод):", "Headphones / Speakers (output):"), rx + 14, y + 2, t.accent(), t.shadowText());
            y += 16;
            y = renderDeviceOption(ctx, t, false, "", tr("По умолчанию (система)", "Default (system)"),
                    audio.selectedOutputDevice().isEmpty(), rx + 14, y, rw - 28, mouseX, mouseY);
            for (String dev : outputs) {
                y = renderDeviceOption(ctx, t, false, dev, dev,
                        dev.equals(audio.selectedOutputDevice()), rx + 14, y, rw - 28, mouseX, mouseY);
            }
            y = renderSampleRates(ctx, t, false, audio.supportedOutputSampleRates(), audio.selectedOutputSampleRate(),
                    rx + 14, y + 4, rw - 28, top, bottom, mouseX, mouseY);
            y += 6;
            for (FormattedCharSequence line : this.font.split(Component.literal(tr(
                    "Устройства и частоты общие для голосовых сообщений и живого голоса. Opus · до 48 кГц. Повышение частоты вывода не улучшает старые записи.",
                    "Devices and sample rates are shared by voice messages and live voice. Opus · up to 48 kHz. Higher playback rates do not restore detail in old recordings.")), rw - 28)) {
                ctx.text(this.font, line, rx + 14, y, t.muted(), t.shadowText());
                y += 10;
            }
        }
        this.settingsScrollMax = Math.max(0, y + this.settingsScroll + 6 - bottom);
        this.settingsScroll = Math.min(this.settingsScroll, this.settingsScrollMax);
        ctx.disableScissor();
        if (this.settingsScrollMax > 0) {
            int viewport = bottom - top;
            int thumbHeight = Math.max(16, viewport * viewport / (viewport + this.settingsScrollMax));
            int thumbY = top + (viewport - thumbHeight) * this.settingsScroll / this.settingsScrollMax;
            ctx.fill(rx + rw - 5, thumbY, rx + rw - 3, thumbY + thumbHeight, t.accent());
        }

    }

    private void selectSettingsTab(boolean audio) {
        saveMicrophoneSettings();
        this.audioSettingsTab = audio;
        this.hudSettingsTab = false;
        this.settingsScroll = 0;
        this.settingsScrollMax = 0;
        this.draggingBackgroundTransparency = false;
    }

    public boolean microphoneMonitorVisible() { return this.showAudioSettings && this.audioSettingsTab; }

    private void selectHudTab() {
        selectSettingsTab(false);
        this.hudSettingsTab = true;
    }

    private int renderHudControls(GuiGraphicsExtractor ctx, ThemePalette t, int x, int y, int width,
            int top, int bottom, int mouseX, int mouseY) {
        ctx.text(this.font, "HUD", x, y + 2, t.accent(), t.shadowText()); y += 20;
        boolean indicators = dmmessenger.client.ClientHudSettings.voiceIndicators();
        renderLiveVoiceAction(ctx, t, tr("Микрофон и наушники: ", "Microphone and headphones: ") + tr(indicators ? "вкл." : "выкл.", indicators ? "on" : "off"),
                indicators, dmmessenger.client.ClientHudSettings::toggleVoiceIndicators, x, y, width, top, bottom, mouseX, mouseY); y += 27;
        boolean speakers = dmmessenger.client.ClientHudSettings.speakerHeads();
        renderLiveVoiceAction(ctx, t, tr("Участники голоса слева: ", "Voice participants: ") + tr(speakers ? "вкл." : "выкл.", speakers ? "on" : "off"),
                speakers, dmmessenger.client.ClientHudSettings::toggleSpeakerHeads, x, y, width, top, bottom, mouseX, mouseY); y += 27;
        boolean locator = dmmessenger.client.ClientHudSettings.locatorMarkers();
        renderLiveVoiceAction(ctx, t, tr("Головы на полоске поиска: ", "Heads on locator bar: ") + tr(locator ? "вкл." : "выкл.", locator ? "on" : "off"),
                locator, dmmessenger.client.ClientHudSettings::toggleLocatorMarkers, x, y, width, top, bottom, mouseX, mouseY); y += 29;
        String help = dmmessenger.client.ClientHudSettings.serverAllowsHeads()
                ? tr("Сервер разрешает головы игроков на полоске поиска.", "The server allows player heads on the locator bar.")
                : tr("На этом сервере полоска поиска использует обычные метки.", "This server uses normal locator markers.");
        for (FormattedCharSequence line : this.font.split(Component.literal(help + " " + tr(
                "Эти настройки меняют только отображение, не звук.", "These settings only change visuals, not audio.")), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText()); y += 10;
        }
        return y + 8;
    }

    private int renderLiveVoiceControls(GuiGraphicsExtractor ctx, ThemePalette t, int x, int y, int width,
            int top, int bottom, int mouseX, int mouseY) {
        ctx.text(this.font, tr("Живой голос", "Live voice"), x, y + 2, t.accent(), t.shadowText());
        y += 16;
        String status = LiveVoiceClientController.status();
        String localizedStatus = switch (status) {
            case "External voice client" -> tr("Используется установленный голосовой мод", "Using the installed voice mod");
            case "Disconnected" -> tr("Нет подключения", "Disconnected");
            case "Connected" -> tr("Подключено", "Connected");
            case "Waiting for voice server" -> tr("Ожидание голосового сервера", "Waiting for voice server");
            default -> status;
        };
        for (FormattedCharSequence line : this.font.split(Component.literal(localizedStatus), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        if ("External voice client".equals(status)) return y + 14;
        if (LiveVoiceClientController.serverMuted()) {
            for (FormattedCharSequence line : this.font.split(Component.literal(tr(
                    "Микрофон ограничен сервером", "Microphone restricted by the server")), width)) {
                ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
                y += 10;
            }
        }
        y += 5;
        boolean stacked = width < 260;
        int buttonWidth = stacked ? width : (width - 4) / 2;
        renderLiveVoiceAction(ctx, t, tr("Микрофон: ", "Microphone: ")
                        + (LiveVoiceClientController.muted() ? tr("выкл.", "off") : tr("вкл.", "on")),
                !LiveVoiceClientController.muted(), LiveVoiceClientController::toggleMuted,
                x, y, buttonWidth, top, bottom, mouseX, mouseY);
        renderLiveVoiceAction(ctx, t, tr("Звук: ", "Sound: ")
                        + (LiveVoiceClientController.deafened() ? tr("выкл.", "off") : tr("вкл.", "on")),
                !LiveVoiceClientController.deafened(), LiveVoiceClientController::toggleDeafened,
                stacked ? x : x + buttonWidth + 4, stacked ? y + 24 : y,
                buttonWidth, top, bottom, mouseX, mouseY);
        y += stacked ? 51 : 27;
        boolean toggleMode = VoiceAudioEngine.get().liveVoiceToggleMode();
        int modeWidth = (width - 4) / 2;
        renderLiveVoiceAction(ctx, t, tr("Удержание", "Hold to talk"), !toggleMode,
                () -> { if (VoiceAudioEngine.get().liveVoiceToggleMode()) LiveVoiceClientController.toggleMode(); },
                x, y, modeWidth, top, bottom, mouseX, mouseY);
        renderLiveVoiceAction(ctx, t, tr("Переключение", "Toggle mic"), toggleMode,
                () -> { if (!VoiceAudioEngine.get().liveVoiceToggleMode()) LiveVoiceClientController.toggleMode(); },
                x + modeWidth + 4, y, modeWidth, top, bottom, mouseX, mouseY);
        y += 26;
        String help = toggleMode ? tr("Говорите без удержания. Кнопка голоса включает и выключает микрофон.",
                "Talk hands-free. The voice key toggles the microphone.")
                : tr("Говорите, удерживая кнопку голоса.", "Hold the voice key to talk.");
        for (FormattedCharSequence line : this.font.split(Component.literal(help), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        for (FormattedCharSequence line : this.font.split(Component.literal(
                tr("Посмотреть и изменить кнопку: настройки Minecraft → Управление → DM Messenger.",
                        "View or change the voice key: Minecraft Options → Controls → DM Messenger.")), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        y += 12;
        int gain = this.micGainPreview >= 0 ? this.micGainPreview : VoiceAudioEngine.get().liveMicGainPercent();
        ctx.text(this.font, tr("Усиление микрофона: ", "Microphone gain: ") + gain + "%",
                x, y + 2, t.text(), t.shadowText());
        y += 18;
        this.micGainHit = new SliderHit(x, y, width, 14, top, bottom);
        boolean hovered = this.draggingMicGain || this.micGainHit.contains(mouseX, mouseY);
        fillBackground(ctx, x, y + 4, width, 6, t.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y + 4, width, 6, hovered ? t.accent() : t.divider());
        int knobX = x + Math.round((width - 10) * (gain - 50) / 350F);
        fillBackground(ctx, knobX, y, 10, 14, t.accent());
        ChatUiRenderer.drawRoundedBorder(ctx, knobX, y, 10, 14, hovered ? t.accent() : t.divider());
        y += 18;
        ctx.text(this.font, "50%", x, y, t.muted(), t.shadowText());
        ctx.text(this.font, "400%", x + width - this.font.width("400%"), y, t.muted(), t.shadowText());
        y += 12;
        y += 10;
        int threshold = this.micThresholdPreview != null ? this.micThresholdPreview : VoiceAudioEngine.get().liveMicThresholdDb();
        ctx.text(this.font, tr("Порог микрофона: ", "Microphone threshold: ") + threshold + " dBFS",
                x, y + 2, t.text(), t.shadowText());
        y += 18;
        this.micThresholdHit = new SliderHit(x, y, width, 14, top, bottom);
        boolean thresholdHovered = this.draggingMicThreshold || this.micThresholdHit.contains(mouseX, mouseY);
        fillBackground(ctx, x, y + 4, width, 6, t.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y + 4, width, 6, thresholdHovered ? t.accent() : t.divider());
        int thresholdKnob = x + Math.round((width - 10) * (threshold + 60) / 45F);
        fillBackground(ctx, thresholdKnob, y, 10, 14, t.accent());
        ChatUiRenderer.drawRoundedBorder(ctx, thresholdKnob, y, 10, 14, thresholdHovered ? t.accent() : t.divider());
        y += 18;
        ctx.text(this.font, "-60 dB", x, y, t.muted(), t.shadowText());
        ctx.text(this.font, "-15 dB", x + width - this.font.width("-15 dB"), y, t.muted(), t.shadowText());
        y += 14;
        double level = LiveVoiceClientController.microphoneLevelDb();
        boolean available = Double.isFinite(level);
        String levelText = available ? tr("Сейчас: ", "Current level: ")
                + (level < -80 ? "< -80" : Long.toString(Math.round(level))) + " dBFS"
                : LiveVoiceClientController.microphoneMonitorError().isEmpty()
                ? tr("Запуск микрофона…", "Starting microphone…") : tr("Микрофон недоступен", "Microphone unavailable");
        int levelColor = available && level >= threshold ? 0xFF55E878 : t.muted();
        ctx.text(this.font, levelText, x, y, levelColor, t.shadowText());
        y += 14;
        fillBackground(ctx, x, y, width, 7, t.buttonIdle());
        int meterWidth = available ? Math.round((float) Math.max(0, Math.min(1, (level + 60) / 60)) * width) : 0;
        if (meterWidth > 0) ctx.fill(x, y, x + meterWidth, y + 7, levelColor);
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, 7, t.divider());
        int marker = x + Math.round((width - 1) * (threshold + 60) / 60F);
        ctx.fill(marker, y - 2, marker + 1, y + 9, t.accent());
        y += 11;
        ctx.text(this.font, "-60", x, y, t.muted(), t.shadowText());
        ctx.text(this.font, "0 dBFS", x + width - this.font.width("0 dBFS"), y, t.muted(), t.shadowText());
        y += 14;
        String meterHelp = LiveVoiceClientController.transmitting()
                ? tr("Голос передаётся. Средний уровень после обработки и усиления.",
                        "Voice is being sent. Average level after processing and gain.")
                : tr("Передача выключена. Средний уровень после обработки и усиления.",
                        "Transmission is off. Average level after processing and gain.");
        for (FormattedCharSequence line : this.font.split(Component.literal(meterHelp), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        y += 4;
        for (FormattedCharSequence line : this.font.split(Component.literal(tr(
                "Выше порог — меньше тихих звуков. Настраивайте после усиления микрофона.",
                "A higher threshold rejects quieter sounds. Set microphone gain first.")), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        y += 8;
        boolean suppression = VoiceAudioEngine.get().liveNoiseSuppression();
        renderLiveVoiceAction(ctx, t, tr("Шумоподавление: ", "Noise suppression: ")
                        + (suppression ? tr("вкл.", "on") : tr("выкл.", "off")), suppression,
                () -> VoiceAudioEngine.get().setLiveNoiseSuppression(!VoiceAudioEngine.get().liveNoiseSuppression()),
                x, y, width, top, bottom, mouseX, mouseY);
        y += 26;
        for (FormattedCharSequence line : this.font.split(Component.literal(tr(
                "RNNoise уменьшает фон и посторонние шумы. Микрофон остаётся открытым, даже когда передача выключена.",
                "RNNoise reduces background noise. The microphone stays open even when transmission is off.")), width)) {
            ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
            y += 10;
        }
        if (suppression && !LiveVoiceClientController.noiseSuppressionError().isEmpty()) {
            for (FormattedCharSequence line : this.font.split(Component.literal(tr(
                    "RNNoise недоступен. Шумоподавление не применяется; микрофон и порог продолжают работать.",
                    "RNNoise is unavailable. Suppression is bypassed; microphone and threshold still work.")), width)) {
                ctx.text(this.font, line, x, y, 0xFFE6A35C, t.shadowText());
                y += 10;
            }
        }
        return y + 14;
    }

    private void renderLiveVoiceAction(GuiGraphicsExtractor ctx, ThemePalette t, String label, boolean selected,
            Runnable action, int x, int y, int width, int top, int bottom, int mouseX, int mouseY) {
        renderSettingsChoice(ctx, t, clipPlain(label, width - 8), selected, x, y, width, mouseX, mouseY);
        int visibleTop = Math.max(y, top);
        int visibleBottom = Math.min(y + 20, bottom);
        if (visibleBottom > visibleTop) {
            this.liveVoiceHits.add(new SettingsActionHit(action, x, visibleTop, width, visibleBottom - visibleTop));
        }
    }

    private int renderThemeButtons(
            GuiGraphicsExtractor ctx, ThemePalette t, String currentTheme,
            int x, int y, int btnW, int mouseX, int mouseY) {
        String[][] defs = {{"DARK", tr("Тёмная", "Dark")}, {"DUSK", tr("Сумерки", "Dusk")}, {"AMOLED", "AMOLED"},
                {"LIGHT", tr("Белая", "Light")}, {"BRIGHT_LIGHT", tr("Светлая+", "Light+")}};
        for (int index = 0; index < defs.length; index++) {
            String[] def = defs[index];
            int row = index < 3 ? 0 : 1;
            int column = row == 0 ? index : index - 3;
            int width = row == 0 ? btnW : (3 * btnW + 4) / 2;
            int curX = x + column * (width + 4);
            int curY = y + row * 24;
            boolean selected = def[0].equals(currentTheme);
            renderSettingsChoice(ctx, t, def[1], selected, curX, curY, width, mouseX, mouseY);
            this.themeHits.add(new ThemeHit(def[0], curX, curY, width, 20));
        }
        return y + 48;
    }

    private void renderSettingsChoice(GuiGraphicsExtractor ctx, ThemePalette t, String label, boolean selected,
            int x, int y, int width, int mouseX, int mouseY) {
        boolean hovered = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + 20;
        int bg = hovered ? t.dialogHover() : t.buttonIdle();
        int fill = background(bg);
        if ((fill >>> 24) != 0) {
            ChatUiRenderer.fillRoundedRect(ctx, x, y, width, 20, fill);
        }
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, 20, selected ? t.accent() : t.divider());
        int tw = this.font.width(label);
        ctx.text(this.font, label, x + (width - tw) / 2, y + 6,
                t.text(), t.shadowText());
    }

    private int renderDeviceOption(
            GuiGraphicsExtractor ctx, ThemePalette t, boolean isInput, String devValue, String label, boolean selected,
            int x, int y, int w, int mouseX, int mouseY) {
        int h = 20;
        boolean hovered = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        int bg = hovered ? t.dialogHover() : t.buttonIdle();
        fillBackground(ctx, x, y, w, h, bg);
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, w, h, selected ? t.accent() : t.divider());
        String mark = selected ? "✓ " : "• ";
        ctx.text(this.font, clipPlain(mark + label, w - 16), x + 8, y + 6,
                t.text(), t.shadowText());
        this.deviceHits.add(new DeviceHit(isInput, devValue, x, y, w, h));
        return y + h + 4;
    }

    private int renderSampleRates(GuiGraphicsExtractor ctx, ThemePalette t, boolean input, List<Integer> supported,
            int selected, int x, int y, int width, int top, int bottom, int mouseX, int mouseY) {
        ctx.text(this.font, input ? tr("Частота записи:", "Recording sample rate:")
                : tr("Частота воспроизведения:", "Playback sample rate:"), x, y, t.accent(), t.shadowText());
        y += 14;
        List<Integer> options = new ArrayList<>();
        options.add(0);
        options.addAll(supported);
        int buttonWidth = (width - 8) / 3;
        for (int i = 0; i < options.size(); i++) {
            int rate = options.get(i);
            int bx = x + (i % 3) * (buttonWidth + 4);
            int by = y + (i / 3) * 24;
            String label = rate == 0 ? tr("Авто", "Auto") : rate + tr(" Гц", " Hz");
            renderSettingsChoice(ctx, t, label, rate == selected, bx, by, buttonWidth, mouseX, mouseY);
            int visibleTop = Math.max(by, top);
            int visibleBottom = Math.min(by + 20, bottom);
            if (visibleBottom > visibleTop) {
                this.rateHits.add(new RateHit(input, rate, bx, visibleTop, buttonWidth, visibleBottom - visibleTop));
            }
        }
        y += ((options.size() + 2) / 3) * 24;
        String device = input ? VoiceAudioEngine.get().selectedInputDevice() : VoiceAudioEngine.get().selectedOutputDevice();
        String note = supported.isEmpty() ? (device.isEmpty()
                ? tr("Устройство недоступно", "Device unavailable")
                : tr("Выбранное устройство недоступно", "Selected device unavailable"))
                : selected != 0 && !supported.contains(selected)
                ? tr("Сохранённая частота недоступна: используется совместимая", "Saved rate unavailable: using a compatible rate") : "";
        if (!note.isEmpty()) {
            for (FormattedCharSequence line : this.font.split(Component.literal(note), width)) {
                ctx.text(this.font, line, x, y, t.muted(), t.shadowText());
                y += 10;
            }
        }
        return y + 4;
    }

    private void renderLeftList(
            GuiGraphicsExtractor ctx, ThemePalette t, int px, int py, int lw, int ph, int mouseX, int mouseY) {
        ctx.fill(px + 1, py + 51, px + lw, py + ph - 1, background(t.panelBar()));
        var store = ClientMessengerStore.get();
        List<MessengerDialogsPayload.DialogEntry> dialogs = store.dialogs();
        List<MessengerDialogsPayload.PlayerSearchEntry> search = store.searchResults();
        String query = this.searchField != null ? this.searchField.getValue().trim() : "";

        int listTop = py + 52;
        int listBottom = py + ph - 4;
        int rowH = 38;

        ctx.enableScissor(px + 1, listTop, px + lw, listBottom);
        int y = listTop - this.dialogScroll;

        if (!query.isEmpty()) {
            ctx.text(this.font, tr("Найденные игроки", "Found players"), px + 10, y + 4, t.muted(), false);
            y += 16;
            if (search.isEmpty()) {
                ctx.text(this.font, tr("Никого не найдено", "No players found"), px + 10, y + 4, t.muted(), false);
            } else {
                for (var p : search) {
                    if (y + rowH >= listTop && y <= listBottom) {
                        boolean active = p.uuid().equals(store.activePeerUuid());
                        boolean hovered = mouseX >= px + 2 && mouseX <= px + lw - 2
                                && mouseY >= Math.max(listTop, y) && mouseY <= Math.min(listBottom, y + rowH);
                        if (active || hovered) {
                            ctx.fill(px + 2, y + 1, px + lw - 2, y + rowH - 1, active ? background(t.dialogActive()) : background(t.dialogHover()));
                        }
                        drawAvatarWithStatus(ctx, t, p.uuid(), p.name(), p.online(), px + 8, y + 8, 22);
                        Component title = prefixAndName(p.prefix(), p.name());
                        ctx.text(this.font, title, px + 36, y + 9,
                                active ? t.activeText() : t.text(), t.shadowText());
                        ctx.text(this.font, p.online() ? tr("в сети", "online") : tr("не в сети", "offline"),
                                px + 36, y + 20, p.online() ? t.online() : (active ? 0xFFE6F2FC : t.muted()), false);
                    }
                    y += rowH;
                }
            }
            ctx.disableScissor();
            return;
        }

        this.dialogHits.clear();
        if (dialogs.isEmpty()) {
            ctx.centeredText(this.font, tr("Диалогов пока нет", "No dialogs yet"),
                    px + lw / 2, listTop + 40, t.muted());
            ctx.centeredText(this.font, tr("Найдите игрока выше", "Find a player above"),
                    px + lw / 2, listTop + 54, t.muted());
        } else {
            for (var d : dialogs) {
                if (y + rowH >= listTop && y <= listBottom) {
                    this.dialogHits.add(new DialogHitbox(px + 2, Math.max(listTop, y), lw - 4,
                            Math.min(listBottom, y + rowH) - Math.max(listTop, y), d.peerUuid(), d.peerName()));
                    boolean active = d.peerUuid().equals(store.activePeerUuid());
                    boolean hovered = mouseX >= px + 2 && mouseX <= px + lw - 2
                            && mouseY >= Math.max(listTop, y) && mouseY <= Math.min(listBottom, y + rowH);
                    if (active || hovered) {
                        ctx.fill(px + 2, y + 1, px + lw - 2, y + rowH - 1, active ? background(t.dialogActive()) : background(t.dialogHover()));
                    }
                    drawAvatarWithStatus(ctx, t, d.peerUuid(), d.peerName(), d.online(), px + 8, y + 8, 22);

                    String time = TIME_FMT.format(Instant.ofEpochMilli(d.lastMessageAt()));
                    int timeW = this.font.width(time);
                    ctx.text(this.font, time, px + lw - timeW - 8, y + 8,
                            active ? 0xFFE6F2FC : t.muted(), false);

                    Component title = prefixAndName(d.peerPrefix(), ModText.dialogText(d.peerUuid(), d.peerName()));
                    int maxTitleW = lw - 36 - timeW - 14;
                    ctx.text(this.font, clipText(title, maxTitleW), px + 36, y + 8,
                            active ? t.activeText() : t.text(), t.shadowText() && !active);

                    int badgeReserve = d.unreadCount() > 0 ? 22 : 8;
                    Component preview = clipText(ChatFormatter.parseLegacy(ModText.localizePreview(d.lastPreview()),
                            true, true, true, true), lw - 36 - badgeReserve - 4);
                    ctx.text(this.font, preview, px + 36, y + 21,
                            active ? 0xFFE6F2FC : t.muted(), false);

                    if (d.unreadCount() > 0) {
                        String badge = d.unreadCount() > 99 ? "99+" : Integer.toString(d.unreadCount());
                        int bw = this.font.width(badge);
                        int r = Math.max(5, bw / 2 + 3);
                        int cx = px + lw - r - 6;
                        int cy = y + 24;
                        ChatUiRenderer.drawCircle(ctx, cx, cy, r, 0xFFE53935);
                        ctx.text(this.font, badge, cx - bw / 2 + 1, cy - 4, 0xFFFFFFFF, false);
                    }
                }
                y += rowH;
            }
        }
        ctx.disableScissor();

    }

    private void renderRightChat(
            GuiGraphicsExtractor ctx, ThemePalette t, int rx, int py, int rw, int ph, int mouseX, int mouseY) {
        var store = ClientMessengerStore.get();
        String peerUuid = store.activePeerUuid();

        ctx.fill(rx, py + 1, rx + rw - 1, py + 36, background(t.panelBar()));
        ctx.fill(rx, py + 36, rx + rw - 1, py + 37, t.divider());

        renderCloseButton(ctx, t, rx + rw - 27, py + 9, mouseX, mouseY);

        int channelControlsHeight = ClientFallbackMessenger.active() || "general".equals(peerUuid) ? 22 : 0;
        if (channelControlsHeight != 0) {
            ctx.fill(rx, py + 37, rx + rw - 1, py + 59, background(t.panelBar()));
            ctx.fill(rx, py + 58, rx + rw - 1, py + 59, t.divider());
        }
        renderVoiceVolume(ctx, t, rx, py + 37 + channelControlsHeight, rw, mouseX, mouseY);

        if (peerUuid.isEmpty()) {
            String hint = tr("Выберите диалог или найдите игрока слева", "Select a dialog or search on the left");
            int hw = this.font.width(hint) + 20;
            int hx = rx + (rw - hw) / 2;
            int hy = py + ph / 2 - 10;
            fillBackground(ctx, hx, hy, hw, 20, t.datePillBg());
            ctx.text(this.font, hint, rx + (rw - this.font.width(hint)) / 2,
                    hy + 6, t.datePillText(), t.shadowText());
            return;
        }

        drawAvatarWithStatus(ctx, t, peerUuid, store.activePeerName(), store.activePeerOnline(), rx + 10, py + 7, 22);
        Component headerName = prefixAndName(store.activePeerPrefix(), ModText.dialogText(peerUuid, store.activePeerName()));
        int toggleWidth = generalToggleWidth(rw);
        int voiceButtonWidth = rw >= 250 ? 100 : 68;
        int headerWidth = rw - (rw >= 170 ? voiceButtonWidth + 80 : 72);
        if (headerWidth >= 20) {
            ctx.text(this.font, clipText(headerName, headerWidth), rx + 38, py + 8, t.text(), t.shadowText());
            String subtitle = store.activePeerOnline() ? tr("в сети", "online") : tr("не в сети", "offline");
            String voiceStatus = ClientFallbackMessenger.active() ? ClientFallbackMessenger.status(peerUuid) : ClientCallStore.dialogStatus(peerUuid);
            if (!voiceStatus.isEmpty()) subtitle = voiceStatus;
            ctx.text(this.font, clipPlain(subtitle, headerWidth),
                    rx + 38, py + 20, store.activePeerOnline() ? t.read() : t.muted(), false);
        }
        if (ClientFallbackMessenger.active()) {
            ctx.text(this.font, clipPlain(ClientFallbackMessenger.status(peerUuid,
                    this.messageField == null ? "" : this.messageField.getValue().trim()), rw - 20), rx + 10, py + 45, t.muted(), false);
        } else if ("general".equals(peerUuid)) {
            int textX = rx + 14;
            int voiceX = textX + toggleWidth + 4;
            renderGeneralToggle(ctx, t, textX, py + 39, toggleWidth, generalTextGlobal, false, mouseX, mouseY);
            renderGeneralToggle(ctx, t, voiceX, py + 39, toggleWidth, generalVoiceGlobal, true, mouseX, mouseY);
        }
        if (rw >= 170 && !ClientFallbackMessenger.active()) {
            int buttonX = rx + rw - voiceButtonWidth - 36;
            boolean inVoice = ClientCallStore.inDialog(peerUuid);
            boolean channelDialog = dmmessenger.messenger.DialogOrder.isChannelDialog(peerUuid);
            boolean groupEnabled = !peerUuid.startsWith("group:") || ClientGroupsStore.get().voiceAvailability(peerUuid) == VoiceAvailability.ALLOWED;
            boolean enabled = ClientCallStore.supported() && !ClientCallStore.transitionPending()
                    && (inVoice || !ClientCallStore.active() && groupEnabled && (channelDialog || store.activePeerOnline()));
            boolean hover = mouseX >= buttonX && mouseX < buttonX + voiceButtonWidth && mouseY >= py + 10 && mouseY < py + 28;
            fillBackground(ctx, buttonX, py + 10, voiceButtonWidth, 18, enabled && hover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, buttonX, py + 10, voiceButtonWidth, 18, enabled && hover ? t.accent() : t.divider());
            String fullLabel = inVoice ? tr("Выйти из голоса", "Leave voice") : tr("Войти в голос", "Join voice");
            String label = voiceButtonWidth == 100 ? fullLabel : inVoice ? tr("Выйти", "Leave") : tr("Войти", "Join");
            ctx.text(this.font, label, buttonX + (voiceButtonWidth - this.font.width(label)) / 2,
                    py + 15, enabled ? t.text() : t.muted(), t.shadowText());
            if (enabled) this.voiceJoinHit = new SettingsActionHit(() -> ClientCallStore.toggleDialog(peerUuid),
                    buttonX, py + 10, voiceButtonWidth, 18);
            if (hover) ctx.setTooltipForNextFrame(this.font, Component.literal(!enabled && ClientCallStore.active() && !inVoice
                    ? tr("Сначала выйдите из текущего голоса", "Leave the current voice channel first")
                    : !groupEnabled && !inVoice ? tr("Голос группы недоступен", "Group voice is unavailable") : fullLabel), mouseX, mouseY);
        }

        int barTop = py + ph - 32;
        ctx.fill(rx, barTop, rx + rw - 1, py + ph - 1, background(t.panelBar()));
        ctx.fill(rx, barTop, rx + rw - 1, barTop + 1, t.divider());

        VoiceAudioEngine audio = VoiceAudioEngine.get();
        int barY = py + ph - 25;
        if (audio.isRecording()) {
            int elapsedSec = audio.recordingElapsedMs() / 1000;
            String recText = String.format(tr("Запись %d:%02d / 1:00", "Recording %d:%02d / 1:00"), elapsedSec / 60, elapsedSec % 60);
            ChatUiRenderer.drawCircle(ctx, rx + 16, barY + 9, 4, 0xFFE53935);
            ctx.text(this.font, recText, rx + 26, barY + 5, 0xFFE55B5B, t.shadowText());

            int cancelX = rx + rw - 108;
            boolean cancelHover = mouseX >= cancelX && mouseX <= cancelX + 50 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, cancelX, barY, 50, 18, cancelHover ? 0xFF5C2626 : t.buttonIdle());
            ctx.centeredText(this.font, tr("Отмена", "Cancel"), cancelX + 25, barY + 5, cancelHover ? 0xFFFFB4B4 : t.text());

            int stopX = rx + rw - 52;
            boolean stopHover = mouseX >= stopX && mouseX <= stopX + 44 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, stopX, barY, 44, 18, stopHover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, stopX, barY, 44, 18, stopHover ? t.accent() : t.divider());
            ctx.centeredText(this.font, tr("Стоп ■", "Stop ■"), stopX + 22, barY + 5, t.text());
        } else if (audio.isEncoding()) {
            ctx.text(this.font, tr("Обработка записи…", "Processing recording…"),
                    rx + 14, barY + 5, t.muted(), t.shadowText());
        } else if (audio.hasPreview()) {
            boolean previewPlaying = audio.isPlaying(-999L) && !audio.isPaused(-999L);
            int playX = rx + 10;
            boolean playHover = mouseX >= playX && mouseX <= playX + 22 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, playX, barY, 22, 18, playHover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, playX, barY, 22, 18, playHover ? t.accent() : t.divider());
            renderVoicePlaybackIcon(ctx, playX + 11, barY + 9, previewPlaying, false, t.text());

            int progX = playX + 28;
            int progW = Math.max(16, rw - 190);
            audio.prepareWaveform(-999L, audio.previewEncoded());
            renderWaveform(ctx, t, -999L, progX, barY + 1, progW, 16, mouseX, mouseY);
            this.seekHits.add(new VoiceSeekHit(-999L, audio.previewDurationMs(), progX, barY + 1,
                    progW, 16, barY, barY + 18));
            ctx.text(this.font, voiceTime(-999L, audio.previewDurationMs()),
                    progX + progW + 6, barY + 5, t.muted(), false);

            int delX = rx + rw - 58;
            boolean delHover = mouseX >= delX && mouseX <= delX + 22 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, delX, barY, 22, 18, delHover ? 0xFF6B2929 : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, delX, barY, 22, 18, delHover ? 0xFFB84658 : t.divider());
            ctx.centeredText(this.font, "✕", delX + 11, barY + 5, delHover ? 0xFFFFB4B4 : t.text());

            int sendX = rx + rw - 32;
            boolean sendHover = mouseX >= sendX && mouseX <= sendX + 24 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, sendX, barY, 24, 18, sendHover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, sendX, barY, 24, 18, sendHover ? t.accent() : t.divider());
            ctx.centeredText(this.font, "➤", sendX + 12, barY + 5, t.text());
        } else {
            int emojiX = rx + rw - 80;
            TextColorPicker.renderButton(ctx, emojiX - 24, barY, 20, 18, mouseX, mouseY);
            boolean emojiHover = mouseX >= emojiX && mouseX < emojiX + 20 && mouseY >= barY && mouseY < barY + 18;
            fillBackground(ctx, emojiX, barY, 20, 18, emojiHover ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, emojiX, barY, 20, 18,
                    emojiHover || this.emojiPickerOpen ? t.accent() : t.divider());
            ctx.centeredText(this.font, "☺", emojiX + 10, barY + 6, t.text());
            int micX = rx + rw - 56;
            boolean micHover = mouseX >= micX && mouseX <= micX + 20 && mouseY >= barY && mouseY <= barY + 18;
            boolean recordingAllowed = canRecordVoice();
            fillBackground(ctx, micX, barY, 20, 18, micHover && recordingAllowed ? 0xFF4A252A : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, micX, barY, 20, 18,
                    micHover && recordingAllowed ? 0xFFB84658 : t.divider());
            ctx.text(this.font, "🎤", micX + 6, barY + 5,
                    recordingAllowed ? (micHover ? 0xFFFF7A7A : t.text()) : t.muted(), false);
            if (micHover && !recordingAllowed) ctx.setTooltipForNextFrame(this.font, Component.literal(voiceRestrictionHint()), mouseX, mouseY);

            int sendX = rx + rw - 32;
            boolean canSend = this.messageField != null && !this.messageField.getValue().trim().isEmpty()
                    && (!ClientFallbackMessenger.active() || ClientFallbackMessenger.canSendText(peerUuid,
                            this.messageField.getValue().trim()));
            boolean sendHover = mouseX >= sendX && mouseX <= sendX + 24 && mouseY >= barY && mouseY <= barY + 18;
            fillBackground(ctx, sendX, barY, 24, 18,
                    sendHover && canSend ? t.dialogHover() : t.buttonIdle());
            ChatUiRenderer.drawRoundedBorder(ctx, sendX, barY, 24, 18, sendHover ? t.accent() : t.divider());
            ctx.text(this.font, "➤", sendX + 9, barY + 5,
                    canSend ? t.text() : t.muted(), false);
        }

        int chatTop = py + 60 + channelControlsHeight;
        Component inputPreview = !ClientFallbackMessenger.active() && !audio.isRecording() && !audio.isEncoding() && !audio.hasPreview() && this.messageField != null
                ? InputPreview.formatted(this.messageField.getValue()) : null;
        int previewHeight = InputPreview.height(this.font, inputPreview, rw - 16);
        int chatBottom = barTop - 2 - previewHeight;
        InputPreview.render(ctx, this.font, inputPreview, rx + 8, chatBottom, rw - 16);
        int maxBubbleW = Math.max(120, (int) (rw * 0.66));

        List<MessengerHistoryPayload.MessageEntry> msgs = store.messages();
        List<RenderedBubble> bubbles = new ArrayList<>(msgs.size());
        int totalH = 10;
        LocalDate prevDate = null;
        for (var m : msgs) {
            LocalDate date = Instant.ofEpochMilli(m.createdAt()).atZone(ZoneId.systemDefault()).toLocalDate();
            String dateHeader = !date.equals(prevDate) ? DATE_FMT.format(Instant.ofEpochMilli(m.createdAt())) : null;
            prevDate = date;
            if (dateHeader != null) totalH += 22;

            Component parsed = ClientFallbackMessenger.active() ? ClientFallbackMessenger.messageComponent(m) : ChatFormatter.parseLegacy(m.body(), true, true, true, true);
            List<FormattedCharSequence> lines = this.font.split(parsed, maxBubbleW - 18);
            if (lines.isEmpty()) lines = List.of(Component.empty().getVisualOrderText());

            int textW = 0;
            for (FormattedCharSequence line : lines) {
                textW = Math.max(textW, this.font.width(line));
            }
            String meta = TIME_FMT.format(Instant.ofEpochMilli(m.createdAt()))
                    + (m.outgoing() ? ClientFallbackMessenger.active()
                            ? tr(" · команда отправлена", " · command sent") : (m.read() ? " ✓✓" : " ✓") : "");
            int metaW = this.font.width(meta);
            int bw;
            int bh;
            if (m.voiceId() > 0) {
                bw = Math.min(rw - 24, Math.max(190, (int) (rw * 0.66)));
                bh = VOICE_BUBBLE_HEIGHT;
            } else {
                bw = Math.max(textW + 16, metaW + 18);
                bh = lines.size() * 10 + 18;
            }
            bubbles.add(new RenderedBubble(m, dateHeader, lines, meta, bw, bh));
            totalH += bh + 6;
        }
        if (store.hasMoreHistory()) totalH += 22;
        this.voiceHits.clear();
        this.messageHits.clear();

        int viewH = chatBottom - chatTop;
        int maxScroll = Math.max(0, totalH - viewH);
        this.chatScroll = Math.max(0, Math.min(this.chatScroll, maxScroll));

        if (store.hasMoreHistory() && maxScroll > 0 && this.chatScroll >= maxScroll - 8 && !msgs.isEmpty()) {
            long firstId = msgs.getFirst().id();
            if (!this.loadingOlder && firstId != this.lastLoadedBeforeId) {
                this.loadingOlder = true;
                this.lastLoadedBeforeId = firstId;
                sendAction("LOAD_HISTORY", peerUuid, firstId, "");
            }
        }

        ctx.enableScissor(rx + 1, chatTop, rx + rw - 1, chatBottom);
        int curY = chatBottom - totalH + this.chatScroll + 6;
        if (totalH < viewH) {
            curY = chatBottom - totalH + 6;
        }

        if (store.hasMoreHistory()) {
            ctx.text(this.font, tr("Загрузка ранних сообщений...", "Loading earlier messages..."),
                    rx + (rw - this.font.width(tr("Загрузка ранних сообщений...", "Loading earlier messages..."))) / 2,
                    curY + 4, t.muted(), false);
            curY += 22;
        }

        for (RenderedBubble b : bubbles) {
            if (b.dateHeader() != null) {
                if (curY + 18 >= chatTop && curY <= chatBottom) {
                    int dw = this.font.width(b.dateHeader()) + 14;
                    int dx = rx + (rw - dw) / 2;
                    fillBackground(ctx, dx, curY + 2, dw, 14, t.datePillBg());
                    ctx.text(this.font, b.dateHeader(),
                            rx + (rw - this.font.width(b.dateHeader())) / 2,
                            curY + 5, t.datePillText(), t.shadowText());
                }
                curY += 22;
            }
            if (curY + b.h() >= chatTop && curY <= chatBottom) {
                boolean out = b.entry().outgoing();
                int bx = out ? (rx + rw - b.w() - 12) : (rx + 12);
                int bg = out ? t.bubbleOut() : t.bubbleIn();
                int border = out ? t.bubbleOutBorder() : t.bubbleInBorder();
                fillBackground(ctx, bx, curY, b.w(), b.h(), bg);
                ChatUiRenderer.drawRoundedBorder(ctx, bx, curY, b.w(), b.h(), border);
                this.messageHits.add(new MessageHitbox(bx, curY, b.w(), b.h(), b.entry().id(), out));

                long vId = b.entry().voiceId();
                if (vId > 0) {
                    String selfName = this.minecraft != null && this.minecraft.player != null
                            ? this.minecraft.player.getGameProfile().name() : "";
                    String author = VoiceMessageAuthor.resolve(b.entry().body(), out, peerUuid, store.activePeerName(), selfName);
                    if (author.isEmpty()) author = tr("Неизвестный автор", "Unknown sender");
                    ctx.text(this.font, clipText(Component.literal(author), b.w() - 16),
                            bx + 8, curY + 6, t.accent(), t.shadowText());
                    int btnX = bx + 8;
                    int btnY = curY + 21;
                    boolean btnHover = mouseX >= btnX && mouseX <= btnX + 20 && mouseY >= btnY && mouseY <= btnY + 18;
                    boolean activePlay = audio.isPlaying(vId) && !audio.isPaused(vId);
                    boolean pending = audio.isPending(vId);
                    fillBackground(ctx, btnX, btnY, 20, 18, btnHover ? t.dialogHover() : t.buttonIdle());
                    ChatUiRenderer.drawRoundedBorder(ctx, btnX, btnY, 20, 18, btnHover ? t.accent() : t.divider());
                    renderVoicePlaybackIcon(ctx, btnX + 10, btnY + 9, activePlay, pending, t.text());
                    this.voiceHits.add(new VoiceBubbleHit(vId, btnX, Math.max(btnY, chatTop), 20,
                            Math.max(0, Math.min(btnY + 18, chatBottom) - Math.max(btnY, chatTop))));

                    int barX = btnX + 26;
                    int barW = b.w() - 42;
                    prepareVisibleWaveform(vId);
                    renderWaveform(ctx, t, vId, barX, curY + 20, barW, 20, mouseX, mouseY);
                    this.seekHits.add(new VoiceSeekHit(vId, b.entry().voiceDurationMs(), barX, curY + 20,
                            barW, 20, chatTop, chatBottom));
                    ctx.text(this.font, voiceTime(vId, b.entry().voiceDurationMs()),
                            barX, curY + 47, t.muted(), false);
                } else {
                    int ly = curY + 6;
                    for (FormattedCharSequence line : b.lines()) {
                        ctx.text(this.font, line, bx + 8, ly, t.text(), t.shadowText());
                        ly += 10;
                    }
                }
                int metaW = this.font.width(b.meta());
                int metaColor = out && b.entry().read() ? t.read() : t.muted();
                ctx.text(this.font, b.meta(), bx + b.w() - metaW - 7, curY + b.h() - 11, metaColor, false);
            }
            curY += b.h() + 6;
        }
        ctx.disableScissor();

    }

    private record RenderedBubble(
            MessengerHistoryPayload.MessageEntry entry,
            String dateHeader,
            List<FormattedCharSequence> lines,
            String meta,
            int w,
            int h
    ) {
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (this.textColorPicker.isOpen()) return this.textColorPicker.mouseClicked(event, doubleClick);
        if (this.emojiPickerOpen) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                String glyph = this.emojiPicker.glyphAt(mouseX, mouseY);
                if (glyph != null && this.messageField != null) {
                    this.messageField.insertText(glyph);
                    this.setFocused(this.messageField);
                    playClick();
                    return true;
                }
            }
            this.emojiPickerOpen = false;
            return true;
        }
        if (!this.confirmDialogId.isEmpty()) {
            if (button != InputConstants.MOUSE_BUTTON_LEFT) return true;
            int mw = 230;
            int mh = 80;
            int mx = (this.width - mw) / 2;
            int my = (this.height - mh) / 2;
            if (mouseX >= mx + 20 && mouseX <= mx + 106 && mouseY >= my + 46 && mouseY <= my + 66) {
                playClick();
                sendAction(this.confirmDialogAction, this.confirmDialogId, 0L, "");
                if ("DELETE_DIALOG".equals(this.confirmDialogAction)) {
                    ClientMessengerStore.get().removeDialogLocally(this.confirmDialogId);
                } else if (this.confirmDialogId.equals(ClientMessengerStore.get().activePeerUuid())) {
                    ClientMessengerStore.get().clearActiveMessagesLocally();
                }
                this.confirmDialogId = "";
                this.confirmDialogAction = "";
                this.confirmDialogName = "";
                return true;
            }
            if (mouseX >= mx + mw - 106 && mouseX <= mx + mw - 20 && mouseY >= my + 46 && mouseY <= my + 66) {
                playClick();
                this.confirmDialogId = "";
                this.confirmDialogAction = "";
                this.confirmDialogName = "";
                return true;
            }
            return true;
        }

        if (this.ctxMenuOpen) {
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                PopupBox box = contextMenuBox();
                int mw = box.width(), mh = box.height(), mx = box.x(), my = box.y();
                int itemH = 18, count = contextMenuCount();
                if (mouseX >= mx && mouseX <= mx + mw && mouseY >= my && mouseY <= my + mh) {
                    playClick();
                    if (mouseY < my + 3 + itemH) {
                        if (this.ctxMenuIsDialog) {
                            this.confirmDialogAction = "CLEAR_HISTORY";
                            this.confirmDialogId = this.ctxDialogId;
                            this.confirmDialogName = this.ctxDialogName;
                        } else {
                            String active = ClientMessengerStore.get().activePeerUuid();
                            sendAction("DELETE_MSG_ME", active, this.ctxMessageId, "");
                            ClientMessengerStore.get().removeMessageLocally(this.ctxMessageId);
                        }
                    } else if (count == 2) {
                        if (this.ctxMenuIsDialog) {
                            this.confirmDialogAction = "DELETE_DIALOG";
                            this.confirmDialogId = this.ctxDialogId;
                            this.confirmDialogName = this.ctxDialogName;
                        } else {
                            String active = ClientMessengerStore.get().activePeerUuid();
                            sendAction("DELETE_MSG_ALL", active, this.ctxMessageId, "");
                            ClientMessengerStore.get().removeMessageLocally(this.ctxMessageId);
                        }
                    }
                    this.ctxMenuOpen = false;
                    return true;
                }
            }
            this.ctxMenuOpen = false;
            return true;
        }

        if (button == InputConstants.MOUSE_BUTTON_RIGHT) {
            for (MessageHitbox mh : this.messageHits) {
                if (mouseX >= mh.x() && mouseX <= mh.x() + mh.w() && mouseY >= mh.y() && mouseY <= mh.y() + mh.h()) {
                    this.ctxMenuOpen = true;
                    this.ctxMenuIsDialog = false;
                    this.ctxMenuX = (int) mouseX;
                    this.ctxMenuY = (int) mouseY;
                    this.ctxMessageId = mh.messageId();
                    this.ctxMessageOutgoing = mh.outgoing();
                    return true;
                }
            }
            for (DialogHitbox dh : this.dialogHits) {
                if (mouseX >= dh.x() && mouseX <= dh.x() + dh.w() && mouseY >= dh.y() && mouseY <= dh.y() + dh.h()) {
                    this.ctxMenuOpen = true;
                    this.ctxMenuIsDialog = true;
                    this.ctxMenuX = (int) mouseX;
                    this.ctxMenuY = (int) mouseY;
                    this.ctxDialogId = dh.dialogId();
                    this.ctxDialogName = dh.dialogName();
                    return true;
                }
            }
        }

        if (button == InputConstants.MOUSE_BUTTON_LEFT) {
            int px = panelX();
            int py = panelY();
            int pw = panelW();
            int ph = panelH();
            int lw = leftW(pw);
            int rx = px + lw + 1;
            int rw = pw - lw - 1;

            if (this.voiceLeaveHit != null && this.voiceLeaveHit.contains(mouseX, mouseY)) {
                playClick(); this.voiceLeaveHit.action().run(); return true;
            }
            if (this.voiceJoinHit != null && this.voiceJoinHit.contains(mouseX, mouseY)) {
                playClick(); this.voiceJoinHit.action().run(); return true;
            }

            if (Math.abs(mouseX - (px + lw)) <= 4 && mouseY >= py + 36 && mouseY <= py + ph - 2) {
                this.draggingDivider = true;
                this.dividerDragOffset = px + lw - mouseX;
                return true;
            }

            int gearX = px + lw - 22;
            int gearY = py + 7;
            if (mouseX >= gearX && mouseX <= gearX + 16 && mouseY >= gearY && mouseY <= gearY + 14) {
                playClick();
                this.showAudioSettings = !this.showAudioSettings;
                this.draggingSeek = null;
                this.settingsScroll = 0;
                return true;
            }

            int closeX = rx + rw - 27;
            int closeY = py + 9;
            if (mouseX >= closeX && mouseX < closeX + 18 && mouseY >= closeY && mouseY < closeY + 18) {
                playClick();
                if (this.showAudioSettings) {
                    this.showAudioSettings = false;
                } else {
                    this.onClose();
                }
                return true;
            }

            if (!this.showAudioSettings && this.volumeHit != null && this.volumeHit.contains(mouseX, mouseY)) {
                this.draggingVolume = true;
                updateVolumePreview(mouseX);
                playClick();
                return true;
            }
            if (this.showAudioSettings && mouseX > px + lw) {
                for (SettingsActionHit hit : this.settingsTabHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        hit.action().run();
                        return true;
                    }
                }
                if (mouseY < py + 72 || mouseY >= py + ph - 10) return true;
                if (this.micGainHit != null && this.micGainHit.contains(mouseX, mouseY)) {
                    this.draggingMicGain = true;
                    updateMicGainPreview(mouseX);
                    return true;
                }
                if (this.micThresholdHit != null && this.micThresholdHit.contains(mouseX, mouseY)) {
                    this.draggingMicThreshold = true;
                    updateMicThresholdPreview(mouseX);
                    return true;
                }
                for (SettingsActionHit hit : this.liveVoiceHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        hit.action().run();
                        return true;
                    }
                }
                if (this.transparencyHit != null && this.transparencyHit.contains(mouseX, mouseY)) {
                    this.draggingBackgroundTransparency = true;
                    updateTransparencyPreview(mouseX);
                    playClick();
                    return true;
                }
                for (ThemeHit hit : this.themeHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        VoiceAudioEngine.get().setSelectedTheme(hit.themeId());
                        return true;
                    }
                }
                for (ThemeHit hit : this.languageHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        VoiceAudioEngine.get().setSelectedLanguage(hit.themeId());
                        dmmessenger.client.ClientTabStore.get().refreshLanguage();
                        this.searchField.setHint(Component.literal(tr("Поиск игрока...", "Search player...")));
                        this.messageField.setHint(Component.literal(tr("Написать сообщение...", "Write a message...")));
                        return true;
                    }
                }
                for (RateHit hit : this.rateHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        if (hit.input()) VoiceAudioEngine.get().setInputSampleRate(hit.rate());
                        else VoiceAudioEngine.get().setOutputSampleRate(hit.rate());
                        return true;
                    }
                }
                for (DeviceHit hit : this.deviceHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        if (hit.isInput()) VoiceAudioEngine.get().setSelectedInputDevice(hit.deviceName());
                        else VoiceAudioEngine.get().setSelectedOutputDevice(hit.deviceName());
                        return true;
                    }
                }
                return true;
            }

            // Voice & text input bar controls
            if (!this.showAudioSettings && !ClientMessengerStore.get().activePeerUuid().isEmpty()) {
                if (!ClientFallbackMessenger.active() && "general".equals(ClientMessengerStore.get().activePeerUuid())
                        && mouseY >= py + 39 && mouseY < py + 57) {
                    int toggleWidth = generalToggleWidth(rw);
                    int textX = rx + 14;
                    int voiceX = textX + toggleWidth + 4;
                    if (mouseX >= textX && mouseX < textX + toggleWidth) {
                        playClick();
                        this.generalTextGlobal = !this.generalTextGlobal;
                        return true;
                    }
                    if (mouseX >= voiceX && mouseX < voiceX + toggleWidth) {
                        playClick();
                        this.generalVoiceGlobal = !this.generalVoiceGlobal;
                        onVoiceAvailabilityChanged();
                        return true;
                    }
                }
                for (VoiceSeekHit hit : this.seekHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        this.draggingSeek = hit;
                        VoiceAudioEngine audio = VoiceAudioEngine.get();
                        this.resumeAfterSeek = audio.isPlaying(hit.voiceId()) && !audio.isPaused(hit.voiceId());
                        this.seekPreview = hit.fraction(mouseX);
                        return true;
                    }
                }
                for (VoiceBubbleHit hit : this.voiceHits) {
                    if (hit.contains(mouseX, mouseY)) {
                        playClick();
                        requestVoicePlayback(hit.voiceId(), null);
                        return true;
                    }
                }

                VoiceAudioEngine audio = VoiceAudioEngine.get();
                int barY = py + ph - 25;
                if (audio.isRecording()) {
                    int cancelX = rx + rw - 108;
                    if (mouseX >= cancelX && mouseX <= cancelX + 50 && mouseY >= barY && mouseY <= barY + 18) {
                        playClick();
                        audio.cancelRecording();
                        return true;
                    }
                    int stopX = rx + rw - 52;
                    if (mouseX >= stopX && mouseX <= stopX + 44 && mouseY >= barY && mouseY <= barY + 18) {
                        playClick();
                        audio.stopRecording();
                        return true;
                    }
                } else if (audio.isEncoding()) {
                    return true;
                } else if (audio.hasPreview()) {
                    int playX = rx + 10;
                    if (mouseX >= playX && mouseX <= playX + 22 && mouseY >= barY && mouseY <= barY + 18) {
                        playClick();
                        audio.play(-999L, audio.previewEncoded());
                        return true;
                    }
                    int delX = rx + rw - 58;
                    if (mouseX >= delX && mouseX <= delX + 22 && mouseY >= barY && mouseY <= barY + 18) {
                        playClick();
                        audio.clearPreview();
                        return true;
                    }
                    int sendX = rx + rw - 32;
                    if (mouseX >= sendX && mouseX <= sendX + 24 && mouseY >= barY && mouseY <= barY + 18) {
                        playClick();
                        String peer = ClientMessengerStore.get().activePeerUuid();
                        if (!peer.isEmpty() && canRecordVoice()) {
                            ClientTransport.send(new VoiceSendPayload(
                                    "general".equals(peer) ? (generalVoiceGlobal ? "general:global" : "general:local") : peer,
                                    audio.previewDurationMs(), audio.previewEncoded()));
                        }
                        audio.clearPreview();
                        return true;
                    }
                } else {
                    int emojiX = rx + rw - 80;
                    if (mouseX >= emojiX - 24 && mouseX < emojiX - 4 && mouseY >= barY && mouseY < barY + 18) {
                        if (this.messageField != null) {
                            this.setFocused(this.messageField);
                            this.textColorPicker.open(this.font, this.messageField, 500, false);
                        }
                        playClick();
                        return true;
                    }
                    if (mouseX >= emojiX && mouseX < emojiX + 20 && mouseY >= barY && mouseY < barY + 18) {
                        this.emojiPickerOpen = true;
                        playClick();
                        return true;
                    }
                    int micX = rx + rw - 56;
                    if (mouseX >= micX && mouseX <= micX + 20 && mouseY >= barY && mouseY <= barY + 18) {
                        refreshVoiceAvailability();
                        if (!canRecordVoice()) return true;
                        playClick();
                        if (!audio.startRecording(60) && this.minecraft != null && this.minecraft.player != null) {
                            this.minecraft.player.sendOverlayMessage(Component.literal(audio.lastError()));
                        }
                        return true;
                    }
                    int sendX = rx + rw - 32;
                    if (mouseX >= sendX && mouseX <= sendX + 24 && mouseY >= barY && mouseY <= barY + 18) {
                        sendCurrentMessage();
                        return true;
                    }
                }
            }

            // Left panel dialog / search click
            int listTop = py + 52;
            int listBottom = py + ph - 4;
            if (mouseX >= px + 2 && mouseX <= px + lw - 2 && mouseY >= listTop && mouseY <= listBottom) {
                var store = ClientMessengerStore.get();
                String query = this.searchField != null ? this.searchField.getValue().trim() : "";
                int rowH = 38;
                int y = listTop - this.dialogScroll;
                if (!query.isEmpty()) {
                    y += 16;
                    for (var p : store.searchResults()) {
                        if (mouseY >= y && mouseY <= y + rowH) {
                            openPeer(p.uuid(), p.name());
                            return true;
                        }
                        y += rowH;
                    }
                } else {
                    for (var d : store.dialogs()) {
                        if (mouseY >= y && mouseY <= y + rowH) {
                            openPeer(d.peerUuid(), d.peerName());
                            return true;
                        }
                        y += rowH;
                    }
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (this.ctxMenuOpen || !this.confirmDialogId.isEmpty()) return true;
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingMicThreshold) { updateMicThresholdPreview(mouseX); return true; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingMicGain) { updateMicGainPreview(mouseX); return true; }
        if (this.textColorPicker.isOpen()) return this.textColorPicker.mouseDragged(event, deltaX, deltaY);
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingSeek != null) {
            this.seekPreview = this.draggingSeek.fraction(mouseX);
            return true;
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingVolume) {
            updateVolumePreview(mouseX);
            return true;
        }
        if (this.draggingBackgroundTransparency && button == InputConstants.MOUSE_BUTTON_LEFT) {
            updateTransparencyPreview(mouseX);
            return true;
        }
        if (this.draggingDivider && button == InputConstants.MOUSE_BUTTON_LEFT) {
            this.sidebarWidth = clampSidebarWidth((int) Math.round(mouseX + this.dividerDragOffset - panelX()), panelW());
            if (this.searchField != null) this.searchField.setWidth(this.sidebarWidth - 20);
            if (this.messageField != null) {
                this.messageField.setX(panelX() + this.sidebarWidth + 10);
                this.messageField.setWidth(panelW() - this.sidebarWidth - 122);
            }
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        double mouseX = event.x(), mouseY = event.y();
        int button = event.button();
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingMicThreshold) { saveMicrophoneSettings(); return true; }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingMicGain) { saveMicrophoneSettings(); return true; }
        if (this.textColorPicker.isOpen()) return true;
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingSeek != null) {
            VoiceSeekHit hit = this.draggingSeek;
            float fraction = hit.fraction(mouseX);
            this.draggingSeek = null;
            requestVoicePlayback(hit.voiceId(), fraction);
            return true;
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.draggingVolume) {
            updateVolumePreview(mouseX);
            VoiceAudioEngine.get().setOutputVolume(this.volumePreview);
            this.volumePreview = -1;
            this.draggingVolume = false;
            return true;
        }
        if (this.draggingBackgroundTransparency && button == InputConstants.MOUSE_BUTTON_LEFT) {
            updateTransparencyPreview(mouseX);
            VoiceAudioEngine.get().setMessengerBackgroundTransparency(this.transparencyPreview);
            this.transparencyPreview = -1;
            this.draggingBackgroundTransparency = false;
            return true;
        }
        if (this.draggingDivider && button == InputConstants.MOUSE_BUTTON_LEFT) {
            this.draggingDivider = false;
            VoiceAudioEngine.get().setMessengerSidebarWidth(this.sidebarWidth);
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (this.ctxMenuOpen || !this.confirmDialogId.isEmpty() || this.textColorPicker.isOpen()
                || this.emojiPickerOpen || this.draggingSeek != null || this.draggingVolume) return true;
        if (verticalAmount != 0) {
            int px = panelX();
            int lw = leftW(panelW());
            if (mouseX >= px && mouseX <= px + lw) {
                int count = ClientMessengerStore.get().dialogs().size();
                int max = Math.max(0, count * 38 - (panelH() - 56));
                this.dialogScroll = Math.max(0, Math.min(max, this.dialogScroll - (int) (verticalAmount * 24)));
                return true;
            } else if (mouseX > px + lw) {
                if (this.showAudioSettings) {
                    this.settingsScroll = Math.max(0, Math.min(this.settingsScrollMax,
                            this.settingsScroll - (int) (verticalAmount * 20)));
                } else {
                    this.chatScroll = Math.max(0, this.chatScroll + (int) (verticalAmount * 24));
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int keyCode = event.key(), scanCode = event.keycode(), modifiers = event.modifiers();
        if (this.ctxMenuOpen || !this.confirmDialogId.isEmpty()) {
            if (keyCode == InputConstants.KEY_ESCAPE) {
                this.ctxMenuOpen = false;
                this.confirmDialogId = "";
                this.confirmDialogAction = "";
                this.confirmDialogName = "";
            }
            return true;
        }
        if (this.textColorPicker.isOpen()) return this.textColorPicker.keyPressed(event);
        if (keyCode == InputConstants.KEY_ESCAPE && this.emojiPickerOpen) {
            this.emojiPickerOpen = false;
            return true;
        }
        if (keyCode == InputConstants.KEY_ESCAPE && this.showAudioSettings) {
            saveMicrophoneSettings();
            this.showAudioSettings = false;
            return true;
        }
        if ((keyCode == InputConstants.KEY_RETURN || keyCode == InputConstants.KEY_NUMPADENTER)
                && !this.showAudioSettings && this.messageField != null && this.messageField.isFocused()) {
            sendCurrentMessage();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void removed() {
        saveMicrophoneSettings();
        this.textColorPicker.close();
        if (this.volumePreview >= 0) VoiceAudioEngine.get().setOutputVolume(this.volumePreview);
        this.draggingSeek = null;
        VoiceAudioEngine.get().cancelRecording();
        VoiceAudioEngine.get().stopPlayback();
        super.removed();
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (this.ctxMenuOpen || !this.confirmDialogId.isEmpty()) return true;
        if (this.textColorPicker.isOpen()) return this.textColorPicker.charTyped(event);
        return super.charTyped(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void openPeer(String uuid, String name) {
        saveMicrophoneSettings();
        boolean changedPeer = !uuid.equals(ClientMessengerStore.get().activePeerUuid());
        playClick();
        this.emojiPickerOpen = false;
        this.draggingSeek = null;
        this.showAudioSettings = false;
        this.draggingBackgroundTransparency = false;
        this.draggingVolume = false;
        this.textColorPicker.close();
        this.loadingOlder = false;
        this.lastLoadedBeforeId = -1L;
        ClientMessengerStore.get().selectPeer(uuid, name);
        if (changedPeer) {
            VoiceAudioEngine.get().cancelRecording();
            this.voiceDetailsPeer = "";
        }
        refreshVoiceAvailability();
        sendAction("LOAD_HISTORY", uuid, 0L, "");
        if (this.messageField != null) {
            this.setFocused(this.messageField);
        }
    }

    private void refreshVoiceAvailability() {
        String peer = ClientMessengerStore.get().activePeerUuid();
        boolean changed = !peer.equals(this.voiceDetailsPeer);
        long now = System.nanoTime();
        if (peer.startsWith("group:") && ClientTransport.canSend(GroupActionPayload.ID)
                && (changed || (ClientGroupsStore.get().voiceAvailability(peer) == VoiceAvailability.UNKNOWN
                        && now >= this.voiceDetailsRetryAt))) {
            try {
                long id = Long.parseLong(peer.substring(6));
                if (id > 0) {
                    ClientGroupsStore.get().expectVoiceDetails(id);
                    ClientTransport.send(new GroupActionPayload("GET_DETAILS", id, "", ""));
                    this.voiceDetailsRetryAt = now + 5_000_000_000L;
                }
            } catch (NumberFormatException ignored) { }
        }
        this.voiceDetailsPeer = peer;
        onVoiceAvailabilityChanged();
    }

    public void onVoiceAvailabilityChanged() {
        if (!canRecordVoice()) {
            VoiceAudioEngine audio = VoiceAudioEngine.get();
            if (audio.isRecording() || audio.isEncoding() || audio.hasPreview()) audio.cancelRecording();
        }
    }

    private boolean canRecordVoice() {
        String peer = ClientMessengerStore.get().activePeerUuid();
        return !peer.isEmpty() && ClientTransport.canSend(VoiceSendPayload.ID)
                && voiceAvailability(peer) == VoiceAvailability.ALLOWED;
    }

    private VoiceAvailability voiceAvailability(String peer) {
        VoiceAvailability channel = ClientVoiceAvailabilityStore.get().channelAvailability(peer, generalVoiceGlobal,
                ClientTransport.supportsVoiceAvailability());
        return channel == VoiceAvailability.ALLOWED ? ClientGroupsStore.get().voiceAvailability(peer) : channel;
    }

    private String voiceRestrictionHint() {
        if (ClientFallbackMessenger.active()) return tr("Голосовые сообщения требуют DM Messenger на сервере",
                "Recorded voice messages require DM Messenger on the server");
        String peer = ClientMessengerStore.get().activePeerUuid();
        return switch (voiceAvailability(peer)) {
            case DISABLED -> peer.startsWith("group:")
                    ? tr("Голосовые сообщения в этой группе отключены", "Voice messages are disabled in this group")
                    : tr("Голосовые сообщения в этом канале отключены", "Voice messages are disabled in this channel");
            case UNKNOWN -> tr("Проверяем доступность голосовых…", "Checking voice message availability…");
            case ALLOWED -> tr("Голосовые сообщения недоступны", "Voice messages are unavailable");
        };
    }

    private static int generalToggleWidth(int rightWidth) {
        return Math.min(88, Math.max(40, (rightWidth - 32) / 2));
    }

    private void renderGeneralToggle(GuiGraphicsExtractor ctx, ThemePalette t, int x, int y, int width,
            boolean global, boolean voice, int mouseX, int mouseY) {
        boolean hovered = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + 18;
        fillBackground(ctx, x, y, width, 18, hovered ? t.dialogHover() : t.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y, width, 18, hovered ? t.accent() : t.divider());
        String kind = width < 82 ? (voice ? tr("ГС", "VM") : tr("Т", "T"))
                : (voice ? tr("ГС", "Msg") : tr("Текст", "Text"));
        String channel = global ? tr("глоб.", "global") : tr("лок.", "local");
        ctx.centeredText(this.font, clipPlain(kind + ": " + channel, width - 8), x + width / 2, y + 5, t.text());
        if (hovered) ctx.setTooltipForNextFrame(this.font, Component.literal((voice ? tr("Голосовые сообщения", "Voice messages")
                : tr("Текстовые сообщения", "Text messages")) + ": " + (global ? tr("глобальные", "global") : tr("локальные", "local"))), mouseX, mouseY);
    }

    private void sendCurrentMessage() {
        if (this.messageField == null) return;
        String peer = ClientMessengerStore.get().activePeerUuid();
        String text = this.messageField.getValue().trim();
        if (peer.isEmpty() || text.isEmpty()) return;
        if (ClientFallbackMessenger.active()) {
            if (ClientFallbackMessenger.sendText(peer, text)) { playClick(); this.messageField.setValue(""); }
            return;
        }
        playClick();
        this.messageField.setValue("");
        String target = "general".equals(peer) ? (generalTextGlobal ? "general:global" : "general:local") : peer;
        sendAction("SEND_TEXT", target, 0L, text);
    }

    private void drawAvatarWithStatus(
            GuiGraphicsExtractor ctx, ThemePalette t, String uuidStr, String name, boolean online, int x, int y, int size) {
        PlayerSkin skin = resolveSkin(uuidStr);
        PlayerFaceExtractor.extractRenderState(ctx, skin, x, y, size);
        if (online) {
            int cx = x + size - 3;
            int cy = y + size - 3;
            ChatUiRenderer.drawCircle(ctx, cx, cy, 4, t.bgDark());
            ChatUiRenderer.drawCircle(ctx, cx, cy, 3, t.online());
        }
    }

    private PlayerSkin resolveSkin(String uuidStr) {
        try {
            UUID uuid = UUID.fromString(uuidStr);
            if (this.minecraft != null && this.minecraft.getConnection() != null) {
                PlayerInfo entry = this.minecraft.getConnection().getPlayerInfo(uuid);
                if (entry != null) {
                    return entry.getSkin();
                }
            }
            return DefaultPlayerSkin.get(uuid);
        } catch (IllegalArgumentException e) {
            return DefaultPlayerSkin.get(new UUID(0L, 0L));
        }
    }

    private static Component prefixAndName(String prefix, String name) {
        return prefixAndName(prefix, Component.literal(name));
    }

    private static Component prefixAndName(String prefix, Component name) {
        if (prefix == null || prefix.isBlank()) {
            return name;
        }
        return ChatFormatter.parseLegacy(prefix, true, true, true, true)
                .append(name);
    }

    private Component clipText(Component text, int maxWidth) {
        return ChatUiRenderer.clipText(this.font, text, maxWidth);
    }

    private String clipPlain(String s, int maxWidth) {
        if (s == null) return "";
        if (this.font.width(s) <= maxWidth) return s;
        String trimmed = this.font.plainSubstrByWidth(s, Math.max(8, maxWidth - 8));
        return trimmed + "...";
    }

    private void playClick() {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    private void updateTransparencyPreview(double mouseX) {
        if (this.transparencyHit == null) return;
        double position = (mouseX - this.transparencyHit.x() - 5) / Math.max(1, this.transparencyHit.w() - 10);
        this.transparencyPreview = Math.max(0, Math.min(100, (int) Math.round(position * 100)));
    }

    private void updateVolumePreview(double mouseX) {
        if (this.volumeHit == null) return;
        double position = (mouseX - this.volumeHit.x() - 5) / Math.max(1, this.volumeHit.w() - 10);
        this.volumePreview = Math.max(0, Math.min(100, (int) Math.round(position * 100)));
        VoiceAudioEngine.get().previewOutputVolume(this.volumePreview);
    }

    private void updateMicGainPreview(double mouseX) {
        if (this.micGainHit == null) return;
        double position = (mouseX - this.micGainHit.x() - 5) / Math.max(1, this.micGainHit.w() - 10);
        this.micGainPreview = Math.max(50, Math.min(400, 50 + (int) Math.round(position * 350)));
        VoiceAudioEngine.get().previewLiveMicGainPercent(this.micGainPreview);
    }

    private void saveMicrophoneSettings() {
        if (this.micThresholdPreview != null) VoiceAudioEngine.get().setLiveMicThresholdDb(this.micThresholdPreview);
        this.micThresholdPreview = null;
        this.draggingMicThreshold = false;
        if (this.micGainPreview >= 0) VoiceAudioEngine.get().setLiveMicGainPercent(this.micGainPreview);
        this.micGainPreview = -1;
        this.draggingMicGain = false;
    }

    private void updateMicThresholdPreview(double mouseX) {
        if (this.micThresholdHit == null) return;
        double position = (mouseX - this.micThresholdHit.x() - 5) / Math.max(1, this.micThresholdHit.w() - 10);
        this.micThresholdPreview = Math.max(-60, Math.min(-15, -60 + (int) Math.round(position * 45)));
        VoiceAudioEngine.get().previewLiveMicThresholdDb(this.micThresholdPreview);
    }

    private void renderVoiceVolume(GuiGraphicsExtractor ctx, ThemePalette t, int rx, int y, int rw,
                                   int mouseX, int mouseY) {
        int volume = this.volumePreview >= 0 ? this.volumePreview : VoiceAudioEngine.get().outputVolume();
        ctx.fill(rx, y, rx + rw - 1, y + 22, background(t.panelBar()));
        ctx.fill(rx, y + 21, rx + rw - 1, y + 22, t.divider());
        String label = tr("Громкость голосовых", "Voice volume") + ": " + volume + "%";
        if (this.font.width(label) > rw - 92) {
            label = tr("Громкость", "Volume") + ": " + volume + "%";
        }
        int labelWidth = this.font.width(label);
        ctx.text(this.font, label, rx + 10, y + 7, t.text(), t.shadowText());
        int x = rx + 20 + labelWidth;
        int w = Math.max(20, rw - labelWidth - 32);
        this.volumeHit = new SliderHit(x, y + 4, w, 14, y, y + 22);
        boolean hovered = this.draggingVolume || this.volumeHit.contains(mouseX, mouseY);
        fillBackground(ctx, x, y + 8, w, 6, t.buttonIdle());
        ChatUiRenderer.drawRoundedBorder(ctx, x, y + 8, w, 6, hovered ? t.accent() : t.divider());
        int knobX = x + Math.round((w - 10) * volume / 100F);
        fillBackground(ctx, knobX, y + 4, 10, 14, hovered ? t.accent() : t.muted());
        ChatUiRenderer.drawRoundedBorder(ctx, knobX, y + 4, 10, 14, hovered ? t.accent() : t.divider());
    }

    /** Visible recordings are fetched quietly, with bounded concurrency and no autoplay. */
    private void prepareVisibleWaveform(long voiceId) {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        if (audio.waveform(voiceId).length > 0) return;
        byte[] cached = audio.cachedVoice(voiceId);
        if (cached != null) {
            audio.prepareWaveform(voiceId, cached);
        } else if (!audio.isPending(voiceId) && audio.pendingCount() < 2
                && System.nanoTime() >= this.nextWaveformPrefetch
                && ClientTransport.canSend(VoiceRequestPayload.ID)) {
            this.nextWaveformPrefetch = System.nanoTime() + 250_000_000L;
            audio.markPending(voiceId, false);
            ClientTransport.send(new VoiceRequestPayload(voiceId));
        }
    }

    private void requestVoicePlayback(long voiceId, Float fraction) {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        byte[] cached = voiceId == -999L ? audio.previewEncoded() : audio.cachedVoice(voiceId);
        if (cached != null) {
            if (fraction == null) audio.play(voiceId, cached);
            else audio.seek(voiceId, cached, fraction, this.resumeAfterSeek);
        } else if (voiceId > 0 && ClientTransport.canSend(VoiceRequestPayload.ID)) {
            boolean alreadyPending = audio.isPending(voiceId);
            if (fraction == null) audio.markPending(voiceId);
            else audio.markPendingSeek(voiceId, fraction, this.resumeAfterSeek);
            if (!alreadyPending) ClientTransport.send(new VoiceRequestPayload(voiceId));
        }
    }

    private String voiceTime(long voiceId, int durationMs) {
        int position = this.draggingSeek != null && this.draggingSeek.voiceId() == voiceId
                ? Math.round(durationMs * this.seekPreview) : VoiceAudioEngine.get().positionMs(voiceId);
        return formatVoiceTime(Math.min(durationMs, Math.max(0, position))) + " / " + formatVoiceTime(durationMs);
    }

    private static String formatVoiceTime(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private void renderVoicePlaybackIcon(GuiGraphicsExtractor ctx, int centerX, int centerY,
            boolean playing, boolean pending, int color) {
        if (pending || playing) {
            ctx.centeredText(this.font, pending ? "…" : "❚❚", centerX, centerY - 4, color);
        } else {
            // Draw at a fixed size instead of relying on the font's very small triangle glyph.
            for (int row = -4; row <= 4; row++) {
                int width = 1 + Math.round((4 - Math.abs(row)) * 1.75F);
                ctx.fill(centerX - 3, centerY + row, centerX - 3 + width, centerY + row + 1, color);
            }
        }
    }

    private void renderWaveform(GuiGraphicsExtractor ctx, ThemePalette t, long voiceId,
            int x, int y, int width, int height, int mouseX, int mouseY) {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        float[] levels = audio.waveform(voiceId);
        float progress = this.draggingSeek != null && this.draggingSeek.voiceId() == voiceId
                ? this.seekPreview : audio.progress(voiceId);
        int bars = Math.max(1, width / 3);
        int center = y + height / 2;
        for (int i = 0; i < bars; i++) {
            float level = 0;
            if (levels.length > 0) {
                int first = i * levels.length / bars;
                int last = Math.max(first + 1, (i + 1) * levels.length / bars);
                for (int j = first; j < last && j < levels.length; j++) level = Math.max(level, levels[j]);
            }
            // A fixed full-scale curve keeps quiet audio distinct; no invented random peaks.
            int barHeight = Math.max(1, Math.round((float) Math.sqrt(Math.max(0, Math.min(1, level))) * height));
            int bx = x + i * 3;
            int barWidth = Math.max(1, Math.min(2, width));
            ctx.fill(bx, center - barHeight / 2, bx + barWidth, center - barHeight / 2 + barHeight,
                    i < progress * bars ? t.read() : t.muted());
        }
        if (progress > 0) {
            int cursor = x + Math.min(width - 1, Math.round((width - 1) * progress));
            ctx.fill(cursor, y - 1, cursor + 1, y + height + 1, t.read());
        }
        if (mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height) {
            ctx.fill(mouseX, y - 1, mouseX + 1, y + height + 1, t.text());
        }
    }

    private void renderEmojiPicker(GuiGraphicsExtractor ctx, ThemePalette t, int mouseX, int mouseY) {
        int rightWidth = panelW() - leftW(panelW()) - 1;
        int columns = Math.min(8, Math.max(4, (rightWidth - 24) / 24));
        int x = panelX() + panelW() - EmojiPicker.width(columns) - 8;
        int y = Math.max(panelY() + 40, panelY() + panelH() - 38 - EmojiPicker.height(columns));
        this.emojiPicker.render(ctx, this.font, t, x, y, columns, mouseX, mouseY);
    }

    private void renderCloseButton(GuiGraphicsExtractor ctx, ThemePalette t, int x, int y, int mouseX, int mouseY) {
        int transparency = this.transparencyPreview >= 0
                ? this.transparencyPreview : VoiceAudioEngine.get().messengerBackgroundTransparency();
        ChatUiRenderer.renderCloseButton(ctx, t, x, y, mouseX, mouseY, transparency);
    }

    private static void sendAction(String action, String targetUuid, long beforeId, String text) {
        if (ClientFallbackMessenger.handleAction(action, targetUuid, beforeId, text)) return;
        if (ClientTransport.canSend(MessengerActionPayload.ID)) {
            ClientTransport.send(new MessengerActionPayload(action, targetUuid, beforeId, text));
        }
    }

    private int panelW() { return Math.min(680, Math.max(360, this.width - 32)); }
    private int panelH() { return Math.min(400, Math.max(220, this.height - 32)); }
    private int panelX() { return (this.width - panelW()) / 2; }
    private int panelY() { return (this.height - panelH()) / 2; }
    private int leftW(int pw) {
        int preferred = this.sidebarWidth >= 0 ? this.sidebarWidth : Math.max(168, Math.min(220, pw / 3));
        return clampSidebarWidth(preferred, pw);
    }

    private static int clampSidebarWidth(int width, int panelWidth) {
        return Math.max(120, Math.min(panelWidth - 180, width));
    }
}
