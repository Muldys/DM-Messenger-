package dmmessenger.groups;

import dmmessenger.config.SecurityOptions;
import dmmessenger.security.RequestGuard;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class GroupActionServiceTest {
    private final UUID actor = UUID.randomUUID(), target = UUID.randomUUID();

    @Test void rejectsInvalidInputBeforeSchedulingRepositoryWork() {
        var security = SecurityOptions.DEFAULTS;
        assertFalse(GroupActionService.valid(null, 1, "", "", security));
        assertFalse(GroupActionService.valid("UNKNOWN", 1, "", "", security));
        assertFalse(GroupActionService.valid("JOIN", 0, "", "", security));
        assertFalse(GroupActionService.valid("CREATE", 0, "name", "x".repeat(129), security));
        assertFalse(GroupActionService.valid("JOIN", 1, "\n", "", security));
        assertFalse(GroupActionService.valid("SEARCH", 0, "x".repeat(65), "", security));
        assertFalse(GroupActionService.valid("KICK", 1, "1-1-1-1-1", "", security));
        assertFalse(GroupActionService.valid("SET_MODERATOR", 1, target.toString(), "yes", security));
        assertFalse(GroupActionService.valid("SET_VOICE", 1, "TRUE", "", security));
        assertTrue(GroupActionService.valid("SET_MODERATOR", 1, target.toString(), "false", security));
        assertTrue(GroupActionService.valid("CREATE", 0, "name", "x".repeat(128), security));
        assertTrue(GroupActionService.valid("SET_PASSWORD", 1, "", "", security));
    }

    @Test void passwordAttemptsAndAdministrativeMutationsUseTheirOwnBudgets() {
        assertEquals(RequestGuard.Action.PASSWORD_TRY, GroupActionService.budget("JOIN"));
        assertEquals(RequestGuard.Action.PASSWORD_TRY, GroupActionService.budget("SET_PASSWORD"));
        assertEquals(RequestGuard.Action.GROUP_CREATE, GroupActionService.budget("CREATE"));
        assertEquals(RequestGuard.Action.GROUP_WRITE, GroupActionService.budget("ADMIN_JOIN"));
        assertEquals(RequestGuard.Action.READ, GroupActionService.budget("GET_DETAILS"));
        assertTrue(GroupActionService.privileged("ADMIN_JOIN"));
        assertTrue(GroupActionService.privileged("ADMIN_DELETE"));
        assertFalse(GroupActionService.privileged("DELETE"));
    }

    @Test void dispatchesPasswordAndRoleActionsWithoutChangingRepositoryArguments() {
        List<String> methods = new ArrayList<>();
        List<List<Object>> calls = new ArrayList<>();
        var result = GroupRepository.ActionResult.fail("repository decision");
        GroupRepository groups = (GroupRepository) Proxy.newProxyInstance(GroupRepository.class.getClassLoader(),
                new Class<?>[]{GroupRepository.class}, (proxy, method, args) -> {
                    methods.add(method.getName()); calls.add(List.of(args));
                    return CompletableFuture.completedFuture(result);
                });
        assertSame(result, GroupActionService.mutate(groups, actor, "owner", "CREATE", 0, "name", " secret ").join());
        assertSame(result, GroupActionService.mutate(groups, actor, "owner", "JOIN", 7, " secret ", "").join());
        GroupActionService.mutate(groups, actor, "owner", "SET_PASSWORD", 7, "", "").join();
        GroupActionService.mutate(groups, actor, "owner", "SET_MODERATOR", 7, target.toString(), "false").join();
        GroupActionService.mutate(groups, actor, "owner", "TRANSFER", 7, target.toString(), "").join();
        GroupActionService.mutate(groups, actor, "owner", "ADMIN_DELETE", 7, "", "").join();
        assertEquals(List.of("createGroup", "joinGroup", "setPassword", "setModerator", "transferOwnership", "adminDeleteGroup"), methods);
        assertEquals(List.of(actor, "owner", "name", " secret "), calls.get(0));
        assertEquals(List.of(7L, actor, "owner", " secret "), calls.get(1));
        assertEquals(List.of(7L, actor, ""), calls.get(2));
        assertEquals(List.of(7L, actor, target, false), calls.get(3));
        assertEquals(List.of(7L, actor, target), calls.get(4));
        assertEquals(List.of(7L), calls.get(5));
    }
}
