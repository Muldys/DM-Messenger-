package dmmessenger.permissions;

import java.util.Map;

/** Explicit grants and denials precede config defaults; null represents an undefined permission. */
public final class PermissionPolicy {
    private PermissionPolicy() { }

    public static boolean allowed(String node, Boolean explicit, Map<String, Boolean> defaults) {
        if (node == null || node.isBlank()) return true;
        return explicit != null ? explicit : defaults.getOrDefault(node, false);
    }
}
