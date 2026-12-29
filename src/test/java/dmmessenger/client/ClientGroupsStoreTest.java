package dmmessenger.client;

import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import static dmmessenger.client.ClientGroupsStore.VoiceAvailability.*;
import static org.junit.jupiter.api.Assertions.*;

class ClientGroupsStoreTest {
    private final ClientGroupsStore store = ClientGroupsStore.get();
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }
    @BeforeEach void reset() { store.reset(); }

    @Test void recordingWaitsForServerAndTracksUnsolicitedVoiceChanges() {
        assertEquals(UNKNOWN, store.voiceAvailability("group:7"));
        store.expectVoiceDetails(7);
        store.onDetails(details(7, true));
        assertEquals(ALLOWED, store.voiceAvailability("group:7"));
        store.onDetails(details(7, false));
        assertEquals(DISABLED, store.voiceAvailability("group:7"));
        store.onDetails(details(7, true));
        assertEquals(ALLOWED, store.voiceAvailability("group:7"));
        // A messenger request must not navigate the independent group management screen.
        assertNull(store.currentDetails());
    }

    @Test void anotherGroupReplyDoesNotReplaceManagementTargetButStillUpdatesRecordingGate() {
        store.expectDetails(7);
        store.onDetails(details(7, true));
        store.expectDetails(8);
        store.onDetails(details(9, false));
        assertEquals(7, store.currentDetails().groupId());
        assertEquals(DISABLED, store.voiceAvailability("group:9"));
        store.onDetails(details(8, true));
        assertEquals(8, store.currentDetails().groupId());
    }

    @Test void reentryRemovalAndDisconnectClearCachedVoicePermission() {
        store.onDetails(details(7, true));
        store.expectVoiceDetails(7);
        assertEquals(UNKNOWN, store.voiceAvailability("group:7"));
        store.onDetails(details(7, true));
        store.onSnapshot(new GroupsSnapshotPayload(5, List.of(), List.of(), "", false, false));
        assertEquals(UNKNOWN, store.voiceAvailability("group:7"));
        store.onDetails(details(7, true));
        store.reset();
        assertEquals(UNKNOWN, store.voiceAvailability("group:7"));
        assertEquals(ALLOWED, store.voiceAvailability("general"));
        assertEquals(DISABLED, store.voiceAvailability("group:invalid"));
    }

    private static GroupDetailsPayload details(long id, boolean enabled) {
        return new GroupDetailsPayload(id, "Group", "owner", "Owner", false, enabled, 0x55ffff, List.of());
    }
}
