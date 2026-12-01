package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * C2S payload for messenger actions: LOAD_DIALOGS, LOAD_HISTORY, SEND_TEXT, MARK_READ, OPEN_BY_NAME.
 */
public record MessengerActionPayload(String action, String targetUuid, long beforeId, String text) implements CustomPayload {
    public static final Id<MessengerActionPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "messenger_action"));

    public static final PacketCodec<RegistryByteBuf, MessengerActionPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, MessengerActionPayload::action,
            PacketCodecs.STRING, MessengerActionPayload::targetUuid,
            PacketCodecs.VAR_LONG, MessengerActionPayload::beforeId,
            PacketCodecs.STRING, MessengerActionPayload::text,
            MessengerActionPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
