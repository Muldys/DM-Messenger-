package dmmessenger.protocol;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static dmmessenger.protocol.V5Protocol.Direction.CLIENT_TO_SERVER;
import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;

/** Portable protocol carried by a single play-state plugin channel. */
public final class V5Protocol {
    public static final String CHANNEL = "dm_messenger:paper_v5";
    public static final int VERSION = 5;
    public static final int CAP_FRAGMENTS = 1;
    public static final int CAP_COMPONENT_JSON = 1 << 1;
    public static final int CAP_VOICE_AVAILABILITY = 1 << 2;
    /** Optional private calls and group voice rooms; negotiated independently of proximity voice. */
    public static final int CAP_CALLS = 1 << 3;
    public static final int REQUIRED_CAPABILITIES = CAP_FRAGMENTS | CAP_COMPONENT_JSON;
    public static final int CAPABILITIES = REQUIRED_CAPABILITIES | CAP_VOICE_AVAILABILITY | CAP_CALLS;
    public static final int MAX_BODY_BYTES = WireLimits.MAX_VOICE_BYTES + 1024;
    private static final int MAX_ACTION_BYTES = 8192;
    private static final int MAX_COMPONENT_BODY_BYTES = 6 * WireLimits.MAX_STRING + 10;

    public static final Type<Messages.Hello> HELLO = new Type<>(1, CLIENT_TO_SERVER, 10, V4Codecs.HELLO);
    public static final Type<Messages.Welcome> WELCOME = new Type<>(2, SERVER_TO_CLIENT, 10, V4Codecs.WELCOME);
    public static final Type<Messages.TabChatSend> TAB_CHAT_SEND =
            new Type<>(3, CLIENT_TO_SERVER, MAX_ACTION_BYTES, V4Codecs.TAB_CHAT_SEND);
    public static final Type<Messages.GroupAction> GROUP_ACTION =
            new Type<>(4, CLIENT_TO_SERVER, MAX_ACTION_BYTES, V4Codecs.GROUP_ACTION);
    public static final Type<Messages.MessengerAction> MESSENGER_ACTION =
            new Type<>(5, CLIENT_TO_SERVER, MAX_ACTION_BYTES, V4Codecs.MESSENGER_ACTION);
    public static final Type<Messages.VoiceSend> VOICE_SEND =
            new Type<>(6, CLIENT_TO_SERVER, MAX_BODY_BYTES, V4Codecs.VOICE_SEND);
    public static final Type<Messages.VoiceRequest> VOICE_REQUEST =
            new Type<>(7, CLIENT_TO_SERVER, 10, V4Codecs.VOICE_REQUEST);
    public static final Type<Messages.TabsSync> TABS_SYNC =
            new Type<>(8, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.TABS_SYNC);
    public static final Type<Messages.TabMessage<String>> TAB_MESSAGE =
            new Type<>(9, SERVER_TO_CLIENT, MAX_COMPONENT_BODY_BYTES,
                    V4Codecs.tabMessage(WireCodec.of(WireBuffer::writeString, WireBuffer::readString)));
    public static final Type<Messages.OpenGroupsGui> OPEN_GROUPS_GUI =
            new Type<>(10, SERVER_TO_CLIENT, 5, V4Codecs.OPEN_GROUPS_GUI);
    public static final Type<Messages.GroupsSnapshot> GROUPS_SNAPSHOT =
            new Type<>(11, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.GROUPS_SNAPSHOT);
    public static final Type<Messages.GroupDetails> GROUP_DETAILS =
            new Type<>(12, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.GROUP_DETAILS);
    public static final Type<Messages.OpenMessenger> OPEN_MESSENGER =
            new Type<>(13, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.OPEN_MESSENGER);
    public static final Type<Messages.MessengerDialogs> MESSENGER_DIALOGS =
            new Type<>(14, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.MESSENGER_DIALOGS);
    public static final Type<Messages.MessengerHistory> MESSENGER_HISTORY =
            new Type<>(15, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.MESSENGER_HISTORY);
    public static final Type<Messages.MessengerEvent> MESSENGER_EVENT =
            new Type<>(16, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.MESSENGER_EVENT);
    public static final Type<Messages.VoiceData> VOICE_DATA =
            new Type<>(17, SERVER_TO_CLIENT, MAX_BODY_BYTES, V4Codecs.VOICE_DATA);
    public static final Type<Messages.VoiceAvailability> VOICE_AVAILABILITY =
            new Type<>(18, SERVER_TO_CLIENT, 4, V4Codecs.VOICE_AVAILABILITY);
    public static final Type<CallMessages.CallAction> CALL_ACTION =
            new Type<>(19, CLIENT_TO_SERVER, 128, CallCodecs.ACTION);
    public static final Type<CallMessages.CallSnapshot> CALL_SNAPSHOT =
            new Type<>(20, SERVER_TO_CLIENT, 32700, CallCodecs.SNAPSHOT);

    private static final Map<Integer, Type<?>> TYPES = List.of(
            HELLO, WELCOME, TAB_CHAT_SEND, GROUP_ACTION, MESSENGER_ACTION, VOICE_SEND, VOICE_REQUEST,
            TABS_SYNC, TAB_MESSAGE, OPEN_GROUPS_GUI, GROUPS_SNAPSHOT, GROUP_DETAILS, OPEN_MESSENGER,
            MESSENGER_DIALOGS, MESSENGER_HISTORY, MESSENGER_EVENT, VOICE_DATA, VOICE_AVAILABILITY,
            CALL_ACTION, CALL_SNAPSHOT
    ).stream().collect(Collectors.toUnmodifiableMap(Type::id, Function.identity()));

    private V5Protocol() { }

    public static Optional<Messages.Welcome> negotiate(Messages.Hello hello) {
        if (hello.protocol() != VERSION || hello.capabilities() < 0
                || (hello.capabilities() & REQUIRED_CAPABILITIES) != REQUIRED_CAPABILITIES) {
            return Optional.empty();
        }
        return Optional.of(new Messages.Welcome(VERSION, hello.capabilities() & CAPABILITIES));
    }

    public static boolean accepts(Messages.Welcome welcome) {
        int flags = welcome.capabilities();
        return welcome.protocol() == VERSION && (flags & REQUIRED_CAPABILITIES) == REQUIRED_CAPABILITIES
                && (flags & ~CAPABILITIES) == 0;
    }

    static Type<?> type(int id) {
        return TYPES.get(id);
    }

    public enum Direction { CLIENT_TO_SERVER, SERVER_TO_CLIENT }

    public static final class Type<T> {
        private final int id;
        private final Direction direction;
        private final int maxBodyBytes;
        private final WireCodec<T> codec;

        private Type(int id, Direction direction, int maxBodyBytes, WireCodec<T> codec) {
            this.id = id;
            this.direction = direction;
            this.maxBodyBytes = maxBodyBytes;
            this.codec = codec;
        }

        public int id() { return id; }

        public Direction direction() { return direction; }

        int maxBodyBytes() { return maxBodyBytes; }

        WireCodec<T> codec() { return codec; }

        public boolean handshake() { return this == HELLO || this == WELCOME; }
    }

    public record Message<T>(Type<T> type, T value) { }
}
