package dmmessenger.client;

import net.minecraft.client.gui.hud.ChatHudLine;
import net.minecraft.text.Text;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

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

    boolean addTabMessage(String tabId, ChatHudLine line) {
        if (tabsSynced && !tabMessages.containsKey(tabId)) return false;
        add(tabMessages.computeIfAbsent(tabId, ignored -> new ArrayDeque<>()), line, true);
        return true;
    }

    void addNativeMessage(ChatHudLine line) {
        add(nativeMessages, line, false);
    }

    private void add(Deque<Entry> messages, ChatHudLine line, boolean tabMessage) {
        if (messages.size() == MAX_HISTORY) messages.removeFirst();
        messages.addLast(new Entry(nextSequence++, line, tabMessage));
    }

    /** ChatHud stores newest lines first. Native messages already contain the displayed text. */
    List<ChatHudLine> visibleLines(String tabId, UnaryOperator<Text> localizeTabMessage) {
        var visible = new ArrayList<>(nativeMessages);
        var tab = tabMessages.get(tabId);
        if (tab != null) visible.addAll(tab);
        visible.sort(Comparator.comparingLong(Entry::sequence).reversed());
        return visible.stream().limit(MAX_HISTORY).map(entry -> {
            ChatHudLine line = entry.line();
            if (!entry.tabMessage()) return line;
            return new ChatHudLine(line.creationTick(), localizeTabMessage.apply(line.content()), null, line.indicator());
        }).toList();
    }

    void clear() {
        nativeMessages.clear();
        tabMessages.clear();
        tabsSynced = false;
        nextSequence = 0;
    }

    private record Entry(long sequence, ChatHudLine line, boolean tabMessage) { }
}
