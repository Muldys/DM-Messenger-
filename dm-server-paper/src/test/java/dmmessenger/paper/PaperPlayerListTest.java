package dmmessenger.paper;

import dmmessenger.creators.CreatorProfile;
import dmmessenger.format.FormattingPermissions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PaperPlayerListTest {
    @Test void luckPermsMetadataSurroundsTheNameAndLiveFollowsTheNickname() {
        var creator = new CreatorProfile(UUID.randomUUID(), "Real", null,
                "https://www.youtube.com/@creator", "", true, false);
        var rendered = PaperPlayerList.name("Real", "Nick", "&a[LP] ", " &6[SUFFIX]", creator);
        assertEquals("[LP] Nick ● LIVE [SUFFIX]", PlainTextComponentSerializer.plainText().serialize(rendered));
        assertTrue(colors(rendered).contains(0x55FF55));
        assertTrue(colors(rendered).contains(0xFFAA00));
        String custom = FormattingPermissions.prefix("&d[Custom]", "&a[LP] ", node -> true);
        assertEquals("[Custom] Real [SUFFIX]", plain(PaperPlayerList.name("Real", "Real", custom, " [SUFFIX]", null)));
        String reset = FormattingPermissions.prefix(null, "&a[LP] ", node -> true);
        assertEquals("[LP] Real [SUFFIX]", plain(PaperPlayerList.name("Real", "Real", reset, " [SUFFIX]", null)));
    }

    @Test void metadataChangesRefreshOnceAndRevocationRestoresTheOriginalName() {
        var list = new PaperPlayerList();
        var f = new FakePlayer();
        list.update(f.player, Component.text("[LP] Player [Suffix]"));
        list.update(f.player, Component.text("[LP] Player [Suffix]"));
        assertEquals(1, f.updates);
        list.update(f.player, Component.text("[NewLP] Player [NewSuffix]"));
        assertEquals(2, f.updates);
        assertEquals("[NewLP] Player [NewSuffix]", plain(f.name));
        list.update(f.player, null);
        assertEquals("Player", plain(f.name));
        assertEquals(3, f.updates);
        list.update(f.player, Component.text("[LP] Player"));
        list.close();
        assertEquals("Player", plain(f.name));
    }

    @Test void shutdownPreservesALaterNameFromAnotherPluginAndQuitDropsConnectionState() {
        var list = new PaperPlayerList();
        var f = new FakePlayer();
        list.update(f.player, Component.text("[LP] Player"));
        f.name = Component.text("Another plugin");
        list.close();
        assertEquals("Another plugin", plain(f.name));
        list.update(f.player, Component.text("[LP] Player"));
        list.quit(f.player);
        list.close();
        assertEquals("[LP] Player", plain(f.name));
    }

    private static String plain(Component value) { return PlainTextComponentSerializer.plainText().serialize(value); }

    private static java.util.List<Integer> colors(Component value) {
        var result = new java.util.ArrayList<Integer>();
        if (value.color() != null) result.add(value.color().value());
        for (Component child : value.children()) result.addAll(colors(child));
        return result;
    }

    private static final class FakePlayer {
        Component name = Component.text("Player");
        int updates;
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "playerListName" -> {
                        if (args == null || args.length == 0) yield name;
                        name = (Component) args[0]; updates++; yield null;
                    }
                    case "isOnline" -> true;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
