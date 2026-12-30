package dmmessenger.client.mixin;

import dmmessenger.client.ClientFallbackMessenger;

import dmmessenger.client.network.ClientTransport;
import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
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
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.sounds.SoundEvents;

/**
 * Renders chat tabs above the input box, displays the player context menu,
 * and routes non-command messages to the active tab.
 */
@Mixin(value = ChatScreen.class)
public abstract class ChatScreenMixin extends Screen {
    @Shadow
    protected EditBox input;
    @Shadow
    private CommandSuggestions commandSuggestions;

    private String contextPlayer;
    private Integer contextPlayerColor;
    private int contextX;
    private int contextY;
    private int tabScrollOffset;
    @Unique
    private final TextColorPicker dmmessenger$textColorPicker = new TextColorPicker();

    protected ChatScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void dmmessenger$tickPalette(CallbackInfo ci) {
        this.dmmessenger$textColorPicker.tick();
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void dmmessenger$onInit(CallbackInfo ci) {
        this.dmmessenger$textColorPicker.close();
        if (this.input != null) {
            this.input.setWidth(Math.max(40, this.input.getWidth() - 24));
        }
        ClientTabStore.get().clearActiveUnread();
        this.contextPlayer = null;
        this.contextPlayerColor = null;
    }

    @Inject(
            method = "render",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/CommandSuggestions;render(Lnet/minecraft/client/gui/GuiGraphics;II)V")
    )
    private void dmmessenger$onRenderTabs(GuiGraphics context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (!tabs.isEmpty()) {
            ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                    this.font, tabs, this.width, this.height, this.tabScrollOffset);
            this.tabScrollOffset = layout.clampedScroll();
            ChatUiRenderer.renderTabBar(context, this.font, layout,
                    ClientTabStore.get().activeTabId(), mouseX, mouseY);
        }
    }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/CommandSuggestions;render(Lnet/minecraft/client/gui/GuiGraphics;II)V"))
    private void dmmessenger$onRenderContextMenu(GuiGraphics context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        if (this.input != null) {
            TextColorPicker.renderButton(context, this.width - 22, this.height - 14, 20, 12,
                    this.dmmessenger$textColorPicker.isOpen() ? -1 : mouseX,
                    this.dmmessenger$textColorPicker.isOpen() ? -1 : mouseY);
            String raw = this.input.getValue();
            Component preview = InputPreview.formatted(raw, dmmessenger$chatBody(raw));
            int previewHeight = InputPreview.height(this.font, preview, this.width - 8);
            InputPreview.render(context, this.font, preview, 4,
                    ChatUiRenderer.tabsTopY(this.height) - previewHeight - 4, this.width - 8);
        }
        if (this.contextPlayer != null) {
            ChatUiRenderer.MenuLayout menu = ChatUiRenderer.computeMenuLayout(
                    this.contextPlayer, this.contextX, this.contextY, this.width, this.height);
            ChatUiRenderer.renderContextMenu(context, this.font,
                    this.contextPlayer, this.contextPlayerColor, menu, mouseX, mouseY);
        }
        this.dmmessenger$textColorPicker.render(context, this.font, this.width, this.height, mouseX, mouseY, delta);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/CommandSuggestions;render(Lnet/minecraft/client/gui/GuiGraphics;II)V"))
    private void dmmessenger$renderSuggestionsAbovePanels(CommandSuggestions suggestions, GuiGraphics context, int mouseX, int mouseY) {
        // Badges, previews and the palette have their own raised layers.
        context.pose().pushPose();
        context.pose().translate(0, 0, 400);
        suggestions.render(context, mouseX, mouseY);
        context.pose().popPose();
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onKeyPressed(int keyCode, int scanCode, int modifiers, CallbackInfoReturnable<Boolean> cir) {
        if (this.commandSuggestions.keyPressed(keyCode, scanCode, modifiers)) {
            cir.setReturnValue(true);
            return;
        }
        if (this.dmmessenger$textColorPicker.isOpen()) {
            cir.setReturnValue(this.dmmessenger$textColorPicker.keyPressed(keyCode, scanCode, modifiers));
            return;
        }
        if (keyCode == InputConstants.KEY_ESCAPE && this.contextPlayer != null) {
            this.contextPlayer = null;
            this.contextPlayerColor = null;
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onMouseClicked(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (this.commandSuggestions.mouseClicked(mouseX, mouseY, button)) {
            cir.setReturnValue(true);
            return;
        }
        if (this.dmmessenger$textColorPicker.isOpen()) {
            cir.setReturnValue(this.dmmessenger$textColorPicker.mouseClicked(mouseX, mouseY, button));
            return;
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.input != null
                && mouseX >= this.width - 22 && mouseX < this.width - 2
                && mouseY >= this.height - 14 && mouseY < this.height - 2) {
            this.contextPlayer = null;
            this.contextPlayerColor = null;
            this.dmmessenger$textColorPicker.openChat(this.font, this.input, 256,
                    dmmessenger$chatBody(this.input.getValue()));
            playUiClick();
            cir.setReturnValue(true);
            return;
        }
        if (button == InputConstants.MOUSE_BUTTON_LEFT && this.contextPlayer != null) {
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
                        if (ClientFallbackMessenger.active()) {
                            ClientFallbackMessenger.handleAction("OPEN_BY_NAME", "", 0L, target);
                        } else if (ClientTransport.canSend(MessengerActionPayload.ID)) {
                            ClientTransport.send(new MessengerActionPayload("OPEN_BY_NAME", "", 0L, target));
                        }
                    } else if (option.command().startsWith("__creator_twitch:") || option.command().startsWith("__creator_youtube:")) {
                        boolean youtube = option.command().startsWith("__creator_youtube:");
                        String target = option.command().substring(option.command().indexOf(':') + 1);
                        java.net.URI uri = dmmessenger.client.ClientCreatorStore.channel(target, youtube);
                        if (uri != null) net.minecraft.client.gui.screens.ConfirmLinkScreen.confirmLinkNow(uri.toString(), this, false);
                    } else if (this.input != null) {
                        this.input.setValue(option.command());
                        this.input.moveCursorToEnd();
                        this.setFocused(this.input);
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

        if (button != InputConstants.MOUSE_BUTTON_LEFT) return;
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (tabs.isEmpty()) return;

        ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                this.font, tabs, this.width, this.height, this.tabScrollOffset);
        if (layout.messengerButtonContains(mouseX, mouseY)) {
            if (ClientTransport.canSend(MessengerActionPayload.ID) || ClientFallbackMessenger.active()) {
                playUiClick();
                ClientTransport.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                if (this.minecraft != null) this.minecraft.setScreen(new MessengerScreen());
            }
            cir.setReturnValue(true);
            return;
        }
        if (layout.groupsButtonContains(mouseX, mouseY)) {
            if (ClientTransport.canSend(GroupActionPayload.ID)) {
                playUiClick();
                ClientGroupsStore.get().clearStatus();
                ClientTransport.send(new GroupActionPayload("LIST_MY", 0, "", ""));
                if (this.minecraft != null) this.minecraft.setScreen(new GroupsScreen());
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
            double mouseX, double mouseY, double verticalAmount,
            CallbackInfoReturnable<Boolean> cir) {
        if (this.commandSuggestions.mouseScrolled(verticalAmount)) { cir.setReturnValue(true); return; }
        if (this.dmmessenger$textColorPicker.isOpen()) { cir.setReturnValue(true); return; }
        List<TabsSyncPayload.TabEntry> tabs = ClientTabStore.get().tabs();
        if (tabs.isEmpty()) return;
        ChatUiRenderer.TabBarLayout layout = ChatUiRenderer.computeTabBarLayout(
                this.font, tabs, this.width, this.height, this.tabScrollOffset);
        if (layout.showScrollButtons() && layout.tabsAreaContains(mouseX, mouseY)) {
            int delta = (int) Math.round(-(verticalAmount) * 28);
            this.tabScrollOffset = Math.max(0, Math.min(layout.maxScroll(), layout.clampedScroll() + delta));
            cir.setReturnValue(true);
        }
    }

    @Unique
    private ChatInputText.Range dmmessenger$chatBody(String raw) {
        return ChatInputText.chatBody(raw);
    }

    @Inject(method = "handleChatInput", at = @At("HEAD"), cancellable = true)
    private void dmmessenger$onSendMessage(String chatText, boolean addToHistory, CallbackInfoReturnable<Boolean> ci) {
        if (chatText == null || chatText.isEmpty() || ChatInputText.isCommand(chatText)) return;
        if (ClientTabStore.get().tabs().isEmpty()) return;
        if (!ClientTransport.canSend(TabChatSendPayload.ID)) return;

        if (addToHistory && this.minecraft != null) {
            this.minecraft.gui.getChat().addRecentChat(chatText);
        }
        ClientTransport.send(new TabChatSendPayload(ClientTabStore.get().activeTabId(), chatText));
        ci.setReturnValue(true);
    }

    @Override
    public boolean handleComponentClicked(Style style) {
        return dmmessenger$handleComponentClicked(style) || super.handleComponentClicked(style);
    }

    @Unique
    private boolean dmmessenger$handleComponentClicked(Style style) {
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
                if (!target.isEmpty() && this.minecraft != null) {
                    playUiClick();
                    this.contextPlayer = target;
                    this.contextPlayerColor = style.getColor() != null ? style.getColor().getValue() : null;
                    this.contextX = (int) (this.minecraft.mouseHandler.xpos() * this.width / Math.max(1, this.minecraft.getWindow().getScreenWidth()));
                    this.contextY = (int) (this.minecraft.mouseHandler.ypos() * this.height / Math.max(1, this.minecraft.getWindow().getScreenHeight()));
                    return true;
                }
            }
        }
        return false;
    }

    private void playUiClick() {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return this.dmmessenger$textColorPicker.isOpen()
                ? this.dmmessenger$textColorPicker.charTyped(character, modifiers) : super.charTyped(character, modifiers);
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
