package dmmessenger.forge;

import dmmessenger.network.*;
import dmmessenger.security.PacketIngressGuard;
import dmmessenger.server.ServerController;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.event.EventNetworkChannel;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;


import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Optional plugin channels using the same identifiers and bytes as Fabric and Paper. */
public final class ForgeNetwork {
    private static final Map<ResourceLocation, PayloadType<?>> PAYLOADS = new LinkedHashMap<>();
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
        serverbound(VoiceFragmentPayload.ID, VoiceFragmentPayload.CODEC, ServerController::receive);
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
        clientbound(HudPolicyPayload.ID, HudPolicyPayload.CODEC);
        clientbound(CreatorProfilePayload.ID, CreatorProfilePayload.CODEC);
        clientbound(ServerFragmentPayload.ID, ServerFragmentPayload.CODEC);
    }

    @FunctionalInterface
    private interface ServerReceiver<T> {
        void receive(ServerController controller, ServerPlayer player, T payload);
    }

    private static <T extends CustomPacketPayload> void serverbound(CustomPacketPayload.Type<T> id,
            StreamCodec<FriendlyByteBuf, T> codec, ServerReceiver<T> receiver) {
        PayloadType<T> type = define(id, codec);
        type.serverbound = true;
        type.serverReceiver = receiver;
    }

    private static <T extends CustomPacketPayload> void clientbound(CustomPacketPayload.Type<T> id,
            StreamCodec<FriendlyByteBuf, T> codec) {
        define(id, codec).clientbound = true;
    }

    /** Additional bridge payloads can travel in both directions. */
    public static synchronized <T extends CustomPacketPayload> void registerPayload(CustomPacketPayload.Type<T> id,
            StreamCodec<FriendlyByteBuf, T> codec) {
        PayloadType<T> type = define(id, codec);
        type.serverbound = true;
        type.clientbound = true;
    }

    public static synchronized <T extends CustomPacketPayload> void registerClientReceiver(CustomPacketPayload.Type<T> id,
            BiConsumer<T, Connection> receiver) {
        type(id).clientReceiver = java.util.Objects.requireNonNull(receiver, "receiver");
    }

    private static <T extends CustomPacketPayload> PayloadType<T> define(CustomPacketPayload.Type<T> id,
            StreamCodec<FriendlyByteBuf, T> codec) {
        PayloadRegistry.register(id, codec);
        if (PAYLOADS.containsKey(id.id())) return type(id);
        PayloadType<T> type = new PayloadType<>(id, codec);
        PAYLOADS.put(id.id(), type);
        type.channel.addListener((NetworkEvent event) -> type.receive(event));
        return type;
    }

    @SuppressWarnings("unchecked")
    private static <T extends CustomPacketPayload> PayloadType<T> type(CustomPacketPayload.Type<T> id) {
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

    public static boolean isRegistered(ResourceLocation id) { return PAYLOADS.containsKey(id); }

    public static boolean isServerActive() { return serverState != null; }

    public static boolean canSend(Connection connection, CustomPacketPayload.Type<?> id) {
        return connection != null && connection.isConnected()
                && type(id).channel.isRemotePresent(connection);
    }

    public static void send(Connection connection, CustomPacketPayload payload) {
        if (!canSend(connection, payload.type())) return;
        PayloadType<?> type = type(payload.type());
        if (!type.serverbound) throw new IllegalArgumentException("Not a client request: " + payload.type());
        sendTyped(connection, payload, type);
    }

    public static void sendVoiceControl(Connection connection, CustomPacketPayload payload) {
        String channel = payload.type().id().toString();
        if (!channel.equals("voicechat:request_secret") && !channel.equals("voicechat:update_state"))
            throw new IllegalArgumentException("Not an optional voice control request");
        if (connection == null || !connection.isConnected()) return;
        PayloadType<?> type = type(payload.type());
        if (!type.serverbound) throw new IllegalArgumentException("Not a client request");
        sendTyped(connection, payload, type);
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        Connection connection = player.connection.connection;
        if (!canSend(connection, payload.type())) return;
        PayloadType<?> type = type(payload.type());
        if (!type.clientbound) throw new IllegalArgumentException("Not a server response: " + payload.type());
        PayloadRegistry.sendClientbound(payload, (id, buffer) ->
                connection.send(new ClientboundCustomPayloadPacket(id, buffer)));
    }

    @SuppressWarnings("unchecked")
    private static <T extends CustomPacketPayload> void sendTyped(Connection connection, CustomPacketPayload payload,
            PayloadType<T> type) {
        // Forge's PLAY builder supplies the connection's registry-aware buffer during encoding.
        var buffer = PayloadRegistry.encode(payload);
        if (connection.getSending() == PacketFlow.SERVERBOUND)
            connection.send(new ServerboundCustomPayloadPacket(type.id.id(), buffer));
        else connection.send(new ClientboundCustomPayloadPacket(type.id.id(), buffer));
    }

    private static final class PayloadType<T extends CustomPacketPayload> {
        private final CustomPacketPayload.Type<T> id;
        private final StreamCodec<FriendlyByteBuf, T> codec;
        private final EventNetworkChannel channel;
        private boolean serverbound;
        private boolean clientbound;
        private ServerReceiver<T> serverReceiver;
        private BiConsumer<T, Connection> clientReceiver;

        private PayloadType(CustomPacketPayload.Type<T> id, StreamCodec<FriendlyByteBuf, T> codec) {
            this.id = id;
            this.codec = codec;
            this.channel = NetworkRegistry.newEventChannel(id.id(), () -> "5", version -> true, version -> true);
        }

        private void receive(NetworkEvent event) {
            var context = event.getSource().get();
            context.setPacketHandled(true);
            var raw = event.getPayload();
            if (raw == null) return;
            Connection connection = context.getNetworkManager();
            var listener = connection.getPacketListener();
            ServerState state = context.getDirection().getReceptionSide().isServer() ? serverState : null;
            ServerPlayer sender = context.getDirection().getReceptionSide().isServer() ? context.getSender() : null;
            long admission = state != null && sender != null ? state.controller.packetAdmission(sender) : 0L;
            try {
                if (context.getDirection().getReceptionSide().isServer()) {
                    if (!serverbound || serverReceiver == null || state == null || sender == null
                            || sender.connection != listener) return;
                } else if (!clientbound || clientReceiver == null) {
                    return;
                }
                // Decode while the packet still owns the legacy PLAY buffer.
                FriendlyByteBuf buffer = raw;
                if (sender != null) {
                    FabricPacketIngress.enter(sender);
                    FabricPacketIngress.beforeDecode(buffer.readableBytes());
                    if (!id.equals(HelloPayload.ID) && admission == 0L) return;
                }
                T payload;
                try {
                    payload = codec.decode(buffer);
                    if (buffer.isReadable()) throw new DecoderException("Trailing DM Messenger payload bytes");
                } catch (RuntimeException error) {
                    if (state != null && sender != null && !FabricPacketIngress.malformed())
                        state.ingress.malformed(sender.getUUID());
                    throw error;
                }
                context.enqueueWork(() -> {
                    if (!connection.isConnected() || connection.getPacketListener() != listener) return;
                    if (context.getDirection().getReceptionSide().isServer()) {
                        if (serverState != state || sender.hasDisconnected() || sender.level().getServer() == null
                                || sender.level().getServer().getPlayerList().getPlayer(sender.getUUID()) != sender) return;
                        if (!(payload instanceof HelloPayload)
                                && !state.controller.packetStillAdmitted(sender, admission)) return;
                        serverReceiver.receive(state.controller, sender, payload);
                    } else {
                        clientReceiver.accept(payload, connection);
                    }
                });
            } finally {
                if (sender != null) FabricPacketIngress.exit();
                // The Minecraft packet owns the received buffer; decode completed synchronously.
            }
        }
    }
}
