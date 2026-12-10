package dmmessenger.forge;

import dmmessenger.network.*;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraftforge.event.network.CustomPayloadEvent;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.EventNetworkChannel;
import net.minecraftforge.network.NetworkContext;
import net.minecraftforge.network.NetworkProtocol;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Optional plugin channels using the same identifiers and bytes as Fabric and Paper. */
public final class ForgeNetwork {
    private static final Map<Identifier, PayloadType<?>> PAYLOADS = new LinkedHashMap<>();
    private static boolean initialized;

    private ForgeNetwork() { }

    public static synchronized void initialize() {
        if (initialized) return;
        initialized = true;
        serverbound(HelloPayload.ID, HelloPayload.CODEC);
        serverbound(TabChatSendPayload.ID, TabChatSendPayload.CODEC);
        serverbound(GroupActionPayload.ID, GroupActionPayload.CODEC);
        serverbound(MessengerActionPayload.ID, MessengerActionPayload.CODEC);
        serverbound(VoiceSendPayload.ID, VoiceSendPayload.CODEC);
        serverbound(VoiceRequestPayload.ID, VoiceRequestPayload.CODEC);
        clientbound(WelcomePayload.ID, WelcomePayload.CODEC);
        clientbound(TabsSyncPayload.ID, TabsSyncPayload.CODEC);
        clientbound(TabMessagePayload.ID, TabMessagePayload.CODEC);
        clientbound(OpenGroupsGuiPayload.ID, OpenGroupsGuiPayload.CODEC);
        clientbound(GroupsSnapshotPayload.ID, GroupsSnapshotPayload.CODEC);
        clientbound(GroupDetailsPayload.ID, GroupDetailsPayload.CODEC);
        clientbound(OpenMessengerPayload.ID, OpenMessengerPayload.CODEC);
        clientbound(MessengerDialogsPayload.ID, MessengerDialogsPayload.CODEC);
        clientbound(MessengerHistoryPayload.ID, MessengerHistoryPayload.CODEC);
        clientbound(MessengerEventPayload.ID, MessengerEventPayload.CODEC);
        clientbound(VoiceDataPayload.ID, VoiceDataPayload.CODEC);
        clientbound(VoiceAvailabilityPayload.ID, VoiceAvailabilityPayload.CODEC);
    }

    private static <T extends CustomPayload> void serverbound(CustomPayload.Id<T> id,
            PacketCodec<RegistryByteBuf, T> codec) {
        define(id, codec).serverbound = true;
    }

    private static <T extends CustomPayload> void clientbound(CustomPayload.Id<T> id,
            PacketCodec<RegistryByteBuf, T> codec) {
        define(id, codec).clientbound = true;
    }

    /** Additional bridge payloads can travel in both directions. */
    public static synchronized <T extends CustomPayload> void registerPayload(CustomPayload.Id<T> id,
            PacketCodec<RegistryByteBuf, T> codec) {
        PayloadType<T> type = define(id, codec);
        type.serverbound = true;
        type.clientbound = true;
    }

    public static synchronized <T extends CustomPayload> void registerClientReceiver(CustomPayload.Id<T> id,
            BiConsumer<T, ClientConnection> receiver) {
        type(id).clientReceiver = java.util.Objects.requireNonNull(receiver, "receiver");
    }

    private static <T extends CustomPayload> PayloadType<T> define(CustomPayload.Id<T> id,
            PacketCodec<RegistryByteBuf, T> codec) {
        if (PAYLOADS.containsKey(id.id())) return type(id);
        PayloadType<T> type = new PayloadType<>(id, codec);
        PAYLOADS.put(id.id(), type);
        type.channel.addListener((CustomPayloadEvent event) -> type.receive(event));
        return type;
    }

    @SuppressWarnings("unchecked")
    private static <T extends CustomPayload> PayloadType<T> type(CustomPayload.Id<T> id) {
        PayloadType<?> type = PAYLOADS.get(id.id());
        if (type == null) throw new IllegalArgumentException("Unregistered DM Messenger payload: " + id.id());
        return (PayloadType<T>) type;
    }

    public static boolean canSend(ClientConnection connection, CustomPayload.Id<?> id) {
        return connection != null && connection.isOpen()
                && NetworkContext.get(connection).getRemoteChannels().contains(id.id());
    }

    public static void send(ClientConnection connection, CustomPayload payload) {
        if (!canSend(connection, payload.getId())) return;
        PayloadType<?> type = type(payload.getId());
        if (!type.serverbound) throw new IllegalArgumentException("Not a client request: " + payload.getId());
        sendTyped(connection, payload, type);
    }

    @SuppressWarnings("unchecked")
    private static <T extends CustomPayload> void sendTyped(ClientConnection connection, CustomPayload payload,
            PayloadType<T> type) {
        // Forge's PLAY builder supplies the connection's registry-aware buffer during encoding.
        connection.send(NetworkProtocol.PLAY.buildPacket(connection.getOppositeSide(), type.id.id(),
                buffer -> type.codec.encode(buffer, (T) payload)));
    }

    private static final class PayloadType<T extends CustomPayload> {
        private final CustomPayload.Id<T> id;
        private final PacketCodec<RegistryByteBuf, T> codec;
        private final EventNetworkChannel channel;
        private boolean serverbound;
        private boolean clientbound;
        private BiConsumer<T, ClientConnection> clientReceiver;

        private PayloadType(CustomPayload.Id<T> id, PacketCodec<RegistryByteBuf, T> codec) {
            this.id = id;
            this.codec = codec;
            this.channel = ChannelBuilder.named(id.id()).optional().eventNetworkChannel();
        }

        private void receive(CustomPayloadEvent event) {
            var context = event.getSource();
            context.setPacketHandled(true);
            var raw = event.getPayload();
            if (raw == null) return;
            ClientConnection connection = context.getConnection();
            var listener = connection.getPacketListener();
            try {
                if (!context.isClientSide() || !clientbound || clientReceiver == null) return;
                // Forge preserves registry context when wrapping a PLAY payload's raw bytes.
                if (!(raw instanceof RegistryByteBuf buffer)) return;
                T payload = codec.decode(buffer);
                if (buffer.isReadable()) throw new DecoderException("Trailing DM Messenger payload bytes");
                context.enqueueWork(() -> {
                    if (!connection.isOpen() || connection.getPacketListener() != listener) return;
                    clientReceiver.accept(payload, connection);
                });
            } finally {
                raw.release();
            }
        }
    }
}
