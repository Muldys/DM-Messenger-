package dmmessenger.forge;

import dmmessenger.network.*;
import dmmessenger.security.PacketIngressGuard;
import dmmessenger.server.ServerController;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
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
    private static volatile ServerState serverState;
    private static boolean initialized;

    private record ServerState(ServerController controller, PacketIngressGuard ingress) { }

    private ForgeNetwork() { }

    public static synchronized void initialize() {
        if (initialized) return;
        initialized = true;
        serverbound(HelloPayload.ID, HelloPayload.CODEC, ServerController::receive);
        serverbound(TabChatSendPayload.ID, TabChatSendPayload.CODEC, ServerController::receive);
        serverbound(GroupActionPayload.ID, GroupActionPayload.CODEC, ServerController::receive);
        serverbound(MessengerActionPayload.ID, MessengerActionPayload.CODEC, ServerController::receive);
        serverbound(VoiceSendPayload.ID, VoiceSendPayload.CODEC, ServerController::receive);
        serverbound(VoiceRequestPayload.ID, VoiceRequestPayload.CODEC, ServerController::receive);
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

    @FunctionalInterface
    private interface ServerReceiver<T> {
        void receive(ServerController controller, ServerPlayerEntity player, T payload);
    }

    private static <T extends CustomPayload> void serverbound(CustomPayload.Id<T> id,
            PacketCodec<RegistryByteBuf, T> codec, ServerReceiver<T> receiver) {
        PayloadType<T> type = define(id, codec);
        type.serverbound = true;
        type.serverReceiver = receiver;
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

    public static void activateServer(ServerController controller) {
        var runtime = java.util.Objects.requireNonNull(controller.runtime(), "runtime");
        serverState = new ServerState(controller, new PacketIngressGuard(runtime.requestGuard(), runtime::securityOptions));
        FabricPacketIngress.activate(serverState.ingress());
    }

    public static void deactivateServer() {
        FabricPacketIngress.close();
        serverState = null;
    }

    public static boolean isRegistered(Identifier id) { return PAYLOADS.containsKey(id); }

    public static boolean isServerActive() { return serverState != null; }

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

    public static void sendToPlayer(ServerPlayerEntity player, CustomPayload payload) {
        ClientConnection connection = player.networkHandler.getConnection();
        if (!canSend(connection, payload.getId())) return;
        PayloadType<?> type = type(payload.getId());
        if (!type.clientbound) throw new IllegalArgumentException("Not a server response: " + payload.getId());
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
        private ServerReceiver<T> serverReceiver;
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
            ServerState state = context.isServerSide() ? serverState : null;
            ServerPlayerEntity sender = context.isServerSide() ? context.getSender() : null;
            try {
                if (context.isServerSide()) {
                    if (!serverbound || serverReceiver == null || state == null || sender == null
                            || sender.networkHandler != listener) return;
                } else if (!clientbound || clientReceiver == null) {
                    return;
                }
                // Forge preserves registry context when wrapping a PLAY payload's raw bytes.
                if (!(raw instanceof RegistryByteBuf buffer)) return;
                T payload;
                try {
                    payload = codec.decode(buffer);
                    if (buffer.isReadable()) throw new DecoderException("Trailing DM Messenger payload bytes");
                } catch (RuntimeException error) {
                    if (state != null && sender != null && !FabricPacketIngress.malformed())
                        state.ingress.malformed(sender.getUuid());
                    throw error;
                }
                context.enqueueWork(() -> {
                    if (!connection.isOpen() || connection.getPacketListener() != listener) return;
                    if (context.isServerSide()) {
                        if (serverState != state || sender.isDisconnected() || sender.getServer() == null
                                || sender.getServer().getPlayerManager().getPlayer(sender.getUuid()) != sender) return;
                        serverReceiver.receive(state.controller, sender, payload);
                    } else {
                        clientReceiver.accept(payload, connection);
                    }
                });
            } finally {
                raw.release();
            }
        }
    }
}
