package dmmessenger.mixin;

import dmmessenger.server.NativeChatBridge;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Signed-message decoding precedes both Forge's decorator and Fabric's broadcast veto. */
@Mixin(value = ServerGamePacketListenerImpl.class, remap = false)
public abstract class NativeChatCaptureMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "getSignedMessage", at = @At("RETURN"))
    private void dmmessenger$beforeAuthentication(ServerboundChatPacket packet, LastSeenMessages lastSeen,
                                                 CallbackInfoReturnable<PlayerChatMessage> result) {
        NativeChatBridge.capture(player, result.getReturnValue());
    }
}
