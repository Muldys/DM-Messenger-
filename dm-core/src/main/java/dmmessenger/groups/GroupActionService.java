package dmmessenger.groups;

import dmmessenger.config.SecurityOptions;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Shared action validation and repository dispatch. Roles and passwords remain repository rules. */
public final class GroupActionService {
    private GroupActionService() { }

    public static RequestGuard.Action budget(String action) {
        if (action == null) return null;
        return switch (action) {
            case "LIST_MY", "SEARCH", "GET_DETAILS" -> RequestGuard.Action.READ;
            case "CREATE" -> RequestGuard.Action.GROUP_CREATE;
            case "JOIN", "SET_PASSWORD" -> RequestGuard.Action.PASSWORD_TRY;
            case "ADMIN_JOIN", "LEAVE", "RENAME", "SET_COLOR", "SET_MODERATOR", "SET_VOICE",
                    "KICK", "TRANSFER", "DELETE", "ADMIN_DELETE", "SET_MODE" -> RequestGuard.Action.GROUP_WRITE;
            default -> null;
        };
    }

    public static boolean valid(String action, long groupId, String arg1, String arg2, SecurityOptions security) {
        if (budget(action) == null || !InputRules.text(action, InputRules.MAX_ACTION, false)
                || !InputRules.text(arg1, 512, true) || !InputRules.text(arg2, InputRules.MAX_PASSWORD, true)) return false;
        if (!"LIST_MY".equals(action) && !"SEARCH".equals(action) && !"CREATE".equals(action) && groupId <= 0) return false;
        return switch (action) {
            case "CREATE" -> arg1.length() <= security.limits().maxGroupNameRawLength()
                    && arg2.length() <= security.passwords().maxLength();
            case "RENAME" -> arg1.length() <= security.limits().maxGroupNameRawLength();
            case "SEARCH", "ADMIN_DELETE" -> arg1.length() <= security.limits().maxSearchLength();
            case "JOIN", "SET_PASSWORD" -> arg1.length() <= security.passwords().maxLength();
            case "SET_MODERATOR" -> uuid(arg1) != null && booleanValue(arg2);
            case "KICK", "TRANSFER" -> uuid(arg1) != null;
            case "SET_VOICE" -> booleanValue(arg1);
            case "SET_MODE" -> java.util.Arrays.stream(GroupVoiceMode.values()).anyMatch(mode -> mode.name().equals(arg1));
            default -> true;
        };
    }

    public static boolean privileged(String action) {
        return "ADMIN_JOIN".equals(action) || "ADMIN_DELETE".equals(action);
    }

    public static boolean sendsDetails(String action) {
        return switch (action) {
            case "RENAME", "SET_PASSWORD", "SET_COLOR", "SET_MODERATOR", "SET_VOICE", "KICK", "TRANSFER", "SET_MODE" -> true;
            default -> false;
        };
    }

    /** Caller validates the request and platform permissions immediately before dispatch. */
    public static CompletableFuture<GroupRepository.ActionResult> mutate(GroupRepository groups, UUID actor,
            String actorName, String action, long groupId, String arg1, String arg2) {
        return switch (action) {
            case "CREATE" -> groups.createGroup(actor, actorName, arg1, arg2);
            case "JOIN" -> groups.joinGroup(groupId, actor, actorName, arg1);
            case "ADMIN_JOIN" -> groups.adminJoinGroup(groupId, actor, actorName);
            case "LEAVE" -> groups.leaveGroup(groupId, actor);
            case "RENAME" -> groups.renameGroup(groupId, actor, arg1);
            case "SET_PASSWORD" -> groups.setPassword(groupId, actor, arg1);
            case "SET_COLOR" -> groups.setChatColor(groupId, actor, arg1);
            case "SET_MODERATOR" -> groups.setModerator(groupId, actor, requiredUuid(arg1), Boolean.parseBoolean(arg2));
            case "SET_VOICE" -> groups.setVoiceEnabled(groupId, actor, Boolean.parseBoolean(arg1));
            case "SET_MODE" -> groups.setVoiceMode(groupId, actor, GroupVoiceMode.valueOf(arg1));
            case "KICK" -> groups.kickMember(groupId, actor, requiredUuid(arg1));
            case "TRANSFER" -> groups.transferOwnership(groupId, actor, requiredUuid(arg1));
            case "DELETE" -> groups.deleteGroup(groupId, actor);
            case "ADMIN_DELETE" -> groups.adminDeleteGroup(groupId);
            default -> CompletableFuture.completedFuture(GroupRepository.ActionResult.fail("Неизвестная операция с группой."));
        };
    }

    private static boolean booleanValue(String value) { return "true".equals(value) || "false".equals(value); }
    private static UUID requiredUuid(String value) {
        UUID id = uuid(value);
        if (id == null) throw new IllegalArgumentException("Invalid group member UUID");
        return id;
    }
    public static UUID uuid(String value) {
        if (value == null || value.length() != 36) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }
}
