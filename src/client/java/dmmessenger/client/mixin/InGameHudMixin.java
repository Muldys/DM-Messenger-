package dmmessenger.client.mixin;

import dmmessenger.client.ui.LiveVoiceHud;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Gui.class)
public abstract class InGameHudMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void dmmessenger$voiceIndicators(GuiGraphics context, float partialTick, CallbackInfo callback) {
        LiveVoiceHud.render(context);
    }
}
