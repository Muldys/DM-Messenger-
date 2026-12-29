package dmmessenger.client;

import dmmessenger.messenger.DialogOrder;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerDialogsPayload.DialogEntry;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.MessengerHistoryPayload.MessageEntry;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;

/**
 * Client-side state for SoT Messenger dialogs, active conversation history, and live updates.
 */
public final class ClientMessengerStore {
    private static final ClientMessengerStore INSTANCE = new ClientMessengerStore();

    private List<MessengerDialogsPayload.DialogEntry> dialogs = List.of();
    private List<MessengerDialogsPayload.PlayerSearchEntry> searchResults = List.of();

    private String activePeerUuid = "";
    private String activePeerName = "";
    private String activePeerPrefix = "";
    private boolean activePeerOnline;
    private boolean hasMoreHistory;
    private final List<MessengerHistoryPayload.MessageEntry> messages = new ArrayList<>();

    private ClientMessengerStore() {
    }

    public static ClientMessengerStore get() {
        return INSTANCE;
    }

    public synchronized void reset() {
        dialogs = List.of();
        searchResults = List.of();
        activePeerUuid = "";
        activePeerName = "";
        activePeerPrefix = "";
        activePeerOnline = false;
        hasMoreHistory = false;
        messages.clear();
    }

    public synchronized void selectPeer(String uuid, String name) {
        this.activePeerUuid = uuid != null ? uuid : "";
        this.activePeerName = name != null ? name : "";
        this.activePeerPrefix = "";
        this.activePeerOnline = false;
        this.hasMoreHistory = false;
        this.messages.clear();
    }

    public synchronized void onDialogs(MessengerDialogsPayload payload) {
        List<MessengerDialogsPayload.DialogEntry> incoming = new ArrayList<>();
        for (var entry : payload.dialogs()) {
            var recent = this.dialogs.stream().filter(old -> old.peerUuid().equals(entry.peerUuid())).findFirst().orElse(null);
            // A snapshot started before a live event must not undo that event's activity.
            incoming.add(recent != null && recent.lastMessageAt() > entry.lastMessageAt()
                    ? new MessengerDialogsPayload.DialogEntry(entry.peerUuid(), entry.peerName(), entry.peerPrefix(), entry.online(),
                            recent.lastPreview(), recent.lastMessageAt(), recent.unreadCount()) : entry);
        }
        this.dialogs = ordered(incoming);
        this.searchResults = payload.searchResults();
    }

    public synchronized void replaceLocalHistory(String peer, String name, List<MessengerHistoryPayload.MessageEntry> entries) {
        activePeerUuid = peer;
        activePeerName = name;
        activePeerPrefix = "";
        activePeerOnline = true;
        hasMoreHistory = false;
        messages.clear();
        messages.addAll(entries);
    }

    public synchronized void onHistory(MessengerHistoryPayload payload) {
        boolean samePeer = payload.peerUuid().equals(this.activePeerUuid);
        this.activePeerUuid = payload.peerUuid();
        this.activePeerName = payload.peerName();
        this.activePeerPrefix = payload.peerPrefix();
        this.activePeerOnline = payload.online();
        this.hasMoreHistory = payload.hasMore();

        if (!samePeer || this.messages.isEmpty()) {
            this.messages.clear();
            this.messages.addAll(payload.messages());
            if (openScreen() instanceof MessengerScreen screen) {
                screen.scrollToBottom();
            }
        } else {
            // Prepend older messages loaded on scroll-up without duplicating existing IDs.
            long firstExistingId = this.messages.getFirst().id();
            List<MessengerHistoryPayload.MessageEntry> older = payload.messages().stream()
                    .filter(m -> m.id() < firstExistingId)
                    .toList();
            if (!older.isEmpty()) {
                this.messages.addAll(0, older);
            } else if (payload.messages().size() > this.messages.size()) {
                this.messages.clear();
                this.messages.addAll(payload.messages());
            }
        }
    }

