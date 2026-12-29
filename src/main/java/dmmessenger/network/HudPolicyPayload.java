package dmmessenger.network;

import dmmessenger.protocol.HudPolicy;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record HudPolicyPayload(boolean locatorHeads) implements CustomPacketPayload {
    public static final Type<HudPolicyPayload> ID = new Type<>(Identifier.parse(HudPolicy.CHANNEL));
    public static final StreamCodec<RegistryFriendlyByteBuf, HudPolicyPayload> CODEC = StreamCodec.of(
            (buffer, value) -> buffer.writeBytes(HudPolicy.encode(value.locatorHeads)),
            buffer -> {
                if (buffer.readableBytes() != 2) throw new IllegalArgumentException("Invalid HUD policy length");
                byte[] bytes = new byte[2]; buffer.readBytes(bytes);
                return new HudPolicyPayload(HudPolicy.decode(bytes));
            });
    @Override public Type<HudPolicyPayload> type() { return ID; }
}
