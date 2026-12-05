package dmmessenger.client;

import net.minecraft.client.MinecraftClient;
import dmmessenger.client.ui.GroupsScreen;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Client-side cache for groups lists, active group details, and UI notifications.
 */
public final class ClientGroupsStore {
    public enum VoiceAvailability { UNKNOWN, ALLOWED, DISABLED }
    private static final ClientGroupsStore INSTANCE = new ClientGroupsStore();

    private int maxGroups = 5;
    private List<GroupsSnapshotPayload.GroupEntry> myGroups = List.of();
    private List<GroupsSnapshotPayload.GroupEntry> searchResults = List.of();
    private GroupDetailsPayload currentDetails;
    private long requestedDetailsId = -1;
    private String statusMessage = "";
    private boolean statusError;
    private boolean canAdminDelete;
    private final Map<Long, Boolean> groupVoice = new LinkedHashMap<>();

    private ClientGroupsStore() {
    }

    public static ClientGroupsStore get() {
        return INSTANCE;
    }

    public synchronized void reset() {
        maxGroups = 5;
        myGroups = List.of();
        searchResults = List.of();
        currentDetails = null;
        requestedDetailsId = -1;
        statusMessage = "";
        statusError = false;
        canAdminDelete = false;
        groupVoice.clear();
    }

    public synchronized void onSnapshot(GroupsSnapshotPayload payload) {
        this.maxGroups = payload.maxGroups();
        this.myGroups = payload.myGroups();
        this.searchResults = payload.searchResults();
        this.statusMessage = payload.statusMessage();
        this.statusError = payload.isError();
        this.canAdminDelete = payload.canAdminDelete();
        groupVoice.keySet().retainAll(myGroups.stream().map(GroupsSnapshotPayload.GroupEntry::id).toList());
        var client = MinecraftClient.getInstance();
        if (client != null && client.currentScreen instanceof GroupsScreen screen) {
            screen.onServerUpdated();
        }
    }

    public synchronized void onDetails(GroupDetailsPayload payload) {
        // Management navigation may ignore a late reply; recording availability must still see server updates.
        groupVoice.put(payload.groupId(), payload.voiceEnabled());
        while (groupVoice.size() > 64) groupVoice.remove(groupVoice.keySet().iterator().next());
        if (payload.groupId() != requestedDetailsId
                && (currentDetails == null || currentDetails.groupId() != payload.groupId())) return;
        requestedDetailsId = -1;
        this.currentDetails = payload;
        var client = MinecraftClient.getInstance();
        if (client != null && client.currentScreen instanceof GroupsScreen screen) {
            screen.onDetailsUpdated(payload);
        }
    }

    public synchronized void clearStatus() {
        this.statusMessage = "";
        this.statusError = false;
    }

    public synchronized void expectDetails(long groupId) { requestedDetailsId = groupId; }
    public synchronized void expectVoiceDetails(long groupId) { groupVoice.remove(groupId); }

    public synchronized VoiceAvailability voiceAvailability(String dialogId) {
        if (dialogId == null || dialogId.isEmpty()) return VoiceAvailability.UNKNOWN;
        if (!dialogId.startsWith("group:")) return VoiceAvailability.ALLOWED;
        try {
            Boolean enabled = groupVoice.get(Long.parseLong(dialogId.substring(6)));
            return enabled == null ? VoiceAvailability.UNKNOWN : enabled ? VoiceAvailability.ALLOWED : VoiceAvailability.DISABLED;
        } catch (NumberFormatException ignored) { return VoiceAvailability.DISABLED; }
    }

    public synchronized int maxGroups() { return maxGroups; }
    public synchronized List<GroupsSnapshotPayload.GroupEntry> myGroups() { return myGroups; }
    public synchronized List<GroupsSnapshotPayload.GroupEntry> searchResults() { return searchResults; }
    public synchronized GroupDetailsPayload currentDetails() { return currentDetails; }
    public synchronized String statusMessage() { return statusMessage; }
    public synchronized boolean statusError() { return statusError; }
    public synchronized boolean canAdminDelete() { return canAdminDelete; }
}
