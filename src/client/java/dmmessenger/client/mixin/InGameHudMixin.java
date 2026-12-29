package dmmessenger.client.mixin;

import dmmessenger.client.ui.LiveVoiceHud;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Hud.class, remap = false)
public abstract class InGameHudMixin {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void dmmessenger$voiceIndicators(GuiGraphicsExtractor context, DeltaTracker ticks, CallbackInfo callback) {
        LiveVoiceHud.render(context);
    }
}
