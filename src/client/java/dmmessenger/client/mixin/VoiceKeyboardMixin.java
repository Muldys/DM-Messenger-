package dmmessenger.client.mixin;

import dmmessenger.client.LiveVoiceClientController;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = KeyboardHandler.class)
public abstract class VoiceKeyboardMixin {
    @Inject(method = "keyPress", at = @At("HEAD"))
    private void dmmessenger$voiceKey(long window, int key, int scanCode, int action, int modifiers, CallbackInfo callback) {
        LiveVoiceClientController.voiceKeyEvent(key, scanCode, action);
    }
}
