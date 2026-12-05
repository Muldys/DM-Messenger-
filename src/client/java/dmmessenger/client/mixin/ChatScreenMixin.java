package dmmessenger.client.mixin;

import dmmessenger.client.network.ClientTransport;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import dmmessenger.client.ClientGroupsStore;
import dmmessenger.client.ClientTabStore;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.ui.ChatInputText;
import dmmessenger.client.ui.ChatUiRenderer;
import dmmessenger.client.ui.GroupsScreen;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.client.ui.TextColorPicker;
import dmmessenger.client.ui.InputPreview;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.TabChatSendPayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceRequestPayload;

import java.util.List;

/**
 * Renders chat tabs above the input box, displays the player context menu,
 * and routes non-command messages to the active tab.
 */
@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin extends Screen {
    @Shadow
    protected TextFieldWidget chatField;

    private String contextPlayer;
    private Integer contextPlayerColor;
    private int contextX;
    private int contextY;
    private int tabScrollOffset;
    @Unique
    private final TextColorPicker dmmessenger$textColorPicker = new TextColorPicker();

    protected ChatScreenMixin(Text title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void dmmessenger$onInit(CallbackInfo ci) {
        this.dmmessenger$textColorPicker.close();
        if (this.chatField != null && !ClientTabStore.get().tabs().isEmpty()) {
            this.chatField.setWidth(Math.max(40, this.chatField.getWidth() - 24));
        }
        ClientTabStore.get().clearActiveUnread();
        this.contextPlayer = null;
        this.contextPlayerColor = null;
    }

    @Inject(
            method = "render",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screen/Screen;render(Lnet/minecraft/client/gui/DrawContext;IIF)V")
    )
    private void dmmessenger$onRenderTabs(DrawContext context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (!tabs.isEmpty()) {
            ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                    this.textRenderer, tabs, this.width, this.height, this.tabScrollOffset);
            this.tabScrollOffset = layout.clampedScroll();
            ChatUiRenderer.renderTabBar(context, this.textRenderer, layout,
                    ClientTabStore.get().activeTabId(), mouseX, mouseY);
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void dmmessenger$onRenderContextMenu(DrawContext context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if (this.contextPlayer != null) {
            ChatUiRenderer.MenuLayout menu = ChatUiRenderer.computeMenuLayout(
                    this.contextPlayer, this.contextX, this.contextY, this.width, this.height);
            ChatUiRenderer.renderContextMenu(context, this.textRenderer,
                    this.contextPlayer, this.contextPlayerColor, menu, mouseX, mouseY);
        }
        if (!ClientTabStore.get().tabs().isEmpty()) {
            TextColorPicker.renderButton(context, this.width - 22, this.height - 14, 20, 12,
                    this.dmmessenger$textColorPicker.isOpen() ? -1 : mouseX,
                    this.dmmessenger$textColorPicker.isOpen() ? -1 : mouseY);
            Text preview = null;
            if (this.chatField != null) {
                String raw = this.chatField.getText();
                preview = InputPreview.formatted(raw, dmmessenger$chatBody(raw));
            }
            int previewHeight = InputPreview.height(this.textRenderer, preview, this.width - 8);
            InputPreview.render(context, this.textRenderer, preview, 4,
                    ChatUiRenderer.tabsTopY(this.height) - previewHeight - 4, this.width - 8);
        }
        this.dmmessenger$textColorPicker.render(context, this.textRenderer, this.width, this.height, mouseX, mouseY, delta);
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onKeyPressed(int keyCode, int scanCode, int modifiers, CallbackInfoReturnable<Boolean> cir) {
        if (this.dmmessenger$textColorPicker.isOpen()) {
            cir.setReturnValue(this.dmmessenger$textColorPicker.keyPressed(keyCode, scanCode, modifiers));
            return;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && this.contextPlayer != null) {
            this.contextPlayer = null;
            this.contextPlayerColor = null;
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onMouseClicked(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (this.dmmessenger$textColorPicker.isOpen()) {
            cir.setReturnValue(this.dmmessenger$textColorPicker.mouseClicked(mouseX, mouseY, button));
            return;
        }
        if (button == 0 && !ClientTabStore.get().tabs().isEmpty()
                && mouseX >= this.width - 22 && mouseX < this.width - 2
                && mouseY >= this.height - 14 && mouseY < this.height - 2 && this.chatField != null) {
            this.contextPlayer = null;
            this.contextPlayerColor = null;
            this.dmmessenger$textColorPicker.openChat(this.textRenderer, this.chatField, 256,
                    dmmessenger$chatBody(this.chatField.getText()));
            playUiClick();
            cir.setReturnValue(true);
            return;
        }
        if (button == 0 && this.contextPlayer != null) {
            ChatUiRenderer.MenuLayout menu = ChatUiRenderer.computeMenuLayout(
                    this.contextPlayer, this.contextX, this.contextY, this.width, this.height);
            if (menu.closeContains(mouseX, mouseY)) {
                playUiClick();
                this.contextPlayer = null;
                this.contextPlayerColor = null;
                cir.setReturnValue(true);
                return;
            }
            if (menu.contains(mouseX, mouseY)) {
                ChatUiRenderer.MenuOption option = menu.optionAt(mouseX, mouseY);
                if (option != null) {
                    playUiClick();
                    if (option.command().startsWith("__open_messenger:")) {
                        String target = option.command().substring("__open_messenger:".length());
                        if (ClientTransport.canSend(MessengerActionPayload.ID)) {
                            ClientTransport.send(new MessengerActionPayload("OPEN_BY_NAME", "", 0L, target));
                        }
                    } else if (this.chatField != null) {
                        this.chatField.setText(option.command());
                        this.chatField.setCursorToEnd(false);
                        this.setFocused(this.chatField);
                    }
                    this.contextPlayer = null;
                    this.contextPlayerColor = null;
                }
                cir.setReturnValue(true);
                return;
            }
            this.contextPlayer = null;
            this.contextPlayerColor = null;
        }

        if (button != 0) return;
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (tabs.isEmpty()) return;

        ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                this.textRenderer, tabs, this.width, this.height, this.tabScrollOffset);
        if (layout.messengerButtonContains(mouseX, mouseY)) {
            if (ClientTransport.canSend(MessengerActionPayload.ID)) {
                playUiClick();
                ClientTransport.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                if (this.client != null) this.client.setScreen(new MessengerScreen());
            }
            cir.setReturnValue(true);
            return;
        }
        if (layout.groupsButtonContains(mouseX, mouseY)) {
            if (ClientTransport.canSend(GroupActionPayload.ID)) {
                playUiClick();
                ClientGroupsStore.get().clearStatus();
                ClientTransport.send(new GroupActionPayload("LIST_MY", 0, "", ""));
                if (this.client != null) this.client.setScreen(new GroupsScreen());
            }
            cir.setReturnValue(true);
            return;
        }
        if (layout.leftArrowContains(mouseX, mouseY)) {
            playUiClick();
            this.tabScrollOffset = Math.max(0, layout.clampedScroll() - 60);
            cir.setReturnValue(true);
            return;
        }
        if (layout.rightArrowContains(mouseX, mouseY)) {
            playUiClick();
            this.tabScrollOffset = Math.min(layout.maxScroll(), layout.clampedScroll() + 60);
            cir.setReturnValue(true);
            return;
        }
        if (layout.tabsAreaContains(mouseX, mouseY)) {
            for (ChatUiRenderer.TabRect rect : layout.tabs()) {
                if (rect.contains(mouseX, mouseY)) {
                    if (!rect.tab().id().equals(ClientTabStore.get().activeTabId())) {
                        playUiClick();
                        ClientTabStore.get().selectTab(rect.tab().id());
                    }
                    cir.setReturnValue(true);
                    return;
                }
            }
        }
    }

    @Inject(method = "mouseScrolled", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onMouseScrolled(
            double mouseX, double mouseY, double horizontalAmount, double verticalAmount,
            CallbackInfoReturnable<Boolean> cir) {
        if (this.dmmessenger$textColorPicker.isOpen()) { cir.setReturnValue(true); return; }
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (tabs.isEmpty()) return;
        ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                this.textRenderer, tabs, this.width, this.height, this.tabScrollOffset);
        if (layout.showScrollButtons() && layout.tabsAreaContains(mouseX, mouseY)) {
            int delta = (int) Math.round(-(verticalAmount != 0 ? verticalAmount : horizontalAmount) * 28);
            this.tabScrollOffset = Math.max(0, Math.min(layout.maxScroll(), layout.clampedScroll() + delta));
            cir.setReturnValue(true);
        }
    }

    @Unique
    private ChatInputText.Range dmmessenger$chatBody(String raw) {
        return ChatInputText.chatBody(raw);
    }

    @Inject(method = "sendMessage", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onSendMessage(String chatText, boolean addToHistory, CallbackInfo ci) {
        if (chatText == null || chatText.isEmpty() || ChatInputText.isCommand(chatText)) return;
        if (ClientTabStore.get().tabs().isEmpty()) return;
        if (!ClientTransport.canSend(TabChatSendPayload.ID)) return;

        if (addToHistory && this.client != null) {
            this.client.inGameHud.getChatHud().addToMessageHistory(chatText);
        }
        ClientTransport.send(new TabChatSendPayload(ClientTabStore.get().activeTabId(), chatText));
        ci.cancel();
    }

    @Override
    public boolean handleTextClick(Style style) {
        if (style != null && style.getClickEvent() != null
                && style.getClickEvent().getAction() == ClickEvent.Action.SUGGEST_COMMAND) {
            String val = style.getClickEvent().getValue();
            if (val.startsWith("__dm_voice:")) {
                try {
                    long voiceId = Long.parseLong(val.substring("__dm_voice:".length()));
                    byte[] cached = VoiceAudioEngine.get().cachedVoice(voiceId);
                    if (cached != null) {
                        VoiceAudioEngine.get().play(voiceId, cached);
                    } else if (ClientTransport.canSend(VoiceRequestPayload.ID)) {
                        boolean alreadyPending = VoiceAudioEngine.get().isPending(voiceId);
                        VoiceAudioEngine.get().markPending(voiceId);
                        if (!alreadyPending) ClientTransport.send(new VoiceRequestPayload(voiceId));
                    }
                    return true;
                } catch (NumberFormatException ignored) { return true; }
            }
            if (val.startsWith("/msg ") && !ClientTabStore.get().tabs().isEmpty()) {
                String target = val.substring(5).trim();
                if (!target.isEmpty() && this.client != null) {
                    playUiClick();
                    this.contextPlayer = target;
                    this.contextPlayerColor = style.getColor() != null ? style.getColor().getRgb() : null;
                    this.contextX = (int) (this.client.mouse.getX() * this.width / Math.max(1, this.client.getWindow().getWidth()));
                    this.contextY = (int) (this.client.mouse.getY() * this.height / Math.max(1, this.client.getWindow().getHeight()));
                    return true;
                }
            }
        }
        return super.handleTextClick(style);
    }

    private void playUiClick() {
        if (this.client != null) {
            this.client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        return this.dmmessenger$textColorPicker.isOpen()
                ? this.dmmessenger$textColorPicker.charTyped(chr, modifiers) : super.charTyped(chr, modifiers);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        return this.dmmessenger$textColorPicker.isOpen()
                ? this.dmmessenger$textColorPicker.mouseDragged(mouseX, mouseY, button, deltaX, deltaY)
                : super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return this.dmmessenger$textColorPicker.isOpen() || super.mouseReleased(mouseX, mouseY, button);
    }
}
