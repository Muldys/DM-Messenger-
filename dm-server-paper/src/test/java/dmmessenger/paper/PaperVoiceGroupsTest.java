package dmmessenger.paper;

import dmmessenger.config.SecurityOptions;
import dmmessenger.groups.GroupRepository;
import dmmessenger.security.RequestGuard;
import dmmessenger.voice.call.CallSessionService;
import dmmessenger.voice.call.VoiceConversation;
import dmmessenger.voice.group.VoiceGroupControl;
import dmmessenger.voice.group.VoiceGroupIds;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class PaperVoiceGroupsTest {
    @Test void plasmoGuiCanRequestItsInitialStateWithoutBeingInAGroup() {
        var f = new Fixture();
        f.bridge.handle(new VoiceGroupControl.Request(f.id, f.session, VoiceGroupControl.Action.DETAILS,
                null, "", "", null, "initial-state"));
        assertTrue(f.calls.contains("searchGroups"));
        assertEquals("initial-state", f.last().requestId());
        assertEquals("", f.last().message());
        assertNull(f.last().joinedGroup());
    }
    @Test void existingDmMemberEntersVoiceWithoutReenteringThePassword() {
        var f = new Fixture(); f.group = f.details(true);
        f.bridge.handle(f.request(VoiceGroupControl.Action.JOIN, "ignored"));
        assertEquals(1, f.joins); assertFalse(f.calls.contains("joinGroup"));
        assertEquals("OK", f.last().message()); assertEquals("test", f.last().requestId());
    }
    @Test void outsiderPasswordIsVerifiedByRepositoryAndFailureNeverEntersVoice() {
        var f = new Fixture(); f.group = f.details(false);
        f.mutation = CompletableFuture.completedFuture(GroupRepository.ActionResult.fail("Неверный пароль"));
        f.bridge.handle(f.request(VoiceGroupControl.Action.JOIN, "secret"));
        assertEquals("secret", f.password); assertEquals(0, f.joins);
        assertEquals("WRONG_PASSWORD", f.last().message());
    }
    @Test void creatingNativeGroupPersistsItAndJoinsTheSameGroup() {
        var f = new Fixture(); f.mutation = CompletableFuture.completedFuture(GroupRepository.ActionResult.success("created", f.details(true), List.of(f.id)));
        f.bridge.handle(f.request(VoiceGroupControl.Action.CREATE, "shared-password"));
        assertEquals("shared-password", f.password); assertEquals(List.of("createGroup"), f.calls);
        assertEquals(1, f.joins); assertEquals(1, f.changed); assertEquals("OK", f.last().message());
    }
    @Test void voiceLeaveNeverRemovesPersistentTextMembership() {
        var f = new Fixture(); f.bridge.handle(f.request(VoiceGroupControl.Action.LEAVE, ""));
        assertEquals(1, f.leaves); assertTrue(f.calls.isEmpty());
    }
    @Test void staleSessionCompletionCanPersistButCannotJoinTheNewSession() {
        var f = new Fixture(); f.mutation = new CompletableFuture<>();
        f.bridge.handle(f.request(VoiceGroupControl.Action.CREATE, ""));
        f.session = UUID.randomUUID();
        f.mutation.complete(GroupRepository.ActionResult.success("created", f.details(true), List.of(f.id)));
        assertEquals(1, f.changed); assertEquals(0, f.joins); assertTrue(f.snapshots.isEmpty());
    }
    @Test void permissionFailureDoesNotReachStorageAndCatalogFailuresBackOff() {
        var f = new Fixture(); f.allowed = false;
        f.bridge.handle(f.request(VoiceGroupControl.Action.CREATE, ""));
        assertTrue(f.calls.isEmpty()); assertEquals("FORBIDDEN", f.last().message());
        f.allowed = true; f.catalogFails = true;
        for (int i = 0; i < 199; i++) f.bridge.tick(Map.of(f.id, f.session));
        assertEquals(1, Collections.frequency(f.calls, "searchGroups"));
    }
    @Test void nativeFlagsKeepMultiWordNamesAndRejectUnimplementedPermissionOverrides() {
        assertEquals(Map.of("name", "The Boys", "password", "same"),
                PaperVoiceGroups.nativeFlags(new String[]{"create", "name:", "The", "Boys", "password:", "same"}));
        assertNull(PaperVoiceGroups.nativeFlags(new String[]{"create", "permissions:", "admin"}));
        assertNull(PaperVoiceGroups.nativeFlags(new String[]{"create", "persistent:", "true"}));
        assertEquals(Map.of("persistent", "false"), PaperVoiceGroups.nativeFlags(new String[]{"create", "persistent:", "false"}));
    }

    private static final class Fixture implements PaperVoiceGroups.Context {
        final UUID id = UUID.randomUUID(); UUID session = UUID.randomUUID();
        boolean allowed = true, catalogFails; int joins, leaves, changed; String password;
        final List<String> calls = new ArrayList<>(); final List<VoiceGroupControl.Snapshot> snapshots = new ArrayList<>();
        GroupRepository.GroupDetails group;
        CompletableFuture<GroupRepository.ActionResult> mutation = CompletableFuture.completedFuture(GroupRepository.ActionResult.fail("denied"));
        final Player actor = (Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Player.class}, (p,m,a) -> switch (m.getName()) {
            case "getUniqueId" -> id; case "getName" -> "Alice"; default -> throw new UnsupportedOperationException(m.getName());
        });
        final GroupRepository repository = (GroupRepository) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{GroupRepository.class}, (p,m,a) -> {
            calls.add(m.getName());
            return switch (m.getName()) {
                case "getGroupDetails" -> CompletableFuture.completedFuture(group);
                case "createGroup" -> { password = (String) a[3]; yield mutation; }
                case "joinGroup" -> { password = (String) a[3]; yield mutation; }
                case "searchGroups", "listPlayerGroups" -> catalogFails ? CompletableFuture.failedFuture(new IllegalStateException("offline")) : CompletableFuture.completedFuture(List.of());
                default -> throw new UnsupportedOperationException(m.getName());
            };
        });
        final RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS);
        final PaperVoiceGroups bridge = new PaperVoiceGroups(this);
        VoiceGroupControl.Request request(VoiceGroupControl.Action action, String password) {
            return new VoiceGroupControl.Request(id, session, action, VoiceGroupIds.fromDmId(7), "Friends", password, null, "test");
        }
        GroupRepository.GroupDetails details(boolean member) {
            return new GroupRepository.GroupDetails(7, "Friends", id, "Alice", true, true, 0,
                    member ? List.of(new GroupRepository.GroupMember(id, "Alice", 0, false)) : List.of());
        }
        VoiceGroupControl.Snapshot last() { return snapshots.get(snapshots.size() - 1); }
        public GroupRepository groups() { return repository; }
        public RequestGuard guard() { return guard; }
        public SecurityOptions security() { return SecurityOptions.DEFAULTS; }
        public Player player(UUID id, UUID session) { return this.id.equals(id) && this.session.equals(session) ? actor : null; }
        public boolean nativeClient(Player p) { return true; }
        public boolean allowed(Player p, String permission) { return allowed; }
        public void execute(Runnable r) { r.run(); }
        public void notice(Player p, String text) { }
        public void groupChanged(long id, GroupRepository.GroupDetails details) { changed++; bridge.groupChanged(id, details); }
        public void syncTabs(UUID id) { }
        public VoiceConversation activeGroup(UUID id, UUID session) { return null; }
        public UUID audioScope(UUID conversation) { return null; }
        public Map<Long, VoiceGroupControl.Group> nativeGroups() { return Map.of(); }
        public CallSessionService.Result join(Player p, UUID session, GroupRepository.GroupDetails group) { joins++; return new CallSessionService.Result(CallSessionService.Code.OK, UUID.randomUUID()); }
        public CallSessionService.Result leave(Player p, UUID session) { leaves++; return new CallSessionService.Result(CallSessionService.Code.OK, null); }
        public void publish(UUID id, UUID session, VoiceGroupControl.Snapshot snapshot) { snapshots.add(snapshot); }
    }
}
