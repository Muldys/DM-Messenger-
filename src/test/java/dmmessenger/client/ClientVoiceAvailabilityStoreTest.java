package dmmessenger.client;

import dmmessenger.protocol.Messages;
import org.junit.jupiter.api.Test;

import static dmmessenger.client.ClientGroupsStore.VoiceAvailability.ALLOWED;
import static dmmessenger.client.ClientGroupsStore.VoiceAvailability.DISABLED;
import static dmmessenger.client.ClientGroupsStore.VoiceAvailability.UNKNOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientVoiceAvailabilityStoreTest {
    private final ClientVoiceAvailabilityStore store = new ClientVoiceAvailabilityStore();

    @Test
    void tracksSelectedGeneralModeModerationAndGroupsIndependently() {
        store.update(new Messages.VoiceAvailability(true, false, false, true));
        assertEquals(ALLOWED, store.channelAvailability("general", false, true));
        assertEquals(DISABLED, store.channelAvailability("general", true, true));
        assertEquals(DISABLED, store.channelAvailability("admin", false, true));
        assertEquals(ALLOWED, store.channelAvailability("group:3", false, true));

        store.update(new Messages.VoiceAvailability(false, true, true, false));
        assertEquals(DISABLED, store.channelAvailability("general", false, true));
        assertEquals(ALLOWED, store.channelAvailability("general", true, true));
        assertEquals(ALLOWED, store.channelAvailability("admin", false, true));
        assertEquals(DISABLED, store.channelAvailability("group:3", false, true));
        assertEquals(ALLOWED, store.channelAvailability("player-uuid", false, true));
    }

    @Test
    void waitsForNewServerStateAndUsesLegacyDefaultsAfterReset() {
        store.update(new Messages.VoiceAvailability(false, false, false, false));
        store.reset();

        assertEquals(UNKNOWN, store.channelAvailability("general", false, true));
        assertEquals(UNKNOWN, store.channelAvailability("admin", false, true));
        assertEquals(UNKNOWN, store.channelAvailability("group:3", false, true));
        assertEquals(ALLOWED, store.channelAvailability("player-uuid", false, true));
        assertEquals(ALLOWED, store.channelAvailability("general", false, false));
        assertEquals(ALLOWED, store.channelAvailability("admin", false, false));
        assertEquals(ALLOWED, store.channelAvailability("group:3", false, false));
    }
}
