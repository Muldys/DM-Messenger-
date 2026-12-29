package dmmessenger.protocol;

import java.util.ArrayList;
import java.util.UUID;

/** Bounded optional call-control bodies. Existing v4/v5 message bodies are unchanged. */
public final class CallCodecs {
    private CallCodecs() { }

    public static final WireCodec<CallMessages.CallAction> ACTION = WireCodec.of((buffer, value) -> {
        buffer.writeVarInt(value.action().ordinal());
        uuid(buffer, value.conversationId()); uuid(buffer, value.targetPlayer());
        buffer.writeVarLong(value.groupId()); buffer.writeBoolean(value.value()); buffer.writeString(value.channelKey(), CallMessages.MAX_CHANNEL_KEY_CHARS);
    }, buffer -> validated(() -> new CallMessages.CallAction(
            enumeration(buffer, CallMessages.Action.values()), uuid(buffer), uuid(buffer), buffer.readVarLong(), bool(buffer),
            buffer.readString(CallMessages.MAX_CHANNEL_KEY_CHARS))));

    public static final WireCodec<CallMessages.CallSnapshot> SNAPSHOT = WireCodec.of((buffer, value) -> {
        buffer.writeVarInt(value.state().ordinal()); uuid(buffer, value.conversationId());
        buffer.writeVarLong(value.groupId()); buffer.writeVarInt(value.participants().size());
        for (var participant : value.participants()) {
            uuid(buffer, participant.playerId()); uuid(buffer, participant.sessionId());
            buffer.writeString(participant.name(), CallMessages.MAX_NAME_CHARS);
            buffer.writeVarInt(participant.role().ordinal()); buffer.writeBoolean(participant.muted()); buffer.writeBoolean(participant.deafened());
        }
        buffer.writeString(value.reason(), CallMessages.MAX_REASON_CHARS);
        buffer.writeBoolean(value.callsAllowed()); uuid(buffer, value.audioScopeId()); uuid(buffer, value.privatePeerId());
        buffer.writeString(value.channelKey(), CallMessages.MAX_CHANNEL_KEY_CHARS);
        buffer.writeVarInt(value.groupMode());
    }, buffer -> validated(() -> {
        var state = enumeration(buffer, CallMessages.State.values()); UUID id = uuid(buffer);
        long group = buffer.readVarLong(); int count = buffer.readVarInt();
        if (count < 0 || count > CallMessages.MAX_PARTICIPANTS) throw new WireDecodeException("Invalid call participant count");
        // Even a malformed entry needs several bytes; reject forged counts before allocation.
        if (count > buffer.readableBytes()) throw new WireDecodeException("Truncated participant list");
        var participants = new ArrayList<CallMessages.Participant>(count);
        for (int i = 0; i < count; i++) participants.add(new CallMessages.Participant(uuid(buffer), uuid(buffer),
                buffer.readString(CallMessages.MAX_NAME_CHARS), enumeration(buffer, CallMessages.Role.values()), bool(buffer), bool(buffer)));
        return new CallMessages.CallSnapshot(state, id, group, participants, buffer.readString(CallMessages.MAX_REASON_CHARS),
                bool(buffer), uuid(buffer), uuid(buffer), buffer.readString(CallMessages.MAX_CHANNEL_KEY_CHARS), buffer.readVarInt());
    }));

    private static void uuid(WireBuffer buffer, UUID id) {
        buffer.writeBoolean(id != null);
        if (id != null) buffer.writeString(id.toString(), 36);
    }
    private static UUID uuid(WireBuffer buffer) {
        if (!bool(buffer)) return null;
        String text = buffer.readString(36);
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IllegalArgumentException("UUID must be canonical");
        return id;
    }
    private static boolean bool(WireBuffer buffer) {
        if (buffer.readableBytes() == 0) throw new WireDecodeException("Truncated boolean");
        int value = buffer.readUnsignedByte();
        if (value != 0 && value != 1) throw new WireDecodeException("Invalid boolean");
        return value == 1;
    }
    private static <E> E enumeration(WireBuffer buffer, E[] values) {
        int ordinal = buffer.readVarInt();
        if (ordinal < 0 || ordinal >= values.length) throw new WireDecodeException("Unknown call enum value");
        return values[ordinal];
    }
    private static <T> T validated(java.util.function.Supplier<T> decoder) {
        try { return decoder.get(); }
        catch (IllegalArgumentException | NullPointerException error) { throw new WireDecodeException("Invalid call body: " + error.getMessage()); }
    }
}
