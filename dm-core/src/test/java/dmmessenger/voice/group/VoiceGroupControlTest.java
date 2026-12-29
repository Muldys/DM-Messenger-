package dmmessenger.voice.group;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class VoiceGroupControlTest {
    @Test void mappingIsStableAndReversibleWithoutDependingOnNames() {
        for (long id : new long[]{1, 12345, Long.MAX_VALUE}) assertEquals(id, VoiceGroupIds.toDmId(VoiceGroupIds.fromDmId(id)));
        assertNotEquals(VoiceGroupIds.fromDmId(1), VoiceGroupIds.fromDmId(2));
        assertEquals(-1, VoiceGroupIds.toDmId(UUID.randomUUID()));
        assertEquals(-1, VoiceGroupIds.toDmId(null));
        assertThrows(IllegalArgumentException.class, () -> VoiceGroupIds.fromDmId(0));
    }
    @Test void requestsDoNotExposePasswordOrGroupNameInDiagnostics() {
        var request = new VoiceGroupControl.Request(UUID.randomUUID(), UUID.randomUUID(), VoiceGroupControl.Action.CREATE,
                null, "private name", "do-not-log-this", null);
        assertFalse(request.toString().contains("do-not-log-this"));
        assertFalse(request.toString().contains("private name"));
        assertThrows(IllegalArgumentException.class, () -> new VoiceGroupControl.Snapshot(List.of(), UUID.randomUUID(), null, ""));
    }
}
