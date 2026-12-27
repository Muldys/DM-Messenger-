package dmmessenger.protocol;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class CallCodecsTest {
    private static final UUID CALL = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00");
    private static final UUID PLAYER = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final UUID SESSION = UUID.fromString("ffffffff-eeee-dddd-cccc-bbbbbbbbbbbb");

    @Test void allActionKindsRoundTripAndActorIsNotPartOfTheBody() {
        var actions = List.of(
                new CallMessages.CallAction(CallMessages.Action.INVITE, null, PLAYER, 0, false),
                new CallMessages.CallAction(CallMessages.Action.JOIN_PRIVATE, null, PLAYER, 0, false),
                new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 0, false, "general"),
                new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 0, false, "admin"),
                new CallMessages.CallAction(CallMessages.Action.LEAVE_CHANNEL, CALL, null, 0, false),
                new CallMessages.CallAction(CallMessages.Action.JOIN_ROOM, null, null, 7, false),
                new CallMessages.CallAction(CallMessages.Action.ACCEPT, CALL, null, 0, false),
                new CallMessages.CallAction(CallMessages.Action.DECLINE, CALL, null, 0, false),
                new CallMessages.CallAction(CallMessages.Action.END, CALL, null, 0, false),
                new CallMessages.CallAction(CallMessages.Action.LEAVE_ROOM, CALL, null, 0, false),
                new CallMessages.CallAction(CallMessages.Action.KICK, CALL, PLAYER, 0, false),
                new CallMessages.CallAction(CallMessages.Action.SET_MUTE, CALL, PLAYER, 0, true),
                new CallMessages.CallAction(CallMessages.Action.SET_DEAFEN, CALL, PLAYER, 0, false),
                new CallMessages.CallAction(CallMessages.Action.SET_CALLS_ALLOWED, null, null, 0, true),
                new CallMessages.CallAction(CallMessages.Action.SET_CALLS_ALLOWED, null, null, 0, false));
        for (var action : actions) assertEquals(action, roundTrip(V5Protocol.CALL_ACTION, action));
        assertEquals(19, V5Protocol.CALL_ACTION.id());
        assertEquals(20, V5Protocol.CALL_SNAPSHOT.id());
        assertEquals(10, CallMessages.Action.JOIN_PRIVATE.ordinal(), "Append new actions without renumbering older controls");
        assertEquals(11, CallMessages.Action.JOIN_CHANNEL.ordinal());
    }

    @Test void privateCallAndRoomSnapshotsRoundTripWithBoundedParticipants() {
        var first = participant(PLAYER, SESSION, "Alice", CallMessages.Role.OWNER);
        var second = participant(UUID.randomUUID(), UUID.randomUUID(), "Боб", CallMessages.Role.MEMBER);
        for (var state : List.of(CallMessages.State.INCOMING, CallMessages.State.OUTGOING, CallMessages.State.ACTIVE)) {
            var value = new CallMessages.CallSnapshot(state, CALL, 0, List.of(first, second), "");
            assertEquals(value, roundTrip(V5Protocol.CALL_SNAPSHOT, value));
        }
        var room = new CallMessages.CallSnapshot(CallMessages.State.ROOM, CALL, 42, List.of(first, second), "ready");
        assertEquals(room, roundTrip(V5Protocol.CALL_SNAPSHOT, room));
        var ended = new CallMessages.CallSnapshot(CallMessages.State.ENDED, CALL, 42, List.of(), "removed");
        assertEquals(ended, roundTrip(V5Protocol.CALL_SNAPSHOT, ended));
        var idle = new CallMessages.CallSnapshot(CallMessages.State.IDLE, null, 0, List.of(), "busy");
        assertEquals(idle, roundTrip(V5Protocol.CALL_SNAPSHOT, idle));
    }

    @Test void maximumRoomSnapshotFitsItsSingleBoundedPluginFrame() {
        var participants = IntStream.range(0, 64).mapToObj(index -> participant(
                new UUID(0, index), new UUID(1, index), "甲".repeat(64), CallMessages.Role.MEMBER)).toList();
        var snapshot = new CallMessages.CallSnapshot(CallMessages.State.ROOM, CALL, Long.MAX_VALUE, participants, "r".repeat(256));
        var frames = frames(V5Protocol.CALL_SNAPSHOT, snapshot);
        assertEquals(1, frames.size());
        assertTrue(frames.getFirst().length <= V5Frames.MAX_FRAME_BYTES);
        assertEquals(snapshot, roundTrip(V5Protocol.CALL_SNAPSHOT, snapshot));
        var channel = new CallMessages.CallSnapshot(CallMessages.State.CHANNEL, CALL, 0, participants, "r".repeat(256), true, CALL, null, "general");
        assertEquals(1, frames(V5Protocol.CALL_SNAPSHOT, channel).size());
        assertEquals(channel, roundTrip(V5Protocol.CALL_SNAPSHOT, channel));
    }

    @Test void callsAreOptionalAndOldNegotiationsRemainUnchanged() {
        assertEquals(15, V5Protocol.CAPABILITIES);
        assertEquals(V5Protocol.CAP_CALLS, V5Protocol.CAPABILITIES & V5Protocol.CAP_CALLS);
        var hello = new Messages.Hello(5, V5Protocol.CAPABILITIES | V5Protocol.CAP_CALLS);
        assertEquals(new Messages.Welcome(5, 15), V5Protocol.negotiate(hello).orElseThrow());
        assertEquals(new Messages.Welcome(5, 7), V5Protocol.negotiate(new Messages.Hello(5, 7)).orElseThrow());
        assertTrue(V5Protocol.accepts(new Messages.Welcome(5, 7 | V5Protocol.CAP_CALLS)));
        assertEquals(new Messages.Welcome(4, 1), ProtocolVersion.negotiate(new Messages.Hello(4, 1 | V5Protocol.CAP_CALLS)).orElseThrow());
        assertEquals(1, ProtocolVersion.SUPPORTED_CAPABILITIES);
        for (int id = 1; id <= 18; id++) assertNotNull(V5Protocol.type(id));
    }

    @Test void privateAudioEpochAndDisabledIncomingPreferenceSurviveWire() {
        var epoch = UUID.randomUUID();
        var snapshot = new CallMessages.CallSnapshot(CallMessages.State.ACTIVE, CALL, 0,
                List.of(participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER),
                        participant(UUID.randomUUID(), UUID.randomUUID(), "Bob", CallMessages.Role.MEMBER)),
                "", false, epoch);
        assertEquals(snapshot, roundTrip(V5Protocol.CALL_SNAPSHOT, snapshot));
        assertNotEquals(snapshot.conversationId(), snapshot.audioScopeId());
    }

    @Test void soloPrivateChannelRoundTripsIntendedPeerWithoutAddingThemToAudioMembership() {
        UUID peer = UUID.randomUUID();
        var waiting = new CallMessages.CallSnapshot(CallMessages.State.ACTIVE, CALL, 0,
                List.of(participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER)), "", true, UUID.randomUUID(), peer);
        assertEquals(waiting, roundTrip(V5Protocol.CALL_SNAPSHOT, waiting));
        assertEquals(peer, waiting.privatePeerId());
        assertEquals(List.of(PLAYER), waiting.participants().stream().map(CallMessages.Participant::playerId).toList());
        byte[] body = raw(buffer -> CallCodecs.SNAPSHOT.encode(buffer, waiting));
        for (int length = body.length - 38; length < body.length; length++) {
            byte[] truncated = java.util.Arrays.copyOf(body, length);
            assertThrows(WireDecodeException.class, () -> snapshot(truncated));
        }
    }

    @Test void privateChannelRequiresDistinctIntendedPeerAndGroupNeverCarriesOne() {
        var member = participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER);
        for (UUID peer : new UUID[]{null, PLAYER}) assertThrows(IllegalArgumentException.class,
                () -> new CallMessages.CallSnapshot(CallMessages.State.ACTIVE, CALL, 0, List.of(member), "", true, CALL, peer));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.ROOM,
                CALL, 1, List.of(member), "", true, CALL, UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_PRIVATE, null, null, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_PRIVATE, CALL, PLAYER, 0, false));
    }

    @Test void sharedChannelIdentityAndEndedMetadataRoundTripWithoutPrivatePeerOrGroup() {
        var member = participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER);
        for (String key : List.of("general", "admin")) {
            var joined = new CallMessages.CallSnapshot(CallMessages.State.CHANNEL, CALL, 0, List.of(member), "", true, UUID.randomUUID(), null, key);
            assertEquals(joined, roundTrip(V5Protocol.CALL_SNAPSHOT, joined));
            var ended = new CallMessages.CallSnapshot(CallMessages.State.ENDED, CALL, 0, List.of(), "ENDED", true, null, null, key);
            assertEquals(ended, roundTrip(V5Protocol.CALL_SNAPSHOT, ended));
        }
        assertEquals("", new CallMessages.CallAction(CallMessages.Action.END, CALL, null, 0, false).channelKey());
        assertEquals("", new CallMessages.CallSnapshot(CallMessages.State.IDLE, null, 0, List.of(), "").channelKey());
    }

    @Test void forgedSharedChannelKeysAndConflictingActionOrSnapshotMetadataAreRejected() {
        var member = participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER);
        for (String key : new String[]{"", "Admin", "custom", "group:1", "private", "general:1"}) {
            assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 0, false, key));
            assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.CHANNEL, CALL, 0, List.of(member), "", true, CALL, null, key));
        }
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, CALL, null, 0, false, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, PLAYER, 0, false, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 1, false, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.LEAVE_CHANNEL, CALL, null, 0, false, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.CHANNEL, CALL, 1, List.of(member), "", true, CALL, null, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.CHANNEL, CALL, 0, List.of(member), "", true, CALL, PLAYER, "admin"));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.ROOM, CALL, 1, List.of(member), "", true, CALL, null, "admin"));
        for (String key : List.of("custom", "Admin", "general:1")) assertThrows(WireDecodeException.class, () -> action(raw(buffer -> {
            buffer.writeVarInt(CallMessages.Action.JOIN_CHANNEL.ordinal()); uuid(buffer, null); uuid(buffer, null);
            buffer.writeVarLong(0); buffer.writeBoolean(false); buffer.writeString(key);
        })));
        var joined = new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 0, false, "admin");
        byte[] encoded = raw(buffer -> CallCodecs.ACTION.encode(buffer, joined));
        assertThrows(WireDecodeException.class, () -> action(java.util.Arrays.copyOf(encoded, encoded.length - 1)));
    }

    @Test void unknownActionsEnumsAndNonBooleanFlagsAreRejected() {
        assertThrows(WireDecodeException.class, () -> action(raw(buffer -> buffer.writeVarInt(99))));
        byte[] nonBoolean = raw(buffer -> {
            buffer.writeVarInt(CallMessages.Action.INVITE.ordinal()); buffer.writeVarInt(2);
        });
        assertThrows(WireDecodeException.class, () -> action(nonBoolean));
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> buffer.writeVarInt(99))));
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> {
            roomPrefix(buffer, 1); writeParticipant(buffer, PLAYER, SESSION, "name", 99);
        })));
    }

    @Test void malformedNonCanonicalAndTruncatedUuidBodiesAreRejected() {
        for (String id : List.of("wrong", "1-1-1-1-1", "11223344-5566-7788-99AA-BBCCDDEEFF00")) {
            assertThrows(WireDecodeException.class, () -> action(raw(buffer -> {
                buffer.writeVarInt(CallMessages.Action.ACCEPT.ordinal()); buffer.writeBoolean(true); buffer.writeString(id);
            })));
        }
        byte[] encoded = raw(buffer -> CallCodecs.ACTION.encode(buffer,
                new CallMessages.CallAction(CallMessages.Action.ACCEPT, CALL, null, 0, false)));
        for (int length = 0; length < encoded.length; length++) {
            byte[] truncated = java.util.Arrays.copyOf(encoded, length);
            assertThrows(WireDecodeException.class, () -> action(truncated));
        }
    }

    @Test void forgedParticipantCountsAndDuplicatePlayersAreRejectedBeforeAdmission() {
        for (int count : new int[]{-1, 65, Integer.MAX_VALUE}) {
            assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> roomPrefix(buffer, count))));
        }
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> {
            roomPrefix(buffer, 64); buffer.writeBoolean(false);
        })));
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> {
            roomPrefix(buffer, 2);
            writeParticipant(buffer, PLAYER, SESSION, "Alice", 0);
            writeParticipant(buffer, PLAYER, UUID.randomUUID(), "Forged duplicate", 0);
            buffer.writeString("");
        })));
    }

    @Test void oversizeTextAndInvalidActionCombinationsAreRejected() {
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> {
            roomPrefix(buffer, 1); writeParticipant(buffer, PLAYER, SESSION, "n".repeat(65), 0); buffer.writeString("");
        })));
        assertThrows(WireDecodeException.class, () -> snapshot(raw(buffer -> {
            buffer.writeVarInt(CallMessages.State.IDLE.ordinal()); uuid(buffer, null); buffer.writeVarLong(0);
            buffer.writeVarInt(0); buffer.writeString("r".repeat(257));
        })));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.ACCEPT, null, null, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.INVITE, CALL, PLAYER, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_ROOM, null, PLAYER, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.END, CALL, null, 0, true));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallAction(CallMessages.Action.JOIN_ROOM, null, null, -1, false));
    }

    @Test void oversizedAndTrailingFramedBodiesAndWrongDirectionAreRejected() {
        var invite = new CallMessages.CallAction(CallMessages.Action.INVITE, null, PLAYER, 0, false);
        byte[] frame = frames(V5Protocol.CALL_ACTION, invite).getFirst();
        var quota = new V5Frames.Quota(2 * V5Protocol.MAX_BODY_BYTES);
        try (var reader = new V5Frames.Reader(V5Protocol.Direction.SERVER_TO_CLIENT, quota)) {
            assertThrows(WireDecodeException.class, () -> reader.accept(frame, true, 0));
        }
        byte[] trailing = java.util.Arrays.copyOf(frame, frame.length + 1);
        ByteBuffer.wrap(trailing).putInt(5, trailing.length - V5Frames.HEADER_BYTES);
        try (var reader = new V5Frames.Reader(V5Protocol.Direction.CLIENT_TO_SERVER, quota)) {
            assertThrows(WireDecodeException.class, () -> reader.accept(trailing, true, 0));
        }
        byte[] oversized = ByteBuffer.allocate(V5Frames.HEADER_BYTES + 129).put((byte) 19).putInt(1).putInt(129).put((byte) 0).array();
        try (var reader = new V5Frames.Reader(V5Protocol.Direction.CLIENT_TO_SERVER, quota)) {
            assertThrows(WireDecodeException.class, () -> reader.accept(oversized, true, 0));
        }
    }

    @Test void snapshotCopiesParticipantListAndRejectsSemanticallyInvalidStates() {
        var participants = new ArrayList<>(List.of(participant(PLAYER, SESSION, "Alice", CallMessages.Role.MEMBER)));
        var room = new CallMessages.CallSnapshot(CallMessages.State.ROOM, CALL, 1, participants, "");
        participants.clear(); assertEquals(1, room.participants().size());
        assertThrows(UnsupportedOperationException.class, () -> room.participants().clear());
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.ROOM, CALL, 0, List.of(), ""));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.ACTIVE, CALL, 0, List.of(), ""));
        assertThrows(IllegalArgumentException.class, () -> new CallMessages.CallSnapshot(CallMessages.State.IDLE, CALL, 0, List.of(), ""));
    }

    private static CallMessages.Participant participant(UUID player, UUID session, String name, CallMessages.Role role) {
        return new CallMessages.Participant(player, session, name, role, false, false);
    }
    private static void roomPrefix(WireBuffer buffer, int count) {
        buffer.writeVarInt(CallMessages.State.ROOM.ordinal()); uuid(buffer, CALL); buffer.writeVarLong(1); buffer.writeVarInt(count);
    }
    private static void writeParticipant(WireBuffer buffer, UUID player, UUID session, String name, int role) {
        uuid(buffer, player); uuid(buffer, session); buffer.writeString(name); buffer.writeVarInt(role); buffer.writeBoolean(false); buffer.writeBoolean(false);
    }
    private static void uuid(WireBuffer buffer, UUID value) { buffer.writeBoolean(value != null); if (value != null) buffer.writeString(value.toString()); }
    private static byte[] raw(Consumer<WireBuffer> writer) {
        var bytes = ByteBuffer.allocate(32700); writer.accept(WireBuffer.wrap(bytes));
        return java.util.Arrays.copyOf(bytes.array(), bytes.position());
    }
    private static CallMessages.CallAction action(byte[] bytes) { return CallCodecs.ACTION.decode(WireBuffer.wrap(ByteBuffer.wrap(bytes))); }
    private static CallMessages.CallSnapshot snapshot(byte[] bytes) { return CallCodecs.SNAPSHOT.decode(WireBuffer.wrap(ByteBuffer.wrap(bytes))); }
    private static <T> List<byte[]> frames(V5Protocol.Type<T> type, T value) {
        var frames = new ArrayList<byte[]>(); new V5Frames.Sender(type.direction()).send(type, value, frames::add); return frames;
    }
    private static <T> Object roundTrip(V5Protocol.Type<T> type, T value) {
        try (var reader = new V5Frames.Reader(type.direction(), new V5Frames.Quota(2 * V5Protocol.MAX_BODY_BYTES))) {
            V5Protocol.Message<?> message = null;
            for (byte[] frame : frames(type, value)) message = reader.accept(frame, !type.handshake(), 0);
            assertNotNull(message); assertSame(type, message.type()); return message.value();
        }
    }
}
