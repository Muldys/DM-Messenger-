package dmmessenger.groups;

import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.TabsSyncPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GroupAppearancePayloadTest {
    @Test
    void formattedNameAndColorSurviveTabSynchronization() {
        RegistryByteBuf buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            var value = new TabsSyncPayload(List.of(new TabsSyncPayload.TabEntry("group:7",
                    "<gradient:#680CC3:#D200FF>Team</gradient>", "group:7", true, 0x680CC3)));
            TabsSyncPayload.CODEC.encode(buffer, value);
            assertEquals(value, TabsSyncPayload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally { buffer.release(); }
    }

    @Test
    void groupSnapshotAndDetailsPreserveAppearanceAndMembers() {
        RegistryByteBuf buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            var snapshot = new GroupsSnapshotPayload(5, List.of(new GroupsSnapshotPayload.GroupEntry(
                    7, "<bold>Team</bold>", "owner", "Owner", true, 2, true, 0xD200FF)), List.of(), "", false, false);
            GroupsSnapshotPayload.CODEC.encode(buffer, snapshot);
            assertEquals(snapshot, GroupsSnapshotPayload.CODEC.decode(buffer));
            var details = new GroupDetailsPayload(7, "<bold>Team</bold>", "owner", "Owner", true, true,
                    0xD200FF, List.of(new GroupDetailsPayload.MemberEntry("member", "Member", true)));
            GroupDetailsPayload.CODEC.encode(buffer, details);
            assertEquals(details, GroupDetailsPayload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally { buffer.release(); }
    }
}
