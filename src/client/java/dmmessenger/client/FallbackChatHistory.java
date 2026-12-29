package dmmessenger.client;

import dmmessenger.network.MessengerHistoryPayload.MessageEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;

/** Bounded memory owned by one connection, with native chat styles intact. */
final class FallbackChatHistory {
    private final Map<String, List<MessageEntry>> conversations = new LinkedHashMap<>();
    private final Map<Long, Component> components = new LinkedHashMap<>();
    private long nextId;

    MessageEntry append(String peer, Component text, boolean outgoing, long timestamp) {
        if (!conversations.containsKey(peer) && conversations.size() >= 128) {
            String oldest = conversations.keySet().stream().filter(key -> !key.equals("general")).findFirst().orElse(conversations.keySet().iterator().next());
            clearPeer(oldest);
        }
        var entry = new MessageEntry(++nextId, outgoing, text.getString(), 0, 0, timestamp, false);
        var messages = conversations.computeIfAbsent(peer, ignored -> new ArrayList<>());
        messages.add(entry);
        components.put(entry.id(), text.copy());
        if (messages.size() > 200) components.remove(messages.removeFirst().id());
        return entry;
    }

    List<MessageEntry> entries(String peer) { return List.copyOf(conversations.getOrDefault(peer, List.of())); }
    Component component(MessageEntry entry) { return components.getOrDefault(entry.id(), Component.literal(entry.body())).copy(); }
    void remove(String peer, long id) {
        var messages = conversations.get(peer);
        if (messages != null) messages.removeIf(entry -> entry.id() == id);
        components.remove(id);
    }
    void clearPeer(String peer) {
        var removed = conversations.remove(peer);
        if (removed != null) removed.forEach(entry -> components.remove(entry.id()));
    }
    void clear() { conversations.clear(); components.clear(); nextId = 0; }
}
