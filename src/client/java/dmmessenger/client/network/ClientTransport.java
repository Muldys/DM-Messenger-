package dmmessenger.client.network;

import dmmessenger.DMMessenger;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.HelloPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.OpenGroupsGuiPayload;
import dmmessenger.network.OpenMessengerPayload;
import dmmessenger.network.TabChatSendPayload;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceAvailabilityPayload;
import dmmessenger.network.VoiceDataPayload;
import dmmessenger.network.VoiceRequestPayload;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.network.WelcomePayload;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.ProtocolVersion;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.protocol.WireDecodeException;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.CustomPayload;

import java.util.function.BiConsumer;

import static dmmessenger.protocol.V5Protocol.Direction.CLIENT_TO_SERVER;
import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;

/** Selects the negotiated transport for the current Fabric client play connection. */
public final class ClientTransport {
    private static Session session;

    private ClientTransport() { }

    public static void initialize(BiConsumer<CustomPayload, MinecraftClient> onPayload, Runnable resetState) {
        PayloadTypeRegistry.playC2S().register(PaperFramePayload.ID, PaperFramePayload.CODEC);
        PayloadTypeRegistry.playS2C().register(PaperFramePayload.ID, PaperFramePayload.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(PaperFramePayload.ID, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.PAPER) return;
            CustomPayload decoded = receivePaper(current, payload);
            if (decoded != null) onPayload.accept(decoded, context.client());
        });
        ClientPlayNetworking.registerGlobalReceiver(WelcomePayload.ID, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.FABRIC || current.ready) return;
            if (ProtocolVersion.accepts(payload.toProtocol())) {
                current.capabilities = payload.capabilities();
                current.ready = true;
                DMMessenger.LOGGER.info("DM Messenger: Fabric protocol {} ready", payload.protocol());
            }
        });
        registerFabric(TabsSyncPayload.ID, onPayload);
        registerFabric(TabMessagePayload.ID, onPayload);
        registerFabric(OpenGroupsGuiPayload.ID, onPayload);
        registerFabric(GroupsSnapshotPayload.ID, onPayload);
        registerFabric(GroupDetailsPayload.ID, onPayload);
        registerFabric(OpenMessengerPayload.ID, onPayload);
        registerFabric(MessengerDialogsPayload.ID, onPayload);
        registerFabric(MessengerHistoryPayload.ID, onPayload);
        registerFabric(MessengerEventPayload.ID, onPayload);
        registerFabric(VoiceAvailabilityPayload.ID, onPayload);
        registerFabric(VoiceDataPayload.ID, onPayload);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (session != null) session.reader.close();
            session = new Session(handler, sender);
            resetState.run();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            if (session == null || session.handler != handler) return;
            session.reader.close();
            session = null;
            resetState.run();
        }));
        // Fabric announces its play channels after invoking JOIN. Wait for that send and the server's advertisement.
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Session current = session;
            if (current == null || current.handler != client.getNetworkHandler()) return;
            current.reader.expire(System.nanoTime());
            tryHandshake(current, resetState);
        });
    }

    public static boolean canSend(CustomPayload.Id<?> type) {
        Session current = session;
        if (current == null || !current.ready || current.handler != MinecraftClient.getInstance().getNetworkHandler()) {
            return false;
        }
        return ClientPlayNetworking.canSend(current.transport == Transport.PAPER ? PaperFramePayload.ID : type);
    }

    public static boolean supportsVoiceAvailability() {
        Session current = session;
        return current != null && current.ready && current.supportsVoiceAvailability();
    }

    public static void send(CustomPayload payload) {
        if (!canSend(payload.getId())) return;
        Session current = session;
        if (current.transport == Transport.FABRIC) {
            current.sender.sendPacket(payload);
            return;
        }
        switch (payload) {
            case TabChatSendPayload value -> current.send(V5Protocol.TAB_CHAT_SEND, value.toProtocol());
            case GroupActionPayload value -> current.send(V5Protocol.GROUP_ACTION, value.toProtocol());
            case MessengerActionPayload value -> current.send(V5Protocol.MESSENGER_ACTION, value.toProtocol());
            case VoiceSendPayload value -> current.send(V5Protocol.VOICE_SEND, value.toProtocol());
            case VoiceRequestPayload value -> current.send(V5Protocol.VOICE_REQUEST, value.toProtocol());
            default -> throw new IllegalArgumentException("Invalid client payload " + payload.getId());
        }
    }

    private static void tryHandshake(Session current, Runnable resetState) {
        boolean paper = ClientPlayNetworking.canSend(PaperFramePayload.ID);
        boolean fabric = ClientPlayNetworking.canSend(HelloPayload.ID);
        if ((current.transport == Transport.PAPER && paper) || (current.transport == Transport.FABRIC && fabric)) return;
        current.transport = null;
        current.reader.close();
        current.capabilities = 0;
        if (current.ready) {
            current.ready = false;
            resetState.run();
        }
        if (paper) {
            current.transport = Transport.PAPER;
            current.send(V5Protocol.HELLO, new Messages.Hello(V5Protocol.VERSION, V5Protocol.CAPABILITIES));
        } else if (fabric) {
            current.transport = Transport.FABRIC;
            current.sender.sendPacket(new HelloPayload(HelloPayload.PROTOCOL, HelloPayload.SUPPORTED_CAPABILITIES));
        }
    }

    private static <T extends CustomPayload> void registerFabric(CustomPayload.Id<T> id,
                                                                  BiConsumer<CustomPayload, MinecraftClient> onPayload) {
        ClientPlayNetworking.registerGlobalReceiver(id, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.FABRIC || !current.ready) return;
            onPayload.accept(payload, context.client());
        });
    }

    private static Session sessionFor(ClientPlayNetworking.Context context) {
        Session current = session;
        return current != null && current.sender == context.responseSender()
                && current.handler == context.client().getNetworkHandler() ? current : null;
    }

    private static CustomPayload receivePaper(Session current, PaperFramePayload frame) {
        V5Protocol.Message<?> message;
        try {
            message = current.reader.accept(frame.bytes(), current.ready, System.nanoTime());
        } catch (WireDecodeException exception) {
            return null;
        }
        if (message == null) return null;
        return switch (message.value()) {
            case Messages.Welcome value -> {
                if (V5Protocol.accepts(value)) {
                    current.capabilities = value.capabilities();
                    current.ready = true;
                    DMMessenger.LOGGER.info("DM Messenger: Paper protocol {} ready", value.protocol());
                }
                yield null;
            }
            case Messages.TabsSync value -> TabsSyncPayload.fromProtocol(value);
            case Messages.TabMessage<?> value -> decodeTab(current.handler, value);
            case Messages.OpenGroupsGui value -> OpenGroupsGuiPayload.fromProtocol(value);
            case Messages.GroupsSnapshot value -> GroupsSnapshotPayload.fromProtocol(value);
            case Messages.GroupDetails value -> GroupDetailsPayload.fromProtocol(value);
            case Messages.OpenMessenger value -> OpenMessengerPayload.fromProtocol(value);
            case Messages.MessengerDialogs value -> MessengerDialogsPayload.fromProtocol(value);
            case Messages.MessengerHistory value -> MessengerHistoryPayload.fromProtocol(value);
            case Messages.MessengerEvent value -> MessengerEventPayload.fromProtocol(value);
            case Messages.VoiceAvailability value -> current.supportsVoiceAvailability() ? new VoiceAvailabilityPayload(value) : null;
            case Messages.VoiceData value -> VoiceDataPayload.fromProtocol(value);
            default -> null;
        };
    }

    private static TabMessagePayload decodeTab(ClientPlayNetworkHandler handler, Messages.TabMessage<?> value) {
        try {
            return new TabMessagePayload(value.tabId(), ComponentJson.decode((String) value.message(), handler.getRegistryManager()));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private enum Transport { PAPER, FABRIC }

    private static final class Session {
        private final ClientPlayNetworkHandler handler;
        private final PacketSender sender;
        private final V5Frames.Reader reader = new V5Frames.Reader(SERVER_TO_CLIENT, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES));
        private final V5Frames.Sender framer = new V5Frames.Sender(CLIENT_TO_SERVER);
        private Transport transport;
        private int capabilities;
        private boolean ready;

        private Session(ClientPlayNetworkHandler handler, PacketSender sender) {
            this.handler = handler;
            this.sender = sender;
        }

        private boolean supportsVoiceAvailability() {
            int flag = transport == Transport.PAPER ? V5Protocol.CAP_VOICE_AVAILABILITY : ProtocolVersion.CAP_VOICE_AVAILABILITY;
            return (capabilities & flag) != 0;
        }

        private <T> void send(V5Protocol.Type<T> type, T value) {
            try {
                framer.send(type, value, bytes -> sender.sendPacket(new PaperFramePayload(bytes)));
            } catch (IllegalArgumentException exception) {
                DMMessenger.LOGGER.warn("DM Messenger: could not send message type {}: {}", type.id(), exception.getMessage());
            }
        }
    }
}
