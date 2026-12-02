package dmmessenger.client;

import net.minecraft.client.MinecraftClient;
import dmmessenger.client.ui.GroupsScreen;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;

import java.util.List;

/**
 * Client-side cache for groups lists, active group details, and UI notifications.
 */
public final class ClientGroupsStore {
    private static final ClientGroupsStore INSTANCE = new ClientGroupsStore();

    private int maxGroups = 5;
    private List<GroupsSnapshotPayload.GroupEntry> myGroups = List.of();
    private List<GroupsSnapshotPayload.GroupEntry> searchResults = List.of();
    private GroupDetailsPayload currentDetails;
    private long requestedDetailsId = -1;
    private String statusMessage = "";
    private boolean statusError;
    private boolean canAdminDelete;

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
    }

    public synchronized void onSnapshot(GroupsSnapshotPayload payload) {
        this.maxGroups = payload.maxGroups();
        this.myGroups = payload.myGroups();
        this.searchResults = payload.searchResults();
        this.statusMessage = payload.statusMessage();
        this.statusError = payload.isError();
        this.canAdminDelete = payload.canAdminDelete();
        if (MinecraftClient.getInstance().currentScreen instanceof GroupsScreen screen) {
            screen.onServerUpdated();
        }
    }

    public synchronized void onDetails(GroupDetailsPayload payload) {
        if (payload.groupId() != requestedDetailsId
                && (currentDetails == null || currentDetails.groupId() != payload.groupId())) return;
        requestedDetailsId = -1;
        this.currentDetails = payload;
        if (MinecraftClient.getInstance().currentScreen instanceof GroupsScreen screen) {
            screen.onDetailsUpdated(payload);
        }
    }

    public synchronized void clearStatus() {
        this.statusMessage = "";
        this.statusError = false;
    }

    public synchronized void expectDetails(long groupId) { requestedDetailsId = groupId; }

    public synchronized int maxGroups() { return maxGroups; }
    public synchronized List<GroupsSnapshotPayload.GroupEntry> myGroups() { return myGroups; }
    public synchronized List<GroupsSnapshotPayload.GroupEntry> searchResults() { return searchResults; }
    public synchronized GroupDetailsPayload currentDetails() { return currentDetails; }
    public synchronized String statusMessage() { return statusMessage; }
    public synchronized boolean statusError() { return statusError; }
    public synchronized boolean canAdminDelete() { return canAdminDelete; }
}
