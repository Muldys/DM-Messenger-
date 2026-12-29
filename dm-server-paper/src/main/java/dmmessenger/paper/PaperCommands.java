package dmmessenger.paper;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Command names are the same for vanilla players and optional mod clients. */
final class PaperCommands implements CommandExecutor, TabCompleter {
    private final PaperRuntime runtime;
    PaperCommands(PaperRuntime runtime) { this.runtime = runtime; }

    @Override public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
        String name = command.getName();
        if (name.equals("dmmessenger") && args.length > 0 && args[0].equalsIgnoreCase("auth")) {
            runtime.authenticationCommand(source, args);
            return true;
        }
        if (source instanceof Player player && !runtime.current(player)) {
            runtime.authenticationNotice(player);
            return true;
        }
        if (name.equals("genvoicemes") || name.equals("adminvoicemes")) {
            boolean moderation = name.equals("adminvoicemes");
            String permission = moderation ? "dmmessenger.voicemessages.admin.toggle" : "dmmessenger.voicemessages.general.toggle";
            if (!runtime.allowed(source, permission)) runtime.notice(source, runtime.config().message("command.no_permission"));
            else if (args.length != 1 || !List.of("on", "off").contains(args[0].toLowerCase(Locale.ROOT)))
                runtime.notice(source, "/" + name + " on|off");
            else runtime.setChatVoice(source, moderation, args[0].equalsIgnoreCase("on"));
            return true;
        }
        if (name.equals("dmmessenger")) {
            if (!runtime.allowed(source, "dmmessenger.reload")) { runtime.notice(source, runtime.config().message("command.no_permission")); return true; }
            String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "status" -> runtime.status(source);
                case "reload" -> runtime.reload(source, null);
                case "config-language" -> {
                    if (args.length == 2 && List.of("ru", "en", "auto").contains(args[1])) runtime.reload(source, args[1]);
                    else runtime.notice(source, "/dmmessenger config-language ru|en|auto");
                }
                default -> runtime.notice(source, "/dmmessenger status|reload|config-language ru|en|auto");
            }
            return true;
        }
        if (name.equals("youtube") || name.equals("twitch")) {
            runtime.creatorCommands.command(source, dmmessenger.creators.CreatorPlatform.valueOf(name.toUpperCase(Locale.ROOT)), args);
            return true;
        }
        if (name.equals("ac")) {
            if (args.length == 0) runtime.notice(source, "/ac <сообщение>");
            else runtime.chat().handleAdminCommand(source instanceof Player player ? player.getUniqueId() : null,
                    tail(args, 0), node -> runtime.allowed(source, node), error -> runtime.notice(source, error));
            return true;
        }
        if (name.equals("mute") || name.equals("unmute")) {
            if (args.length == 0) runtime.notice(source, "/" + name + " <игрок>" + (name.equals("mute") ? " [срок] [причина]" : ""));
            else runtime.moderation(source, args[0], tail(args, 1), name.equals("unmute"));
            return true;
        }
        if (!(source instanceof Player player)) { runtime.notice(source, "[DM] Команда доступна только игроку."); return true; }
        if (!runtime.current(player)) return true;
        switch (name) {
            case "chatmode" -> {
                if (!runtime.allowed(player, "dmmessenger.general")) { runtime.notice(player, runtime.config().message("command.no_permission")); return true; }
                if (args.length == 0) runtime.globalDefault(player.getUniqueId(), !runtime.globalDefault(player.getUniqueId()));
                else if (args.length == 1 && List.of("local", "global").contains(args[0].toLowerCase(Locale.ROOT)))
                    runtime.globalDefault(player.getUniqueId(), args[0].equalsIgnoreCase("global"));
                else { runtime.notice(player, "/chatmode local|global"); return true; }
                runtime.notice(player, "[DM] Чат: " + (runtime.globalDefault(player.getUniqueId()) ? "глобальный" : "локальный"));
            }
            case "msg" -> { if (args.length < 2) runtime.notice(player, "/msg <игрок> <сообщение>"); else runtime.privateMessages.send(player.getUniqueId(), args[0], tail(args, 1)); }
            case "r" -> { if (args.length == 0) runtime.notice(player, "/r <сообщение>"); else runtime.privateMessages.reply(player.getUniqueId(), tail(args, 0)); }
            case "msgt" -> runtime.privateMessages.toggleMessages(player.getUniqueId());
            case "ignore" -> { if (args.length != 1) runtime.notice(player, "/ignore <игрок>"); else runtime.toggleIgnore(player, args[0]); }
            case "messenger" -> runtime.messengerActions.open(player, args.length == 0 ? null : args[0]);
            case "groups" -> { if (!runtime.voiceGroupCommand(player, args)) {
                if (args.length == 0) runtime.groupActions.open(player); else runtime.groupActions.command(player, args);
            } }
            case "report", "reports", "myreports" -> runtime.reports.command(player, name, args);
            case "customnickname" -> { if (args.length == 0) runtime.notice(player, "/customnickname <имя|reset>"); else runtime.nickname(player, tail(args, 0)); }
            case "customprefix" -> { if (args.length == 0) runtime.notice(player, "/customprefix <префикс|reset>"); else runtime.creatorCommands.prefix(player, tail(args, 0)); }
            default -> { }
        }
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender source, Command command, String alias, String[] args) {
        if (source instanceof Player player && !runtime.current(player)) return List.of();
        List<String> values = List.of();
        String name = command.getName();
        if (name.equals("youtube") || name.equals("twitch")) {
            var platform = dmmessenger.creators.CreatorPlatform.valueOf(name.toUpperCase(Locale.ROOT));
            String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
            return runtime.creatorCommands.suggestions(source, platform, args).stream()
                    .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        if (args.length == 1) {
            values = switch (name) {
                case "dmmessenger" -> runtime.allowed(source, "dmmessenger.reload") ? List.of("status", "reload", "config-language") : List.of();
                case "chatmode" -> List.of("local", "global");
                case "customprefix" -> runtime.allowed(source, "dmmessenger.customprefix") ? List.of("reset") : List.of();
                case "genvoicemes" -> runtime.allowed(source, "dmmessenger.voicemessages.general.toggle") ? List.of("on", "off") : List.of();
                case "adminvoicemes" -> runtime.allowed(source, "dmmessenger.voicemessages.admin.toggle") ? List.of("on", "off") : List.of();
                case "groups" -> List.of("list", "search", "create", "join", "leave", "details", "rename", "color", "voice", "password", "promote", "demote", "kick", "transfer", "delete", "chat", "adminjoin", "admindelete");
                case "reports" -> List.of("list", "status", "teleport");
                case "msg", "ignore", "messenger", "mute", "unmute", "report" -> Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
                default -> List.of();
            };
        } else if (name.equals("dmmessenger") && args.length == 2 && args[0].equalsIgnoreCase("config-language")) values = List.of("ru", "en", "auto");
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
    private static String tail(String[] args, int from) { return String.join(" ", Arrays.copyOfRange(args, from, args.length)); }
}
