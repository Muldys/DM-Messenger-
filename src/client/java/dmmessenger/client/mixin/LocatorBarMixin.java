package dmmessenger.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dmmessenger.client.ClientHudSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.contextualbar.LocatorBar;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.waypoints.TrackedWaypoint;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Replaces only an already-visible vanilla player marker, at the exact vanilla screen position. */
@Mixin(value = LocatorBar.class, remap = false)
public abstract class LocatorBarMixin {
    @WrapOperation(method = "lambda$extractRenderState$1", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIIII)V"))
    private void dmmessenger$playerHead(GuiGraphicsExtractor context, RenderPipeline pipeline, Identifier sprite,
            int x, int y, int width, int height, int color, Operation<Void> original,
            @Local(argsOnly = true) TrackedWaypoint waypoint) {
        PlayerInfo player = player(waypoint);
        if (ClientHudSettings.serverAllowsHeads() && ClientHudSettings.locatorMarkers() && player != null)
            PlayerFaceExtractor.extractRenderState(context, player.getSkin(), x, y, width);
        else original.call(context, pipeline, sprite, x, y, width, height, color);
    }
    private static PlayerInfo player(TrackedWaypoint waypoint) {
        var connection = Minecraft.getInstance().getConnection();
        var id = waypoint.id().left().orElse(null);
        return connection == null || id == null ? null : connection.getPlayerInfo(id);
    }
}
