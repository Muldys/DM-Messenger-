package dmmessenger.groups;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GroupRolesTest {
    @Test void roleMatrixAndSnapshotIsolation() {
        UUID owner = UUID.randomUUID(), mod = UUID.randomUUID(), otherMod = UUID.randomUUID();
        UUID member = UUID.randomUUID(), outsider = UUID.randomUUID();
        var members = new ArrayList<>(List.of(
                new GroupRepository.GroupMember(owner, "Owner", 1, false),
                new GroupRepository.GroupMember(mod, "Mod", 2, true),
                new GroupRepository.GroupMember(otherMod, "OtherMod", 3, true),
                new GroupRepository.GroupMember(member, "Member", 4, false)));
        var group = new GroupRepository.GroupDetails(1, "Team", owner, "Owner", true, true, 0x55FFFF, members);
        members.clear();
        assertEquals(4, group.members().size());
        assertTrue(GroupRoles.canKick(group, owner, mod));
        assertTrue(GroupRoles.canKick(group, mod, member));
        assertFalse(GroupRoles.canKick(group, mod, otherMod));
        assertFalse(GroupRoles.canKick(group, mod, owner));
        assertFalse(GroupRoles.canKick(group, member, mod));
        assertFalse(GroupRoles.canKick(group, outsider, member));
        assertFalse(GroupRoles.canKick(group, owner, outsider));
        assertTrue(group.canManage(mod));
        assertFalse(group.canManage(member));
    }
}
