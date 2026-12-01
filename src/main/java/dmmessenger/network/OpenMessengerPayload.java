package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * S2C payload instructing the client to open the SoT Messenger screen, optionally preselecting a peer.
 */
public record OpenMessengerPayload(String initialPeerUuid, String initialPeerName) implements CustomPayload {
    public static final Id<OpenMessengerPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "open_messenger"));

    public static final PacketCodec<RegistryByteBuf, OpenMessengerPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, OpenMessengerPayload::initialPeerUuid,
            PacketCodecs.STRING, OpenMessengerPayload::initialPeerName,
            OpenMessengerPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
