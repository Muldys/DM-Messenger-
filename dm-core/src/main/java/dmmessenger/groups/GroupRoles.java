package dmmessenger.groups;

import java.util.UUID;

/** Group role decisions shared by every server adapter and persistence implementation. */
public final class GroupRoles {
    private GroupRoles() { }

    public static boolean owner(GroupRepository.GroupDetails group, UUID actor) {
        return group.ownerUuid().equals(actor);
    }

    public static boolean member(GroupRepository.GroupDetails group, UUID actor) {
        return group.members().stream().anyMatch(m -> m.playerUuid().equals(actor));
    }

    public static boolean moderator(GroupRepository.GroupDetails group, UUID actor) {
        return group.members().stream().anyMatch(m -> m.playerUuid().equals(actor) && m.moderator());
    }

    public static boolean canManage(GroupRepository.GroupDetails group, UUID actor) {
        return owner(group, actor) || moderator(group, actor);
    }

    public static boolean canKick(GroupRepository.GroupDetails group, UUID actor, UUID target) {
        return canManage(group, actor) && member(group, target) && !owner(group, target)
                && (owner(group, actor) || !moderator(group, target));
    }
}
