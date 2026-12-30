package dmmessenger.client;

import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerDialogsPayload.DialogEntry;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ClientMessengerStoreTest {
    private final ClientMessengerStore store = ClientMessengerStore.get();
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }
    @BeforeEach void reset() { store.reset(); }

    @Test void liveEventAndSnapshotSharePinnedThenActivityOrder() {
        var general = entry("general", 1);
        var admin = entry("admin", 2);
        var group = entry("group:1", 40);
        var pm = entry("pm", 20);
        store.onDialogs(new MessengerDialogsPayload(List.of(group, general, pm, admin), List.of()));
        assertEquals(List.of("general", "admin", "group:1", "pm"), ids());
        store.onEvent(new MessengerEventPayload("pm", "Steve", "", false,
                new MessengerHistoryPayload.MessageEntry(7, true, "new", 0, 0, 50, false)));
        assertEquals(List.of("general", "admin", "pm", "group:1"), ids());
        store.onDialogs(new MessengerDialogsPayload(List.of(group, entry("pm", 50), admin, general), List.of()));
        assertEquals(List.of("general", "admin", "pm", "group:1"), ids());
    }

    @Test void staleSnapshotCannotUndoActivityButRevokedDialogsAreRemoved() {
        store.onDialogs(new MessengerDialogsPayload(List.of(entry("general", 1), entry("admin", 2), entry("pm", 10)), List.of()));
        store.onEvent(new MessengerEventPayload("pm", "Steve", "", false,
                new MessengerHistoryPayload.MessageEntry(9, true, "latest", 0, 0, 30, false)));
        store.onDialogs(new MessengerDialogsPayload(List.of(entry("general", 1), entry("pm", 10)), List.of()));
        assertEquals(List.of("general", "pm"), ids());
        assertEquals(30, store.dialogs().get(store.dialogs().size() - 1).lastMessageAt());
        assertEquals("Вы: latest", store.dialogs().get(store.dialogs().size() - 1).lastPreview());
    }

    @Test void serviceChatsCannotBeRemovedLocallyAndTiesHaveStableOrder() {
        store.onDialogs(new MessengerDialogsPayload(List.of(entry("pm-b", 20), entry("general", 0), entry("pm-a", 20)), List.of()));
        store.removeDialogLocally("general");
        assertEquals(List.of("general", "pm-a", "pm-b"), ids());
    }

    private List<String> ids() { return store.dialogs().stream().map(MessengerDialogsPayload.DialogEntry::peerUuid).toList(); }
    private static MessengerDialogsPayload.DialogEntry entry(String id, long at) {
        return new MessengerDialogsPayload.DialogEntry(id, id, "", false, "old", at, 0);
    }
}
