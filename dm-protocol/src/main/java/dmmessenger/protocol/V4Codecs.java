package dmmessenger.protocol;

import static dmmessenger.protocol.WireLimits.*;

/** Payload bodies for protocol version 4. Channel identifiers and framing belong to the transport. */
public final class V4Codecs {
    public static final WireCodec<Messages.Hello> HELLO = WireCodec.of((buffer, value) -> {
        buffer.writeVarInt(value.protocol());
        buffer.writeVarInt(value.capabilities());
    }, buffer -> new Messages.Hello(buffer.readVarInt(), buffer.readVarInt()));

    public static final WireCodec<Messages.Welcome> WELCOME = WireCodec.of((buffer, value) -> {
        buffer.writeVarInt(value.protocol());
        buffer.writeVarInt(value.capabilities());
    }, buffer -> new Messages.Welcome(buffer.readVarInt(), buffer.readVarInt()));

    public static final WireCodec<Messages.GroupAction> GROUP_ACTION = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.action(), MAX_ACTION);
        buffer.writeVarLong(value.groupId());
        buffer.writeString(value.arg1(), MAX_GROUP_ARGUMENT);
        buffer.writeString(value.arg2(), MAX_PASSWORD);
    }, buffer -> new Messages.GroupAction(buffer.readString(MAX_ACTION), buffer.readVarLong(),
            buffer.readString(MAX_GROUP_ARGUMENT), buffer.readString(MAX_PASSWORD)));

    public static final WireCodec<Messages.MemberEntry> MEMBER_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.uuid());
        buffer.writeString(value.name());
        buffer.writeBoolean(value.moderator());
    }, buffer -> new Messages.MemberEntry(buffer.readString(), buffer.readString(), buffer.readBoolean()));

    public static final WireCodec<Messages.GroupDetails> GROUP_DETAILS = WireCodec.of((buffer, value) -> {
        buffer.writeVarLong(value.groupId());
        buffer.writeString(value.name());
        buffer.writeString(value.ownerUuid());
        buffer.writeString(value.ownerName());
        buffer.writeBoolean(value.hasPassword());
        buffer.writeBoolean(value.voiceEnabled());
        buffer.writeInt(value.chatColor());
        buffer.writeList(value.members(), MEMBER_ENTRY);
        buffer.writeVarInt(value.groupMode());
    }, buffer -> new Messages.GroupDetails(buffer.readVarLong(), buffer.readString(), buffer.readString(),
            buffer.readString(), buffer.readBoolean(), buffer.readBoolean(), buffer.readInt(),
            buffer.readList(MEMBER_ENTRY), groupMode(buffer)));

    public static final WireCodec<Messages.GroupEntry> GROUP_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeVarLong(value.id());
        buffer.writeString(value.name());
        buffer.writeString(value.ownerUuid());
        buffer.writeString(value.ownerName());
        buffer.writeBoolean(value.hasPassword());
        buffer.writeVarInt(value.memberCount());
        buffer.writeBoolean(value.isMember());
        buffer.writeInt(value.chatColor());
    }, buffer -> new Messages.GroupEntry(buffer.readVarLong(), buffer.readString(), buffer.readString(),
            buffer.readString(), buffer.readBoolean(), buffer.readVarInt(), buffer.readBoolean(), buffer.readInt()));

    public static final WireCodec<Messages.GroupsSnapshot> GROUPS_SNAPSHOT = WireCodec.of((buffer, value) -> {
        buffer.writeVarInt(value.maxGroups());
        buffer.writeList(value.myGroups(), GROUP_ENTRY);
        buffer.writeList(value.searchResults(), GROUP_ENTRY);
        buffer.writeString(value.statusMessage());
        buffer.writeBoolean(value.isError());
        buffer.writeBoolean(value.canAdminDelete());
    }, buffer -> new Messages.GroupsSnapshot(buffer.readVarInt(), buffer.readList(GROUP_ENTRY),
            buffer.readList(GROUP_ENTRY), buffer.readString(), buffer.readBoolean(), buffer.readBoolean()));

    public static final WireCodec<Messages.MessengerAction> MESSENGER_ACTION = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.action(), MAX_ACTION);
        buffer.writeString(value.targetUuid(), MAX_TARGET);
        buffer.writeVarLong(value.beforeId());
        buffer.writeString(value.text(), MAX_TEXT);
    }, buffer -> new Messages.MessengerAction(buffer.readString(MAX_ACTION), buffer.readString(MAX_TARGET),
            buffer.readVarLong(), buffer.readString(MAX_TEXT)));

    public static final WireCodec<Messages.DialogEntry> DIALOG_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.peerUuid());
        buffer.writeString(value.peerName());
        buffer.writeString(value.peerPrefix());
        buffer.writeBoolean(value.online());
        buffer.writeString(value.lastPreview());
        buffer.writeVarLong(value.lastMessageAt());
        buffer.writeVarInt(value.unreadCount());
    }, buffer -> new Messages.DialogEntry(buffer.readString(), buffer.readString(), buffer.readString(),
            buffer.readBoolean(), buffer.readString(), buffer.readVarLong(), buffer.readVarInt()));

    public static final WireCodec<Messages.PlayerSearchEntry> PLAYER_SEARCH_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.uuid());
        buffer.writeString(value.name());
        buffer.writeString(value.prefix());
        buffer.writeBoolean(value.online());
    }, buffer -> new Messages.PlayerSearchEntry(buffer.readString(), buffer.readString(), buffer.readString(),
            buffer.readBoolean()));

    public static final WireCodec<Messages.MessengerDialogs> MESSENGER_DIALOGS = WireCodec.of((buffer, value) -> {
        buffer.writeList(value.dialogs(), DIALOG_ENTRY);
        buffer.writeList(value.searchResults(), PLAYER_SEARCH_ENTRY);
    }, buffer -> new Messages.MessengerDialogs(buffer.readList(DIALOG_ENTRY), buffer.readList(PLAYER_SEARCH_ENTRY)));

    public static final WireCodec<Messages.MessageEntry> MESSAGE_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeVarLong(value.id());
        buffer.writeBoolean(value.outgoing());
        buffer.writeString(value.body());
        buffer.writeVarLong(value.voiceId());
        buffer.writeVarInt(value.voiceDurationMs());
        buffer.writeVarLong(value.createdAt());
        buffer.writeBoolean(value.read());
    }, buffer -> new Messages.MessageEntry(buffer.readVarLong(), buffer.readBoolean(), buffer.readString(),
            buffer.readVarLong(), buffer.readVarInt(), buffer.readVarLong(), buffer.readBoolean()));

    public static final WireCodec<Messages.MessengerEvent> MESSENGER_EVENT = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.peerUuid());
        buffer.writeString(value.peerName());
        buffer.writeString(value.peerPrefix());
        buffer.writeBoolean(value.online());
        MESSAGE_ENTRY.encode(buffer, value.message());
    }, buffer -> new Messages.MessengerEvent(buffer.readString(), buffer.readString(), buffer.readString(),
            buffer.readBoolean(), MESSAGE_ENTRY.decode(buffer)));

    public static final WireCodec<Messages.MessengerHistory> MESSENGER_HISTORY = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.peerUuid());
        buffer.writeString(value.peerName());
        buffer.writeString(value.peerPrefix());
        buffer.writeBoolean(value.online());
        buffer.writeBoolean(value.hasMore());
        buffer.writeList(value.messages(), MESSAGE_ENTRY);
    }, buffer -> new Messages.MessengerHistory(buffer.readString(), buffer.readString(), buffer.readString(),
            buffer.readBoolean(), buffer.readBoolean(), buffer.readList(MESSAGE_ENTRY)));

    public static final WireCodec<Messages.OpenGroupsGui> OPEN_GROUPS_GUI = WireCodec.of(
            (buffer, value) -> buffer.writeVarInt(value.nonce()), buffer -> new Messages.OpenGroupsGui(buffer.readVarInt()));

    public static final WireCodec<Messages.OpenMessenger> OPEN_MESSENGER = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.initialPeerUuid());
        buffer.writeString(value.initialPeerName());
    }, buffer -> new Messages.OpenMessenger(buffer.readString(), buffer.readString()));

    public static final WireCodec<Messages.TabChatSend> TAB_CHAT_SEND = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.tabId(), MAX_TARGET);
        buffer.writeString(value.message(), MAX_TEXT);
    }, buffer -> new Messages.TabChatSend(buffer.readString(MAX_TARGET), buffer.readString(MAX_TEXT)));

    public static final WireCodec<Messages.TabEntry> TAB_ENTRY = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.id());
        buffer.writeString(value.displayName());
        buffer.writeString(value.defaultChannel());
        buffer.writeBoolean(value.unreadCounter());
        buffer.writeInt(value.chatColor());
    }, buffer -> new Messages.TabEntry(buffer.readString(), buffer.readString(), buffer.readString(),
            buffer.readBoolean(), buffer.readInt()));

    public static final WireCodec<Messages.TabsSync> TABS_SYNC = WireCodec.of(
            (buffer, value) -> buffer.writeList(value.tabs(), TAB_ENTRY),
            buffer -> new Messages.TabsSync(buffer.readList(TAB_ENTRY)));

    public static final WireCodec<Messages.VoiceAvailability> VOICE_AVAILABILITY = WireCodec.of((buffer, value) -> {
        buffer.writeBoolean(value.local());
        buffer.writeBoolean(value.global());
        buffer.writeBoolean(value.admin());
        buffer.writeBoolean(value.groups());
    }, buffer -> new Messages.VoiceAvailability(buffer.readBoolean(), buffer.readBoolean(),
            buffer.readBoolean(), buffer.readBoolean()));

    public static final WireCodec<Messages.VoiceData> VOICE_DATA = WireCodec.of((buffer, value) -> {
        buffer.writeVarLong(value.voiceId());
        buffer.writeVarInt(value.durationMs());
        buffer.writeByteArray(value.audioData(), MAX_VOICE_BYTES);
    }, buffer -> new Messages.VoiceData(buffer.readVarLong(), buffer.readVarInt(), buffer.readByteArray(MAX_VOICE_BYTES)));

    public static final WireCodec<Messages.VoiceRequest> VOICE_REQUEST = WireCodec.of(
            (buffer, value) -> buffer.writeVarLong(value.voiceId()), buffer -> new Messages.VoiceRequest(buffer.readVarLong()));

    public static final WireCodec<Messages.VoiceSend> VOICE_SEND = WireCodec.of((buffer, value) -> {
        buffer.writeString(value.targetUuid(), MAX_TARGET);
        buffer.writeVarInt(value.durationMs());
        buffer.writeByteArray(value.audioData(), MAX_VOICE_BYTES);
    }, buffer -> new Messages.VoiceSend(buffer.readString(MAX_TARGET), buffer.readVarInt(),
            buffer.readByteArray(MAX_VOICE_BYTES)));

    private V4Codecs() { }
    private static int groupMode(WireBuffer buffer) {
        int mode = buffer.readVarInt();
        if (mode < 0 || mode > 2) throw new WireDecodeException("Unknown group voice mode");
        return mode;
    }

    public static <T> WireCodec<Messages.TabMessage<T>> tabMessage(WireCodec<T> textCodec) {
        return WireCodec.of((buffer, value) -> {
            buffer.writeString(value.tabId());
            textCodec.encode(buffer, value.message());
        }, buffer -> new Messages.TabMessage<>(buffer.readString(), textCodec.decode(buffer)));
    }
}
