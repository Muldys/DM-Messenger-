package dmmessenger.network;

import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.FriendlyByteBuf;

/** Keeps the existing channel IDs and wire messages on Minecraft 1.20.1. */
public final class PayloadRegistry {
    private static final Map<CustomPacketPayload.Type<?>, StreamCodec<FriendlyByteBuf, ?>> CODECS = new ConcurrentHashMap<>();
    private static final dmmessenger.protocol.V5Frames.Sender CLIENTBOUND_FRAMER =
            new dmmessenger.protocol.V5Frames.Sender(dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT);

    static {
        register(HelloPayload.ID, HelloPayload.CODEC);
        register(WelcomePayload.ID, WelcomePayload.CODEC);
        register(TabChatSendPayload.ID, TabChatSendPayload.CODEC);
        register(TabsSyncPayload.ID, TabsSyncPayload.CODEC);
        register(TabMessagePayload.ID, TabMessagePayload.CODEC);
        register(OpenGroupsGuiPayload.ID, OpenGroupsGuiPayload.CODEC);
        register(GroupActionPayload.ID, GroupActionPayload.CODEC);
        register(GroupsSnapshotPayload.ID, GroupsSnapshotPayload.CODEC);
        register(GroupDetailsPayload.ID, GroupDetailsPayload.CODEC);
        register(OpenMessengerPayload.ID, OpenMessengerPayload.CODEC);
        register(MessengerActionPayload.ID, MessengerActionPayload.CODEC);
        register(MessengerDialogsPayload.ID, MessengerDialogsPayload.CODEC);
        register(MessengerHistoryPayload.ID, MessengerHistoryPayload.CODEC);
        register(MessengerEventPayload.ID, MessengerEventPayload.CODEC);
        register(VoiceSendPayload.ID, VoiceSendPayload.CODEC);
        register(VoiceRequestPayload.ID, VoiceRequestPayload.CODEC);
        register(VoiceDataPayload.ID, VoiceDataPayload.CODEC);
        register(VoiceAvailabilityPayload.ID, VoiceAvailabilityPayload.CODEC);
        register(HudPolicyPayload.ID, HudPolicyPayload.CODEC);
        register(CreatorProfilePayload.ID, CreatorProfilePayload.CODEC);
        register(VoiceFragmentPayload.ID, VoiceFragmentPayload.CODEC);
        register(ServerFragmentPayload.ID, ServerFragmentPayload.CODEC);
    }

    private PayloadRegistry() { }

    public static <T extends CustomPacketPayload> void register(CustomPacketPayload.Type<T> id, StreamCodec<FriendlyByteBuf, T> codec) {
        var old = CODECS.putIfAbsent(id, codec);
        if (old != null && old != codec) throw new IllegalStateException("Duplicate DM channel: " + id.id());
    }

    @SuppressWarnings("unchecked")
    public static <T extends CustomPacketPayload> StreamCodec<FriendlyByteBuf, T> codec(CustomPacketPayload.Type<T> id) {
        var codec = CODECS.get(id);
        if (codec == null) throw new IllegalArgumentException("Unknown DM channel: " + id.id());
        return (StreamCodec<FriendlyByteBuf, T>) codec;
    }

    public static <T extends CustomPacketPayload> T decode(CustomPacketPayload.Type<T> id, FriendlyByteBuf buffer) {
        return codec(id).decode(buffer);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static FriendlyByteBuf encode(CustomPacketPayload payload) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ((StreamCodec) codec(payload.type())).encode(buffer, payload);
            return buffer;
        } catch (RuntimeException error) {
            buffer.release();
            throw error;
        }
    }

    /** Called on the server thread; every legacy packet remains below 32 KiB. */
    public static synchronized void sendClientbound(CustomPacketPayload payload,
            java.util.function.BiConsumer<net.minecraft.resources.ResourceLocation, FriendlyByteBuf> send) {
        FriendlyByteBuf encoded = encode(payload);
        if (encoded.readableBytes() <= dmmessenger.protocol.V5Frames.MAX_FRAME_BYTES) {
            send.accept(payload.type().id(), encoded);
            return;
        }
        encoded.release();
        var sender = CLIENTBOUND_FRAMER;
        java.util.function.Consumer<byte[]> frames = bytes -> send.accept(ServerFragmentPayload.ID.id(), encode(new ServerFragmentPayload(bytes)));
        if (payload instanceof VoiceDataPayload value) sender.send(dmmessenger.protocol.V5Protocol.VOICE_DATA, value.toProtocol(), frames);
        else if (payload instanceof MessengerHistoryPayload value) sender.send(dmmessenger.protocol.V5Protocol.MESSENGER_HISTORY, value.toProtocol(), frames);
        else if (payload instanceof MessengerDialogsPayload value) sender.send(dmmessenger.protocol.V5Protocol.MESSENGER_DIALOGS, value.toProtocol(), frames);
        else if (payload instanceof MessengerEventPayload value) sender.send(dmmessenger.protocol.V5Protocol.MESSENGER_EVENT, value.toProtocol(), frames);
        else if (payload instanceof GroupsSnapshotPayload value) sender.send(dmmessenger.protocol.V5Protocol.GROUPS_SNAPSHOT, value.toProtocol(), frames);
        else if (payload instanceof GroupDetailsPayload value) sender.send(dmmessenger.protocol.V5Protocol.GROUP_DETAILS, value.toProtocol(), frames);
        else if (payload instanceof TabsSyncPayload value) sender.send(dmmessenger.protocol.V5Protocol.TABS_SYNC, value.toProtocol(), frames);
        else if (payload instanceof TabMessagePayload value) sender.send(dmmessenger.protocol.V5Protocol.TAB_MESSAGE,
                new dmmessenger.protocol.Messages.TabMessage<>(value.tabId(), net.minecraft.network.chat.Component.Serializer.toJson(value.message())), frames);
        else throw new IllegalArgumentException("Payload exceeds legacy transport limits: " + payload.type().id());
    }
}
