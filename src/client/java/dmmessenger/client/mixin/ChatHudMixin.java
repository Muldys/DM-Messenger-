package dmmessenger.client.mixin;

import dmmessenger.client.ClientTabStore;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChatComponent.class, remap = false)
public abstract class ChatHudMixin {
    @Inject(method = "addMessageToQueue(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V", at = @At("TAIL"))
    private void dmmessenger$captureHudMessage(GuiMessage line, CallbackInfo ci) {
        ClientTabStore.get().onHudMessage(line);
    }
}
