package dmmessenger.client;

import dmmessenger.client.ui.ModText;
import dmmessenger.network.TabsSyncPayload;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.ChatHudLine;
import net.minecraft.client.gui.hud.MessageIndicator;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Client-side state for chat tabs, per-tab message histories, and unread counters.
 */
public final class ClientTabStore {
    private static final ClientTabStore INSTANCE = new ClientTabStore();

    private final List<TabsSyncPayload.TabEntry> tabs = new ArrayList<>();
    private final ClientChatHistory history = new ClientChatHistory();
    private final Map<String, Integer> unread = new HashMap<>();
    private String activeTabId = "general";
    private boolean displayingTabMessage;

    private ClientTabStore() {
    }

    public static ClientTabStore get() {
        return INSTANCE;
    }

    public synchronized void reset() {
        tabs.clear();
        history.clear();
        unread.clear();
        activeTabId = "general";
    }

    public synchronized void setTabs(List<TabsSyncPayload.TabEntry> newTabs) {
        boolean hadTabs = !tabs.isEmpty();
        tabs.clear();
        tabs.addAll(newTabs);
        var validIds = newTabs.stream().map(TabsSyncPayload.TabEntry::id).collect(Collectors.toSet());
        history.setTabs(validIds);
        unread.keySet().retainAll(validIds);
        for (var tab : newTabs) {
            unread.putIfAbsent(tab.id(), 0);
        }
        if (!validIds.contains(activeTabId)) {
            activeTabId = tabs.isEmpty() ? "general" : tabs.getFirst().id();
            if (hadTabs) refreshChatHud();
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
        MinecraftClient client = MinecraftClient.getInstance();
        var indicator = client.isConnectedToLocalServer() ? MessageIndicator.singlePlayer() : MessageIndicator.system();
        var line = new ChatHudLine(client.inGameHud.getTicks(), message, null, indicator);
        if (!history.addTabMessage(tabId, line)) return;

        boolean active = tabId.equals(activeTabId);
        if (!active || !(client.currentScreen instanceof ChatScreen)) {
            unread.merge(tabId, 1, Integer::sum);
        }
        if (active) {
            Text localized = ModText.localizeChatMessage(message);
            displayingTabMessage = true;
            try {
                client.inGameHud.getChatHud().addMessage(localized);
            } finally {
                displayingTabMessage = false;
            }
        }
    }

    public synchronized void onHudMessage(ChatHudLine line) {
        // Signed chat remains under vanilla's signature and removal handling.
        if (!tabs.isEmpty() && !displayingTabMessage && line.signature() == null) {
            history.addNativeMessage(line);
        }
    }

    public synchronized void clearActiveUnread() {
        unread.put(activeTabId, 0);
    }

    public synchronized void refreshLanguage() {
        if (!tabs.isEmpty()) refreshChatHud();
    }

    private void refreshChatHud() {
        MinecraftClient client = MinecraftClient.getInstance();
        var hud = client.inGameHud.getChatHud();
        var lines = history.visibleLines(activeTabId, ModText::localizeChatMessage);
        // Rebuild visible lines without logging or capturing the history again.
        hud.resetScroll();
        hud.restoreChatState(new ChatHud.ChatState(lines, List.copyOf(hud.getMessageHistory()), List.of()));
    }
}
