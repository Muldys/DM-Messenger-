package dmmessenger.paper;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.groups.GroupRepository;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.protocol.Messages;
import dmmessenger.security.RequestGuard;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class GroupAndReportActionsTest {
    @Test void adminGroupMutationNeedsActualGrantAndDoesNotReachStorageWithoutIt() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        new GroupActions(f).handle(f.player, new Messages.GroupAction("ADMIN_JOIN", 7, "", ""));
        assertTrue(f.calls.isEmpty());
        assertEquals(List.of("denied"), f.notices);
        assertTrue(f.changedGroups.isEmpty());
    }

    @Test void groupCompletionStillSynchronizesAffectedMembersAfterActorDisconnects() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        new GroupActions(f).handle(f.player, new Messages.GroupAction("LEAVE", 7, "", ""));
        assertEquals(List.of("leaveGroup"), f.calls);
        UUID remaining = UUID.randomUUID();
        f.online = false;
        f.mutation.complete(GroupRepository.ActionResult.success("left", null, List.of(f.uuid, remaining)));
        f.drain();
        assertEquals(List.of(remaining), f.synced);
        assertEquals(List.of(7L), f.changedGroups);
        assertTrue(f.notices.isEmpty());
    }

    @Test void groupCompletionAfterActorReauthorizationOnlyUpdatesOtherAffectedMembers() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        new GroupActions(f).handle(f.player, new Messages.GroupAction("RENAME", 7, "Renamed", ""));
        assertEquals(List.of("renameGroup"), f.calls);
        UUID remaining = UUID.randomUUID();
        // The same Player can be online again after account logout + login,
        // while this result still belongs to the old admission epoch.
        f.session++;
        var details = new GroupRepository.GroupDetails(7, "Renamed", f.uuid, "actor", false, true, 0xffffff,
                List.of(new GroupRepository.GroupMember(f.uuid, "actor", 0, false),
                        new GroupRepository.GroupMember(remaining, "remaining", 1, false)));
        f.mutation.complete(GroupRepository.ActionResult.success("renamed", details, List.of(f.uuid, remaining)));
        f.drain();
        assertEquals(List.of(remaining), f.synced);
        assertEquals(List.of(remaining), f.sentPlayers);
        assertEquals(List.of(7L), f.changedGroups);
        assertTrue(f.notices.isEmpty());
    }

    @Test void rejectedOrFailedGroupMutationCannotInvalidateSomeoneElsesVoiceRoom() {
        for (boolean failure : List.of(false, true)) {
            Fixture f = new Fixture();
            f.permissions.add("dmmessenger.groups.use");
            new GroupActions(f).handle(f.player, new Messages.GroupAction("LEAVE", 7, "", ""));
            assertTrue(f.changedGroups.isEmpty(), "No untrusted pre-mutation invalidation");
            f.online = false;
            if (failure) f.mutation.completeExceptionally(new IllegalStateException("database unavailable"));
            else f.mutation.complete(GroupRepository.ActionResult.fail("not a member"));
            f.drain();
            assertTrue(f.changedGroups.isEmpty());
            assertTrue(f.synced.isEmpty());
        }
    }

    @Test void detailsAreNeverSentToNonMembers() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        new GroupActions(f).handle(f.player, new Messages.GroupAction("GET_DETAILS", 7, "", ""));
        UUID owner = UUID.randomUUID();
        f.group.complete(new GroupRepository.GroupDetails(7, "group", owner, "owner", false, true, 0xffffff,
                List.of(new GroupRepository.GroupMember(owner, "owner", 0, false))));
        f.drain();
        assertTrue(f.sent.isEmpty());
        assertEquals(1, f.notices.size());
    }

    @Test void ownReportsAlwaysPassAuthorFilterAndCannotEscalateWithoutViewAll() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.report.view.own");
        new ReportActions(f).command(f.player, "reports", new String[]{"list"});
        assertEquals(f.uuid, f.listFilter);
        assertEquals(List.of("listReports"), f.calls);
    }

    @Test void reportStatusPermissionIsRecheckedAfterLookupBeforeWriting() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.all", "dmmessenger.report.status"));
        new ReportActions(f).command(f.player, "reports", new String[]{"status", "1", "RESOLVED"});
        f.report.complete(f.report(UUID.randomUUID()));
        f.permissions.remove("dmmessenger.report.status");
        f.drain();
        assertEquals(List.of("getReport"), f.calls);
        assertTrue(f.notices.isEmpty());
    }

    @Test void reportStatusCannotAccessAnotherAuthorsReportWithOnlyOwnVisibility() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.own", "dmmessenger.report.status"));
        new ReportActions(f).command(f.player, "reports", new String[]{"status", "1", "RESOLVED"});
        f.report.complete(f.report(UUID.randomUUID()));
        f.drain();
        assertEquals(List.of("getReport"), f.calls);
        assertEquals(1, f.notices.size());
    }

    @Test void permittedReportStatusIsStoredButDisconnectedActorGetsNoFeedback() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.all", "dmmessenger.report.status"));
        new ReportActions(f).command(f.player, "reports", new String[]{"status", "1", "in_progress"});
        f.report.complete(f.report(UUID.randomUUID()));
        f.drain();
        assertEquals(List.of("getReport", "updateReportStatus"), f.calls);
        assertEquals("IN_PROGRESS", f.updatedStatus);
        f.online = false;
        f.updated.complete(true);
        f.drain();
        assertTrue(f.notices.isEmpty());
    }

    @Test void teleportPermissionRevokedDuringLookupPreventsTeleport() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.all", "dmmessenger.report.teleport"));
        new ReportActions(f).command(f.player, "reports", new String[]{"teleport", "1"});
        f.report.complete(f.report(UUID.randomUUID()));
        f.permissions.remove("dmmessenger.report.teleport");
        f.drain();
        assertEquals(List.of("getReport"), f.calls);
        // The player proxy throws if server/world/teleport methods are reached.
        assertTrue(f.notices.isEmpty());
    }

    @Test void appearancePacketsRequireTheirOwnPermissionsBeforeAnyStorageCall() {
        for (var request : List.of(new Messages.GroupAction("CREATE", 0, "&aName", ""),
                new Messages.GroupAction("RENAME", 7, "<gradient:#000000:#FFFFFF>Name</gradient>", ""),
                new Messages.GroupAction("SET_COLOR", 7, "#680CC3", ""))) {
            Fixture f = new Fixture();
            f.permissions.addAll(Set.of("dmmessenger.groups.use", "dmmessenger.format.color", "dmmessenger.format.gradient",
                    "dmmessenger.customnickname.color", "dmmessenger.customnickname.gradient"));
            new GroupActions(f).handle(f.player, request);
            assertTrue(f.calls.isEmpty(), request.action());
            assertEquals(1, f.notices.size());
            assertTrue(f.notices.getFirst().contains("dmmessenger.groups."));
        }
    }

    @Test void vanillaGroupCommandsEnforceTheSameAppearancePermissions() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        new GroupActions(f).command(f.player, new String[]{"rename", "7", "<red>Name</red>"});
        assertTrue(f.calls.isEmpty());
        assertTrue(f.notices.getFirst().contains("dmmessenger.groups.color"));
    }

    @Test void gradientGroupCreationDoesNotNeedSolidColorOrMessageFormattingRights() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.groups.use", "dmmessenger.groups.gradient"));
        new GroupActions(f).handle(f.player, new Messages.GroupAction("CREATE", 0,
                "<gradient:#000000:#FFFFFF>Name</gradient>", ""));
        assertEquals(List.of("createGroup"), f.calls);
        assertTrue(f.notices.isEmpty());
    }

    @Test void groupCreationFloodIsRejectedBeforeStorageAndDoesNotExhaustReadBudget() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.groups.use");
        var actions = new GroupActions(f);
        for (int i = 0; i < 1000; i++) actions.handle(f.player, new Messages.GroupAction("CREATE", 0, "Plain", ""));
        assertEquals(List.of("createGroup"), f.calls);
        assertEquals(1, f.notices.size());
        actions.handle(f.player, new Messages.GroupAction("GET_DETAILS", 7, "", ""));
        assertEquals(List.of("createGroup", "getGroupDetails"), f.calls);
    }

    private static final class Fixture implements GroupActions.Context, ReportActions.Context {
        final UUID uuid = UUID.randomUUID();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> "actor";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final ConfigSnapshot config = new ConfigSnapshot(null, Map.of(), List.of(),
                Map.of("command.no_permission", "denied"), Map.of(), Map.of());
        final RequestGuard guard = new RequestGuard(config.security(), () -> 0L);
        final Set<String> permissions = new HashSet<>();
        final List<String> calls = new ArrayList<>(), notices = new ArrayList<>();
        final List<Object> sent = new ArrayList<>();
        final List<UUID> sentPlayers = new ArrayList<>();
        final List<UUID> synced = new ArrayList<>();
        final List<Long> changedGroups = new ArrayList<>();
        final List<Runnable> callbacks = new ArrayList<>();
        final CompletableFuture<GroupRepository.ActionResult> mutation = new CompletableFuture<>();
        final CompletableFuture<GroupRepository.GroupDetails> group = new CompletableFuture<>();
        final CompletableFuture<ModerationRepository.ReportSummary> report = new CompletableFuture<>();
        final CompletableFuture<Boolean> updated = new CompletableFuture<>();
        boolean online = true;
        long session = 1;
        UUID listFilter;
        String updatedStatus;
        final GroupRepository groups = (GroupRepository) Proxy.newProxyInstance(GroupRepository.class.getClassLoader(),
                new Class<?>[]{GroupRepository.class}, (proxy, method, args) -> {
                    calls.add(method.getName());
                    return switch (method.getName()) { case "getGroupDetails" -> group; case "leaveGroup", "createGroup", "renameGroup" -> mutation;
                        default -> throw new UnsupportedOperationException(method.getName()); };
                });
        final ModerationRepository moderation = (ModerationRepository) Proxy.newProxyInstance(ModerationRepository.class.getClassLoader(),
                new Class<?>[]{ModerationRepository.class}, (proxy, method, args) -> {
                    calls.add(method.getName());
                    return switch (method.getName()) {
                        case "getReport" -> report;
                        case "listReports" -> { listFilter = (UUID) args[0]; yield new CompletableFuture<>(); }
                        case "updateReportStatus" -> { updatedStatus = (String) args[3]; yield updated; }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });

        ModerationRepository.ReportSummary report(UUID author) {
            return new ModerationRepository.ReportSummary(1, author.toString(), "author", "body", "OPEN", 0,
                    "minecraft:overworld", 0, 64, 0);
        }
        void drain() { var pending = List.copyOf(callbacks); callbacks.clear(); pending.forEach(Runnable::run); }
        @Override public ConfigSnapshot config() { return config; }
        @Override public GroupRepository groups() { return groups; }
        @Override public ModerationRepository moderation() { return moderation; }
        @Override public RequestGuard guard() { return guard; }
        @Override public boolean allowed(Player player, String permission) { return permissions.contains(permission); }
        @Override public void execute(Runnable task) { callbacks.add(task); }
        @Override public boolean current(Player candidate) { return online && candidate == player; }
        @Override public long session(Player candidate) { return current(candidate) ? session : 0L; }
        @Override public void notice(Player player, String text) { notices.add(text); }
        @Override public void groupChanged(long group, GroupRepository.GroupDetails details) { changedGroups.add(group); }
        @Override public void syncTabs(UUID player) {
            assertFalse(changedGroups.isEmpty(), "Voice authority must be revoked before asynchronous tab/group reload");
            synced.add(player);
        }
        @Override public void send(UUID player, Object message) { sentPlayers.add(player); sent.add(message); }
        @Override public boolean hasClient(UUID player) { return true; }
        @Override public void groupChat(Player player, long groupId, String message) { throw new UnsupportedOperationException(); }
        @Override public void notifyReports(String text) { throw new UnsupportedOperationException(); }
        @Override public void openReports(Player player, boolean ownOnly) { calls.add(ownOnly ? "ownMenu" : "reportsMenu"); }
        @Override public CompletableFuture<dmmessenger.messenger.MessengerRepository.KnownPlayer> reportTarget(String exactName) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
