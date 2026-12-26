package dmmessenger.paper;

import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FailedStartupCommandsTest {
    @Test void releasesOnlyFailedPluginsCommandsAndRestoresVanillaAliases() {
        Plugin failed = plugin("DMMessenger");
        Plugin other = plugin("OtherPlugin");
        Command failedMsg = new OwnedCommand("msg", failed);
        Command otherTell = new OwnedCommand("tell", other);
        Command vanilla = new OwnedCommand("msg", null);
        Map<String, Command> backing = new HashMap<>(Map.of(
                "msg", failedMsg, "w", failedMsg, "dmmessenger:msg", failedMsg,
                "minecraft:msg", vanilla, "minecraft:w", vanilla,
                "tell", otherTell, "minecraft:tell", vanilla));
        Map<String, Command> known = new java.util.AbstractMap<>() {
            public java.util.Set<Entry<String, Command>> entrySet() {
                return java.util.Collections.unmodifiableMap(backing).entrySet();
            }
            public Command put(String key, Command value) { return backing.put(key, value); }
            public Command remove(Object key) { return backing.remove(key); }
            public Command putIfAbsent(String key, Command value) {
                throw new UnsupportedOperationException("Forwarded maps require put");
            }
        };
        CommandMap map = (CommandMap) Proxy.newProxyInstance(CommandMap.class.getClassLoader(),
                new Class<?>[]{CommandMap.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getKnownCommands")) return known;
                    throw new UnsupportedOperationException(method.getName());
                });

        DMMessengerPlugin.restoreVanillaCommands(map, failed);

        assertSame(vanilla, known.get("msg"));
        assertSame(vanilla, known.get("w"));
        assertSame(otherTell, known.get("tell"));
        assertSame(vanilla, known.get("minecraft:msg"));
        assertFalse(known.containsKey("dmmessenger:msg"));
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> method.getName().equals("getName") ? name : null);
    }

    private static final class OwnedCommand extends Command implements PluginIdentifiableCommand {
        private final Plugin owner;
        OwnedCommand(String name, Plugin owner) { super(name); this.owner = owner; }
        public Plugin getPlugin() { return owner; }
        public boolean execute(CommandSender sender, String label, String[] arguments) { return true; }
    }
}
