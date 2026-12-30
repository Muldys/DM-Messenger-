package dmmessenger.client.mixin;

import dmmessenger.client.ClientTabStore;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChatComponent.class)
public abstract class ChatHudMixin {
    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/GuiMessageTag;)V", at = @At("TAIL"))
    private void dmmessenger$captureHudMessage(net.minecraft.network.chat.Component content,
            net.minecraft.network.chat.MessageSignature signature, net.minecraft.client.GuiMessageTag tag, CallbackInfo ci) {
        ClientTabStore.get().onHudMessage(new GuiMessage(net.minecraft.client.Minecraft.getInstance().gui.getGuiTicks(), content, signature, tag));
    }
}
