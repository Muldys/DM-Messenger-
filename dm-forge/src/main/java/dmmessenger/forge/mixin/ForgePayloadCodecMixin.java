package dmmessenger.forge.mixin;

import dmmessenger.forge.ForgeNetwork;
import dmmessenger.network.FabricPacketIngress;
import dmmessenger.network.VoiceDataPayload;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.protocol.WireLimits;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.network.ForgePayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Enforces the session budget before Forge copies a DM payload's raw bytes. */
@Mixin(value = ForgeHooks.class, remap = false)
public abstract class ForgePayloadCodecMixin {
    private static final int VOICE_WIRE_LIMIT = WireLimits.MAX_VOICE_BYTES + 1024;

    @Inject(method = "getCustomPayloadCodec", at = @At("HEAD"), cancellable = true, remap = false)
    private static <B extends FriendlyByteBuf> void dmmessenger$boundedCodec(Identifier id, int maximum,
            CallbackInfoReturnable<StreamCodec<B, ? extends CustomPacketPayload>> callback) {
        if (!ForgeNetwork.isRegistered(id)) return;
        int limit = id.equals(VoiceSendPayload.ID.id()) || id.equals(VoiceDataPayload.ID.id())
                ? VOICE_WIRE_LIMIT : maximum;
        callback.setReturnValue(StreamCodec.<B, ForgePayload>of(
                (buffer, payload) -> payload.encoder().accept(buffer),
                buffer -> {
                    // A dedicated server must attribute the budget to the authenticated PLAY session.
                    if (ForgeNetwork.isServerActive() && !FabricPacketIngress.isDecoding())
                        throw new DecoderException("DM Messenger payload requires an authenticated play connection");
                    int size = buffer.readableBytes();
                    FabricPacketIngress.beforeDecode(size);
                    if (size > limit) {
                        FabricPacketIngress.malformed();
                        throw new DecoderException("DM Messenger payload exceeds wire limit");
                    }
                    return ForgePayload.create(id, buffer.wrap(buffer.readBytes(size)));
                }));
    }
}
