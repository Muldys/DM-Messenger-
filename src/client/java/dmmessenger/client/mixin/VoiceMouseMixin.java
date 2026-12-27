package dmmessenger.client.mixin;

import dmmessenger.client.LiveVoiceClientController;
import net.minecraft.client.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mouse.class)
public abstract class VoiceMouseMixin {
    @Inject(method = "onMouseButton", at = @At("HEAD"))
    private void dmmessenger$voiceMouse(long window, int button, int action, int modifiers, CallbackInfo callback) {
        LiveVoiceClientController.voiceMouseEvent(button, action);
    }
}
