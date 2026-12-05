package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VoiceMessageAuthorTest {
    private static final String PEER = "d0ab5678-90ab-cdef-0123-456789abcdef";

    @Test
    void storedAccountNameTakesPrecedenceOverDialogAndViewerNames() {
        assertEquals("Old_Account", VoiceMessageAuthor.resolve("Old_Account", false, PEER, "CurrentAccount", "Self"));
        assertEquals("Old_Account", VoiceMessageAuthor.resolve("Old_Account", true, "group:8", "Group", "Self"));
    }

    @Test
    void acceptsKnownLegacyVoiceBodies() {
        assertEquals("Alice", VoiceMessageAuthor.resolve("[L] Alice: Voice message", false, "general", "General", "Self"));
        assertEquals("Alice", VoiceMessageAuthor.resolve("[Г] Alice: Voice message", false, "general", "Общий чат", "Self"));
        assertEquals("Alice", VoiceMessageAuthor.resolve("Alice: [▶ Голосовое 0:05]", false, "group:8", "Group", "Self"));
    }

    @Test
    void fallsBackToViewerForOutgoingAndToPeerForIncomingPrivateVoice() {
        assertEquals("Self", VoiceMessageAuthor.resolve("Voice message", true, "group:8", "Group", "Self"));
        assertEquals("Alice", VoiceMessageAuthor.resolve("Голосовое (0:05)", false, PEER, "Alice", "Self"));
        assertEquals("", VoiceMessageAuthor.resolve("Voice message", false, "group:8", "Group", "Self"));
        assertEquals("", VoiceMessageAuthor.resolve("Voice message", false, PEER, "D0AB5678", "Self"));
    }

    @Test
    void rejectsUnrecognizedFormattingAndInvalidNames() {
        assertEquals("", VoiceMessageAuthor.resolve("Alice: arbitrary text", false, "group:8", "Group", "Self"));
        assertEquals("", VoiceMessageAuthor.resolve("[VIP] Alice: Voice message", false, "group:8", "Group", "Self"));
        assertEquals("", VoiceMessageAuthor.resolve("abcdefghijklmnopq: Voice message", false, "group:8", "Group", "Self"));
        assertEquals("", VoiceMessageAuthor.resolve(null, true, PEER, "Alice", "§aSelf"));
        assertEquals("", VoiceMessageAuthor.resolve(null, false, "general:local", "General", "Self"));
    }
}