    public synchronized void onEvent(MessengerEventPayload payload) {
        var msg = payload.message();
        if (msg.id() == -2L) {
            try {
                long deletedId = Long.parseLong(msg.body());
                if (payload.peerUuid().equals(this.activePeerUuid)) {
                    this.messages.removeIf(m -> m.id() == deletedId);
                }
            } catch (NumberFormatException ignored) {
            }
            return;
        }
        if (msg.id() == -1L) {
            // Read receipt update for outgoing messages to this peer.
            if (payload.peerUuid().equals(this.activePeerUuid)) {
                for (int i = 0; i < this.messages.size(); i++) {
                    var old = this.messages.get(i);
                    if (old.outgoing() && !old.read()) {
                        this.messages.set(i, new MessengerHistoryPayload.MessageEntry(
                                old.id(), true, old.body(), old.voiceId(), old.voiceDurationMs(), old.createdAt(), true));
                    }
                }
            }
            return;
        }

        if (payload.peerUuid().equals(this.activePeerUuid)) {
            boolean exists = this.messages.stream().anyMatch(m -> m.id() == msg.id());
            if (!exists) {
                this.messages.add(msg);
                if (openScreen() instanceof MessengerScreen screen) {
                    screen.onNewMessage(msg);
                    if (!msg.outgoing()) {
                        screen.markActiveRead();
                    }
                }
            }
        }

        // Update or prepend dialog summary in left panel.
        List<MessengerDialogsPayload.DialogEntry> updated = new ArrayList<>();
        String preview = msg.voiceId() > 0 ? "Голосовое сообщение" : (msg.outgoing() ? "Вы: " + msg.body() : msg.body());
        int prevUnread = 0;
        for (var d : this.dialogs) {
            if (d.peerUuid().equals(payload.peerUuid())) {
                prevUnread = d.unreadCount();
            } else {
                updated.add(d);
            }
        }
        boolean viewingNow = openScreen() != null
                && payload.peerUuid().equals(this.activePeerUuid);
        int newUnread = (msg.outgoing() || viewingNow) ? 0 : prevUnread + 1;
        updated.add(0, new MessengerDialogsPayload.DialogEntry(
                payload.peerUuid(), payload.peerName(), payload.peerPrefix(), payload.online(),
                preview, msg.createdAt(), newUnread));
        this.dialogs = ordered(updated);
    }

    public synchronized void removeMessageLocally(long messageId) {
        this.messages.removeIf(m -> m.id() == messageId);
    }

    public synchronized void clearActiveMessagesLocally() {
        this.messages.clear();
        this.hasMoreHistory = false;
    }

    public synchronized void removeDialogLocally(String peerUuid) {
        if (DialogOrder.pinned(peerUuid)) return;
        this.dialogs = this.dialogs.stream().filter(d -> !d.peerUuid().equals(peerUuid)).toList();
        if (peerUuid.equals(this.activePeerUuid)) {
            this.activePeerUuid = "";
            this.activePeerName = "";
            this.messages.clear();
            this.hasMoreHistory = false;
        }
    }

    public synchronized List<MessengerDialogsPayload.DialogEntry> dialogs() { return dialogs; }

    private static List<MessengerDialogsPayload.DialogEntry> ordered(List<MessengerDialogsPayload.DialogEntry> entries) {
        return entries.stream().sorted((left, right) -> DialogOrder.compare(left.peerUuid(), left.lastMessageAt(),
                right.peerUuid(), right.lastMessageAt())).toList();
    }

    private static net.minecraft.client.gui.screens.Screen openScreen() {
        Minecraft client = Minecraft.getInstance();
        return client == null ? null : client.gui.screen();
    }
    public synchronized List<MessengerDialogsPayload.PlayerSearchEntry> searchResults() { return searchResults; }
    public synchronized String activePeerUuid() { return activePeerUuid; }
    public synchronized String activePeerName() { return activePeerName; }
    public synchronized String activePeerPrefix() { return activePeerPrefix; }
    public synchronized boolean activePeerOnline() { return activePeerOnline; }
    public synchronized boolean hasMoreHistory() { return hasMoreHistory; }
    public synchronized List<MessengerHistoryPayload.MessageEntry> messages() { return List.copyOf(messages); }
}
