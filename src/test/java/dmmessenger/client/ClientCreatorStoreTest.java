package dmmessenger.client;

import dmmessenger.protocol.CreatorProfileWire.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClientCreatorStoreTest {
    private static final String ID = "9213f13c-435b-4dfd-8840-301b710124b9";
    @AfterEach void clear() { ClientCreatorStore.reset(); }
    @Test void onlyReceivedApprovedLinksProduceButtonsAndResetRemovesThem() {
        assertNull(ClientCreatorStore.channel("Creator", false));
        ClientCreatorStore.update(new Profile(ID, "Creator", "", "https://www.twitch.tv/creator", false, true));
        assertNotNull(ClientCreatorStore.channel("creator", false));
        assertNull(ClientCreatorStore.channel("Creator", true));
        ClientCreatorStore.update(new Profile(ID, "Creator", "https://www.youtube.com/@creator", "https://www.twitch.tv/creator", true, true));
        assertNotNull(ClientCreatorStore.channel("Creator", true));
        ClientCreatorStore.update(new Profile(ID, "Creator", "", "", false, false));
        assertNull(ClientCreatorStore.channel("Creator", false));
        ClientCreatorStore.update(Profile.clearAll());
        assertNull(ClientCreatorStore.channel("Creator", true));
    }
    @Test void staleNamesAndUntrustedHostsCannotBeOpened() {
        ClientCreatorStore.update(new Profile(ID, "OldName", "", "https://www.twitch.tv/creator", false, false));
        ClientCreatorStore.update(new Profile(ID, "NewName", "https://youtube.com.evil.example/@creator", "https://twitch.tv@evil.example/creator", false, false));
        assertNull(ClientCreatorStore.channel("OldName", false));
        assertNull(ClientCreatorStore.channel("NewName", false));
        assertNull(ClientCreatorStore.channel("NewName", true));
    }
}
