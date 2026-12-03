package dmmessenger.permissions;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PermissionPolicyTest {
    @Test void explicitDenialWinsOverDefaultGrantAndUndefinedHasNoImplicitOperatorGrant() {
        var defaults = Map.of("chat.send", true, "groups.admin", false);
        assertFalse(PermissionPolicy.allowed("chat.send", false, defaults));
        assertTrue(PermissionPolicy.allowed("groups.admin", true, defaults));
        assertTrue(PermissionPolicy.allowed("chat.send", null, defaults));
        assertFalse(PermissionPolicy.allowed("groups.admin", null, defaults));
        assertFalse(PermissionPolicy.allowed("unknown", null, defaults));
        assertTrue(PermissionPolicy.allowed("", null, defaults));
    }
}
