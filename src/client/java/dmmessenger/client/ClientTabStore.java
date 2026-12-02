package dmmessenger.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.text.Text;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.client.ui.ModText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side state for chat tabs, per-tab message histories, and unread counters.
 */
public final class ClientTabStore {
    private static final int MAX_HISTORY = 100;
    private static final ClientTabStore INSTANCE = new ClientTabStore();

    private final List<TabsSyncPayload.TabEntry> tabs = new ArrayList<>();
    private final Map<String, Deque<Text>> histories = new HashMap<>();
    private final Map<String, Integer> unread = new HashMap<>();
    private String activeTabId = "general";

    private ClientTabStore() {
    }

    public static ClientTabStore get() {
        return INSTANCE;
    }

    public synchronized void reset() {
        tabs.clear();
        histories.clear();
        unread.clear();
        activeTabId = "general";
    }

    public synchronized void setTabs(List<TabsSyncPayload.TabEntry> newTabs) {
        tabs.clear();
        tabs.addAll(newTabs);
        var validIds = newTabs.stream().map(TabsSyncPayload.TabEntry::id).collect(java.util.stream.Collectors.toSet());
        histories.keySet().retainAll(validIds);
        unread.keySet().retainAll(validIds);
        for (var tab : newTabs) {
            histories.computeIfAbsent(tab.id(), k -> new ArrayDeque<>());
            unread.putIfAbsent(tab.id(), 0);
        }
        if (tabs.stream().noneMatch(t -> t.id().equals(activeTabId)) && !tabs.isEmpty()) {
            activeTabId = tabs.getFirst().id();
        }
    }

    public synchronized List<TabsSyncPayload.TabEntry> tabs() {
        return List.copyOf(tabs);
    }

    public synchronized String activeTabId() {
        return activeTabId;
    }

    public synchronized int unreadCount(String tabId) {
        return unread.getOrDefault(tabId, 0);
    }

    public synchronized void selectTab(String tabId) {
        if (tabs.stream().noneMatch(t -> t.id().equals(tabId))) return;
        activeTabId = tabId;
        unread.put(tabId, 0);
        refreshChatHud();
    }

    public synchronized void onTabMessage(String tabId, Text message) {
        Deque<Text> history = histories.computeIfAbsent(tabId, k -> new ArrayDeque<>());
        if (history.size() >= MAX_HISTORY) {
            history.removeFirst();
        }
        history.addLast(message);

        MinecraftClient client = MinecraftClient.getInstance();
        boolean chatOpen = client.currentScreen instanceof ChatScreen;
        if (tabId.equals(activeTabId)) {
            if (!chatOpen) {
                unread.merge(tabId, 1, Integer::sum);
            }
            client.inGameHud.getChatHud().addMessage(ModText.localizeChatMessage(message));
        } else {
            unread.merge(tabId, 1, Integer::sum);
        }
    }

    public synchronized void clearActiveUnread() {
        unread.put(activeTabId, 0);
    }

    public synchronized void refreshLanguage() {
        refreshChatHud();
    }

    private void refreshChatHud() {
        MinecraftClient client = MinecraftClient.getInstance();
        var hud = client.inGameHud.getChatHud();
        hud.clear(false);
        Deque<Text> history = histories.get(activeTabId);
        if (history != null) {
            for (Text msg : history) {
                hud.addMessage(ModText.localizeChatMessage(msg));
            }
        }
    }
}
