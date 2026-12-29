package dmmessenger.client.mixin;

import dmmessenger.client.LiveVoiceClientController;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = MouseHandler.class, remap = false)
public abstract class VoiceMouseMixin {
    @Inject(method = "onButton", at = @At("HEAD"))
    private void dmmessenger$voiceMouse(long window, net.minecraft.client.input.MouseButtonInfo info, int action, CallbackInfo callback) {
        LiveVoiceClientController.voiceMouseEvent(info, action);
    }
}
