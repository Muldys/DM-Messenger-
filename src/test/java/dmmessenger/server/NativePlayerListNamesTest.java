package dmmessenger.server;

import dmmessenger.creators.CreatorProfile;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.mixin.PlayerListNameMixin;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NativePlayerListNamesTest {
    private static final UUID ID = UUID.randomUUID();

    @Test void tabUsesEffectiveLuckPermsOrCustomPrefixNicknameLiveAndLuckPermsSuffix() {
        var profile = new CreatorProfile(ID, "Real", "&cVIP",
                "https://www.youtube.com/@creator", "", true, false);
        Set<String> rights = Set.of("dmmessenger.customprefix", "dmmessenger.customprefix.color",
                "dmmessenger.customnickname", "dmmessenger.customnickname.gradient");
        String prefix = FormattingPermissions.prefix(profile.customPrefix(), "&aLP ", rights::contains);
        Component display = NativePlayerListNames.format(true, "Real", ID.toString(), prefix, " &bSuffix",
                "<gradient:#FF0000:#0000FF>Nick</gradient>", "~", rights::contains, profile);
        assertEquals("VIP ~Nick ● LIVE Suffix", display.getString());

        String reset = FormattingPermissions.prefix(null, "&aLP ", rights::contains);
        assertEquals("LP ~Nick ● LIVE Suffix", NativePlayerListNames.format(true, "Real", ID.toString(), reset,
                " &bSuffix", "Nick", "~", rights::contains, profile).getString());

        String revoked = FormattingPermissions.prefix(profile.customPrefix(), "&aLP ", ignored -> false);
        assertEquals("LP Real Suffix", NativePlayerListNames.format(true, "Real", ID.toString(), revoked,
                " &bSuffix", "Nick", "~", ignored -> false, null).getString());
        assertNull(NativePlayerListNames.format(false, "Real", ID.toString(), prefix,
                " &bSuffix", "Nick", "~", rights::contains, profile));
    }

    @Test void unchangedNamesDoNotRequestAnotherPacketAndRevocationClearsTheOverride() {
        var state = new PlayerListNameMixin() { };
        assertFalse(state.dmmessenger$setListName(null));
        assertTrue(state.dmmessenger$setListName(Component.literal("VIP Real")));
        assertEquals("VIP Real", state.dmmessenger$listName().getString());
        assertFalse(state.dmmessenger$setListName(Component.literal("VIP Real")));
        assertTrue(state.dmmessenger$setListName(Component.literal("LP Real")));
        assertTrue(state.dmmessenger$setListName(null));
        assertNull(state.dmmessenger$listName());
        assertFalse(state.dmmessenger$setListName(null));
    }

    @Test void initialPlayerInfoForLateViewersReadsTheSamePlayerOwnedDisplayName() throws Exception {
        ClassNode entry = new ClassNode();
        try (var stream = getClass().getResourceAsStream("/net/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket$Entry.class")) {
            assertNotNull(stream);
            new ClassReader(stream).accept(entry, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        var constructor = entry.methods.stream().filter(method -> method.name.equals("<init>")
                && method.desc.equals("(Lnet/minecraft/server/level/ServerPlayer;)V")).findFirst().orElseThrow();
        boolean usesDisplayGetter = false;
        for (var instruction : constructor.instructions)
            if (instruction instanceof MethodInsnNode call && call.owner.equals("net/minecraft/server/level/ServerPlayer")
                    && call.name.equals("getTabListDisplayName") && call.desc.equals("()Lnet/minecraft/network/chat/Component;"))
                usesDisplayGetter = true;
        assertTrue(usesDisplayGetter, "Initial entries must use the getter overridden by the list-name mixin");
    }
}
