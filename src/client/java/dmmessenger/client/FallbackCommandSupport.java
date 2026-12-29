package dmmessenger.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import java.util.Set;

/** Checks the permission-filtered command tree received from this server. */
public final class FallbackCommandSupport {
    private FallbackCommandSupport() { }

    public static String privateMessageCommand(CommandNode<?> root) {
        if (root == null) return "";
        for (String name : new String[]{"tell", "msg", "w", "m"}) {
            CommandNode<?> node = root.getChild(name);
            if (node != null && messageShape(node, 0, false, new java.util.HashSet<>())) return name;
        }
        return "";
    }

    private static boolean messageShape(CommandNode<?> node, int depth, boolean target, Set<CommandNode<?>> visited) {
        if (depth > 4 || !visited.add(node)) return false;
        if (node.getRedirect() != null && messageShape(node.getRedirect(), depth + 1, target, visited)) return true;
        for (CommandNode<?> child : node.getChildren()) {
            if (!(child instanceof ArgumentCommandNode<?, ?> argument)) continue;
            var type = argument.getType();
            boolean message = type.getClass().getName().equals("net.minecraft.commands.arguments.MessageArgument")
                    || type instanceof StringArgumentType string && string.getType() == StringArgumentType.StringType.GREEDY_PHRASE;
            if (target && message && child.getCommand() != null) return true;
            if (!target && messageShape(child, depth + 1, true, visited)) return true;
        }
        return false;
    }

    public static boolean safePlayerName(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    public static boolean safeMessage(String text) {
        return text != null && !text.isBlank() && text.length() <= 256
                && text.codePoints().noneMatch(character -> Character.isISOControl(character) || character == 0x00a7);
    }

    public static int privateMessageLimit(String command, String player) {
        return command == null || !safePlayerName(player) ? 0 : Math.max(0, 256 - command.length() - player.length() - 2);
    }

    /** Includes the command and recipient in vanilla's packet length limit. */
    public static String composePrivateMessage(String command, String player, String text) {
        if (!Set.of("tell", "msg", "w", "m").contains(command == null ? "" : command)
                || !safeMessage(text) || text.length() > privateMessageLimit(command, player)) return "";
        return command + " " + player + " " + text;
    }
}
