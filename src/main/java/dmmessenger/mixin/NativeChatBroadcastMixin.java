package dmmessenger.mixin;

import dmmessenger.server.NativeChatBridge;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Take over after native HEAD vetoes, before the private implementation logs or delivers chat. */
@Mixin(value = PlayerList.class, remap = false)
public abstract class NativeChatBroadcastMixin {
    @Inject(method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"),
            cancellable = true)
    private void dmmessenger$acceptedChat(PlayerChatMessage message, ServerPlayer sender,
                                         ChatType.Bound type, CallbackInfo callback) {
        if (NativeChatBridge.intercept(sender, message)) callback.cancel();
    }
}
