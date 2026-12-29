package dmmessenger.security;

import dmmessenger.config.AuthenticationOptions;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ConnectionAuthenticationTest {
    private static AuthenticationOptions settings(AuthenticationOptions.Mode mode) {
        return new AuthenticationOptions(mode, "dmmessenger.authenticated");
    }
    @Test void reconnectNeverInheritsSessionEvenWithEqualAccounts() {
        var gate = new ConnectionAuthentication<String>(() -> settings(AuthenticationOptions.Mode.SESSION), (p, n) -> false);
        String oldConnection = new String("same-account"), nextConnection = new String("same-account");
        gate.join(oldConnection);
        assertFalse(gate.allowed(oldConnection));
        assertTrue(gate.setSession(oldConnection, true));
        assertTrue(gate.allowed(oldConnection));
        gate.quit(oldConnection);
        gate.join(nextConnection);
        assertFalse(gate.allowed(nextConnection));
        assertFalse(gate.setSession(oldConnection, true));
        gate.clear();
        assertFalse(gate.allowed(nextConnection));
    }
    @Test void configurationChangesImmediatelyInvalidatePreviousManualGrants() {
        var config = new AtomicReference<>(settings(AuthenticationOptions.Mode.SESSION));
        var gate = new ConnectionAuthentication<Object>(config::get, (p, n) -> false);
        Object player = new Object(); gate.join(player); gate.setSession(player, true);
        config.set(settings(AuthenticationOptions.Mode.DISABLED)); assertTrue(gate.allowed(player));
        config.set(settings(AuthenticationOptions.Mode.SESSION)); assertFalse(gate.allowed(player));
    }
    @Test void permissionIsCheckedOnEveryOperationWithoutManualOverride() {
        var allowed = new AtomicBoolean(false);
        var gate = new ConnectionAuthentication<Object>(() -> settings(AuthenticationOptions.Mode.PERMISSION), (p, n) -> allowed.get());
        Object player = new Object(); gate.join(player);
        assertFalse(gate.setSession(player, true)); assertFalse(gate.allowed(player));
        allowed.set(true); assertTrue(gate.allowed(player)); assertTrue(gate.changes().getFirst().allowed());
        allowed.set(false); assertFalse(gate.allowed(player)); assertFalse(gate.changes().getFirst().allowed());
    }

    @Test void restoredProviderSessionCanAuthorizeNewConnectionBeforeDmJoinCallback() {
        var gate = new ConnectionAuthentication<Object>(() -> settings(AuthenticationOptions.Mode.SESSION), (p, n) -> false);
        Object oldConnection = new Object();
        gate.join(oldConnection);
        gate.setSession(oldConnection, true);
        long oldRevision = gate.revision(oldConnection);
        gate.quit(oldConnection);

        Object restoredConnection = new Object();
        gate.join(restoredConnection);
        assertFalse(gate.allowed(restoredConnection));
        // The login provider validates its saved session and confirms the new connection.
        assertTrue(gate.setSession(restoredConnection, true));
        long restoredRevision = gate.revision(restoredConnection);
        gate.join(restoredConnection);
        assertTrue(gate.allowed(restoredConnection));
        assertEquals(restoredRevision, gate.revision(restoredConnection));
        assertNotEquals(oldRevision, restoredRevision);
        assertFalse(gate.allowed(oldConnection));
    }

    @Test void revokeAndRegrantInvalidatesQueuedWorkEvenWithinOneTick() {
        var gate = new ConnectionAuthentication<Object>(() -> settings(AuthenticationOptions.Mode.SESSION), (p, n) -> false);
        Object connection = new Object(); gate.join(connection); gate.setSession(connection, true);
        gate.changes();
        long acceptedRevision = gate.revision(connection);
        gate.setSession(connection, false);
        gate.setSession(connection, true);
        assertTrue(gate.allowed(connection));
        assertNotEquals(acceptedRevision, gate.revision(connection));
        assertEquals(java.util.List.of(new ConnectionAuthentication.Change<>(connection, true)), gate.changes());
        assertTrue(gate.changes().isEmpty());
        long revision = gate.revision(connection);
        gate.setSession(connection, true);
        assertEquals(revision, gate.revision(connection));
        assertTrue(gate.changes().isEmpty());
    }

    @Test void observedPermissionRevocationInvalidatesQueuedWorkBeforeTick() {
        var permission = new AtomicBoolean(true);
        var gate = new ConnectionAuthentication<Object>(() -> settings(AuthenticationOptions.Mode.PERMISSION), (p, n) -> permission.get());
        Object connection = new Object(); gate.join(connection);
        long acceptedRevision = gate.revision(connection);
        permission.set(false);
        assertFalse(gate.allowed(connection));
        permission.set(true);
        assertTrue(gate.allowed(connection));
        assertNotEquals(acceptedRevision, gate.revision(connection));
    }

    @Test void unknownAndClearedConnectionsCannotReuseRevision() {
        var gate = new ConnectionAuthentication<Object>(() -> settings(AuthenticationOptions.Mode.DISABLED), (p, n) -> false);
        Object connection = new Object();
        assertEquals(0, gate.revision(connection));
        assertFalse(gate.allowed(connection));
        gate.join(connection);
        long previous = gate.revision(connection);
        gate.clear();
        assertEquals(0, gate.revision(connection));
        gate.join(connection);
        assertTrue(gate.revision(connection) > previous);
    }
}
