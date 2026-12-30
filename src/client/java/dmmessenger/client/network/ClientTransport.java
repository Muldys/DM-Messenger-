package dmmessenger.client.network;

import dmmessenger.DMMessenger;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.client.ClientCallStore;
import dmmessenger.client.ClientFallbackMessenger;
import dmmessenger.protocol.CallMessages;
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
import java.util.function.BiConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import dmmessenger.network.CustomPacketPayload;

import static dmmessenger.protocol.V5Protocol.Direction.CLIENT_TO_SERVER;
import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;

/** Selects the negotiated transport for the current client play connection. */
public final class ClientTransport {
    private static Session session;
    private static ClientPlatform platform;

    private ClientTransport() { }

    public static void initialize(ClientPlatform hooks, BiConsumer<CustomPacketPayload, Minecraft> onPayload, Runnable resetState) {
        platform = hooks;
        hooks.registerPayload(PaperFramePayload.ID, PaperFramePayload.CODEC);
        platform.registerReceiver(PaperFramePayload.ID, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.PAPER) return;
            CustomPacketPayload decoded = receivePaper(current, payload);
            if (decoded != null) onPayload.accept(decoded, Minecraft.getInstance());
        });
        platform.registerReceiver(dmmessenger.network.ServerFragmentPayload.ID, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.FABRIC || !current.ready) return;
            try {
                var message = current.fabricFragmentReader.accept(payload.bytes(), true, System.nanoTime());
                if (message == null) return;
                CustomPacketPayload decoded = decodeMessage(current, message);
                if (decoded != null) onPayload.accept(decoded, Minecraft.getInstance());
            } catch (WireDecodeException invalid) { }
        });
        platform.registerReceiver(WelcomePayload.ID, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.FABRIC || current.ready) return;
            if (ProtocolVersion.accepts(payload.toProtocol())) {
                current.capabilities = payload.capabilities();
                current.ready = true;
                ClientFallbackMessenger.serverReady();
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

        hooks.onJoin(handler -> {
            if (session != null) { session.reader.close(); session.fabricFragmentReader.close(); }
            session = new Session(handler);
            resetState.run();
        });
        hooks.onDisconnect(handler -> {
            if (session == null || session.handler != handler) return;
            session.reader.close();
            session.fabricFragmentReader.close();
            session = null;
            resetState.run();
        });
        // Fabric announces its play channels after invoking JOIN. Wait for that send and the server's advertisement.
        hooks.onTick(client -> {
            Session current = session;
            if (current == null || current.handler != client.getConnection()) return;
            current.reader.expire(System.nanoTime());
            current.fabricFragmentReader.expire(System.nanoTime());
            tryHandshake(current, resetState);
        });
    }

    public static boolean serverReady() {
        Session current = session;
        return current != null && current.ready && current.handler == Minecraft.getInstance().getConnection();
    }

    public static boolean canSend(CustomPacketPayload.Type<?> type) {
        Session current = session;
        if (current == null || !current.ready || current.handler != Minecraft.getInstance().getConnection()) {
            return false;
        }
        return platform.canSend(current.transport == Transport.PAPER ? PaperFramePayload.ID
                : type.equals(VoiceSendPayload.ID) ? dmmessenger.network.VoiceFragmentPayload.ID : type);
    }

    public static boolean supportsVoiceAvailability() {
        Session current = session;
        return current != null && current.ready && current.supportsVoiceAvailability();
    }

    public static boolean supportsCalls() {
        Session current = session;
        return current != null && current.ready && current.transport == Transport.PAPER
                && current.handler == Minecraft.getInstance().getConnection()
                && (current.capabilities & V5Protocol.CAP_CALLS) != 0
                && dmmessenger.client.LiveVoiceClientController.supportsDmVoiceScopes()
                && !platform.externalVoiceClientInstalled();
    }

    public static boolean sendCall(CallMessages.CallAction action) {
        if (!supportsCalls() || !platform.canSend(PaperFramePayload.ID)) return false;
        session.send(V5Protocol.CALL_ACTION, action);
        return true;
    }

    public static void send(CustomPacketPayload payload) {
        if (!canSend(payload.type())) return;
        Session current = session;
        if (current.transport == Transport.FABRIC) {
            if (payload instanceof VoiceSendPayload voice) {
                current.framer.send(V5Protocol.VOICE_SEND, voice.toProtocol(),
                        frame -> platform.send(current.handler, new dmmessenger.network.VoiceFragmentPayload(frame)));
            } else platform.send(current.handler, payload);
            return;
        }
        if (payload instanceof TabChatSendPayload value) current.send(V5Protocol.TAB_CHAT_SEND, value.toProtocol());
        else if (payload instanceof GroupActionPayload value) current.send(V5Protocol.GROUP_ACTION, value.toProtocol());
        else if (payload instanceof MessengerActionPayload value) current.send(V5Protocol.MESSENGER_ACTION, value.toProtocol());
        else if (payload instanceof VoiceSendPayload value) current.send(V5Protocol.VOICE_SEND, value.toProtocol());
        else if (payload instanceof VoiceRequestPayload value) current.send(V5Protocol.VOICE_REQUEST, value.toProtocol());
        else throw new IllegalArgumentException("Invalid client payload " + payload.type());
    }

    private static void tryHandshake(Session current, Runnable resetState) {
        boolean paper = platform.canSend(PaperFramePayload.ID);
        boolean fabric = platform.canSend(HelloPayload.ID);
        if ((current.transport == Transport.PAPER && paper) || (current.transport == Transport.FABRIC && fabric)) return;
        current.transport = null;
        current.reader.close();
        current.fabricFragmentReader.close();
        current.capabilities = 0;
        if (current.ready) {
            current.ready = false;
            resetState.run();
        }
        if (paper) {
            current.transport = Transport.PAPER;
            int capabilities = V5Protocol.CAPABILITIES;
            if (platform.externalVoiceClientInstalled()) capabilities &= ~V5Protocol.CAP_CALLS;
            current.send(V5Protocol.HELLO, new Messages.Hello(V5Protocol.VERSION, capabilities));
        } else if (fabric) {
            current.transport = Transport.FABRIC;
            platform.send(current.handler, new HelloPayload(HelloPayload.PROTOCOL, HelloPayload.SUPPORTED_CAPABILITIES));
        }
    }

    private static <T extends CustomPacketPayload> void registerFabric(CustomPacketPayload.Type<T> id,
                                                                  BiConsumer<CustomPacketPayload, Minecraft> onPayload) {
        platform.registerReceiver(id, (payload, context) -> {
            Session current = sessionFor(context);
            if (current == null || current.transport != Transport.FABRIC || !current.ready) return;
            onPayload.accept(payload, Minecraft.getInstance());
        });
    }

    private static Session sessionFor(ClientPacketListener connection) {
        Session current = session;
        return current != null && current.handler == connection
                && connection == Minecraft.getInstance().getConnection() ? current : null;
    }

    private static CustomPacketPayload receivePaper(Session current, PaperFramePayload frame) {
        V5Protocol.Message<?> message;
        try {
            message = current.reader.accept(frame.bytes(), current.ready, System.nanoTime());
        } catch (WireDecodeException exception) {
            return null;
        }
        if (message == null) return null;
        return decodeMessage(current, message);
    }

    private static CustomPacketPayload decodeMessage(Session current, V5Protocol.Message<?> message) {
        Object body = message.value();
        if (body instanceof Messages.Welcome value) {
                if (V5Protocol.accepts(value)) {
                    current.capabilities = value.capabilities();
                    current.ready = true;
                    ClientFallbackMessenger.serverReady();
                    DMMessenger.LOGGER.info("DM Messenger: Paper protocol {} ready", value.protocol());
                }
                return null;
        }
        if (body instanceof Messages.TabsSync value) return TabsSyncPayload.fromProtocol(value);
        if (body instanceof Messages.TabMessage<?> value) return decodeTab(current.handler, value);
        if (body instanceof Messages.OpenGroupsGui value) return OpenGroupsGuiPayload.fromProtocol(value);
        if (body instanceof Messages.GroupsSnapshot value) return GroupsSnapshotPayload.fromProtocol(value);
        if (body instanceof Messages.GroupDetails value) return GroupDetailsPayload.fromProtocol(value);
        if (body instanceof Messages.OpenMessenger value) return OpenMessengerPayload.fromProtocol(value);
        if (body instanceof Messages.MessengerDialogs value) return MessengerDialogsPayload.fromProtocol(value);
        if (body instanceof Messages.MessengerHistory value) return MessengerHistoryPayload.fromProtocol(value);
        if (body instanceof Messages.MessengerEvent value) return MessengerEventPayload.fromProtocol(value);
        if (body instanceof Messages.VoiceAvailability value) return current.supportsVoiceAvailability() ? new VoiceAvailabilityPayload(value) : null;
        if (body instanceof Messages.VoiceData value) return VoiceDataPayload.fromProtocol(value);
        if (body instanceof CallMessages.CallSnapshot value) {
                if ((current.capabilities & V5Protocol.CAP_CALLS) != 0 && !platform.externalVoiceClientInstalled())
                    ClientCallStore.handle(value);
        }
        return null;
    }

    private static TabMessagePayload decodeTab(ClientPacketListener handler, Messages.TabMessage<?> value) {
        try {
            return new TabMessagePayload(value.tabId(), ComponentJson.decode((String) value.message()));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private enum Transport { PAPER, FABRIC }

    private static final class Session {
        private final ClientPacketListener handler;
        private final V5Frames.Reader reader = new V5Frames.Reader(SERVER_TO_CLIENT, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES));
        private final V5Frames.Reader fabricFragmentReader = new V5Frames.Reader(SERVER_TO_CLIENT, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES));
        private final V5Frames.Sender framer = new V5Frames.Sender(CLIENT_TO_SERVER);
        private Transport transport;
        private int capabilities;
        private boolean ready;

        private Session(ClientPacketListener handler) {
            this.handler = handler;
        }

        private boolean supportsVoiceAvailability() {
            int flag = transport == Transport.PAPER ? V5Protocol.CAP_VOICE_AVAILABILITY : ProtocolVersion.CAP_VOICE_AVAILABILITY;
            return (capabilities & flag) != 0;
        }

        private <T> void send(V5Protocol.Type<T> type, T value) {
            try {
                framer.send(type, value, bytes -> platform.send(handler, new PaperFramePayload(bytes)));
            } catch (IllegalArgumentException exception) {
                DMMessenger.LOGGER.warn("DM Messenger: could not send message type {}: {}", type.id(), exception.getMessage());
            }
        }
    }
}
