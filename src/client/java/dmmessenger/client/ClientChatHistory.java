package dmmessenger.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;

/** Keeps shared HUD notices and tab messages in their original arrival order. */
final class ClientChatHistory {
    private static final int MAX_HISTORY = 100;

    private final Deque<Entry> nativeMessages = new ArrayDeque<>();
    private final Map<String, Deque<Entry>> tabMessages = new HashMap<>();
    private boolean tabsSynced;
    private long nextSequence;

    void setTabs(Set<String> ids) {
        tabsSynced = true;
        tabMessages.keySet().retainAll(ids);
        for (String id : ids) tabMessages.computeIfAbsent(id, ignored -> new ArrayDeque<>());
    }

    boolean addTabMessage(String tabId, GuiMessage line) {
        if (tabsSynced && !tabMessages.containsKey(tabId)) return false;
        add(tabMessages.computeIfAbsent(tabId, ignored -> new ArrayDeque<>()), line, true);
        return true;
    }

    void addNativeMessage(GuiMessage line) {
        add(nativeMessages, line, false);
    }

    private void add(Deque<Entry> messages, GuiMessage line, boolean tabMessage) {
        if (messages.size() == MAX_HISTORY) messages.removeFirst();
        messages.addLast(new Entry(nextSequence++, line, tabMessage));
    }

    /** ChatHud stores newest lines first. Native messages already contain the displayed text. */
    List<GuiMessage> visibleLines(String tabId, UnaryOperator<Component> localizeTabMessage) {
        var visible = new ArrayList<>(nativeMessages);
        var tab = tabMessages.get(tabId);
        if (tab != null) visible.addAll(tab);
        visible.sort(Comparator.comparingLong(Entry::sequence).reversed());
        return visible.stream().limit(MAX_HISTORY).map(entry -> {
            GuiMessage line = entry.line();
            if (!entry.tabMessage()) return line;
            return new GuiMessage(line.addedTime(), localizeTabMessage.apply(line.content()), null, line.source(), line.tag());
        }).toList();
    }

    void clear() {
        nativeMessages.clear();
        tabMessages.clear();
        tabsSynced = false;
        nextSequence = 0;
    }

    private record Entry(long sequence, GuiMessage line, boolean tabMessage) { }
}
