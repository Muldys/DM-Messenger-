package dmmessenger.voice.plasmo;

import dmmessenger.voice.group.VoiceGroupControl;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class PvGroupsProtocolTest {
    @Test void officialAddonHandshakeFixtureAndSealedSuccessMatchTheNativeSerializer() throws Exception {
        byte[] fixture = HexFormat.of().parseHex("83a474797065a968616e647368616b65a9726571756573744964a3616263a77061796c6f6164c42682af70726f746f636f6c56657273696f6e01b26d696e50726f746f636f6c56657273696f6e01");
        var command = PvGroupsProtocol.command(UUID.randomUUID(), UUID.randomUUID(), fixture);
        assertEquals("handshake", command.type()); assertEquals("abc", command.requestId());
        assertArrayEquals(HexFormat.of().parseHex("a77375636365737380"), PvGroupsCodec.result("success"));
    }
    @Test void authenticatedActorAndCorrelationSurviveSettingsAndTheMaskNeverBecomesACredential() throws Exception {
        UUID actor = UUID.randomUUID(), session = UUID.randomUUID(), group = UUID.randomUUID();
        var body = new LinkedHashMap<String,Object>(); body.put("groupId", PvGroupsCodec.uuid(group));
        body.put("password", PvGroupsProtocol.MASK); body.put("persistent", false); body.put("permissions", List.of());
        var request = PvGroupsProtocol.command(actor, session, PvGroupsCodec.envelope("update_settings", "request", body)).request();
        assertEquals(actor, request.playerId()); assertEquals(session, request.sessionId()); assertEquals("request", request.requestId());
        assertNull(request.password());
        body.put("password", "");
        assertEquals("", PvGroupsProtocol.command(actor, session, PvGroupsCodec.envelope("update_settings", "request", body)).request().password());
        body.put("password", PvGroupsProtocol.MASK);
        assertEquals(PvGroupsProtocol.MASK, PvGroupsProtocol.command(actor, session, PvGroupsCodec.envelope("join", "request", body)).request().password());
        body.put("persistent", true);
        assertThrows(IOException.class, () -> PvGroupsProtocol.command(actor, session,
                PvGroupsCodec.envelope("update_settings", "request", body)), "Empty voice groups cannot be made persistent");
    }
    @Test void malformedNestedOrDuplicateAndOversizedInputsAreRejected() {
        assertThrows(IOException.class, () -> PvGroupsCodec.request(new byte[8193]));
        assertThrows(IOException.class, () -> PvGroupsCodec.read(HexFormat.of().parseHex("82a17801a17802")));
        assertThrows(IOException.class, () -> PvGroupsCodec.read(HexFormat.of().parseHex("dfffffffff")));
        assertThrows(IOException.class, () -> PvGroupsCodec.read(HexFormat.of().parseHex("a1ff")));
    }
    @Test void audioActivationAndLineKeepUserBindingsAcrossScopes() {
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        assertEquals(PlasmoPackets.groupActivationId(first), PlasmoPackets.groupActivationId(second));
        assertEquals(PlasmoPackets.groupLineId(first), PlasmoPackets.groupLineId(second));
        assertFalse(PlasmoPackets.groupActivation(first, 32).isProximity());
    }
}
