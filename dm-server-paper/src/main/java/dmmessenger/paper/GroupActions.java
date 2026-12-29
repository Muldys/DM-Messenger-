package dmmessenger.paper;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.groups.GroupActionService;
import dmmessenger.groups.GroupRepository;
import dmmessenger.protocol.Messages;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Paper presentation of the shared group actions. All entry points run on the server thread. */
public final class GroupActions {
    private static final String USE = "dmmessenger.groups.use";
    private static final String ADMIN = "dmmessenger.group.admin.delete";

    public interface Context extends PaperAccess {
        ConfigSnapshot config();
        GroupRepository groups();
        RequestGuard guard();
        boolean allowed(Player player, String permission);
        void execute(Runnable task);
        void notice(Player player, String text);
        void syncTabs(UUID player);
        void send(UUID player, Object message);
        boolean hasClient(UUID player);
        void groupChat(Player player, long groupId, String message);
        default void groupChanged(long groupId, GroupRepository.GroupDetails details) { }
    }

    private final Context context;
    public GroupActions(Context context) { this.context = context; }

    public void open(Player player) {
        if (!permitted(player)) return;
        if (context.hasClient(player.getUniqueId())) {
            context.send(player.getUniqueId(), new Messages.OpenGroupsGui((int) (System.currentTimeMillis() & 0x7fffffff)));
            handle(player, new Messages.GroupAction("LIST_MY", 0, "", ""));
        } else {
            usage(player);
            command(player, new String[]{"list"});
        }
    }

    public void handle(Player player, Messages.GroupAction request) { dispatch(player, request, false); }

    private void dispatch(Player player, Messages.GroupAction request, boolean command) {
        if (!permitted(player) || request == null) return;
        String action = request.action(), arg1 = request.arg1(), arg2 = request.arg2();
        if (!GroupActionService.valid(action, request.groupId(), arg1, arg2, context.config().security())) {
            if (command) context.notice(player, "§c[DM] Некорректные параметры группы.");
            return;
        }
        if (!budget(player, GroupActionService.budget(action))) return;
        long session = context.session(player);
        if (GroupActionService.privileged(action) && !context.allowed(player, ADMIN)) {
            denied(player);
            return;
        }
        String missing = FormattingPermissions.missingGroupAction(action, arg1, node -> context.allowed(player, node));
        if (missing != null) {
            context.notice(player, context.config().message("format.no_permission").replace("{permission}", missing));
            return;
        }
        switch (action) {
            case "LIST_MY", "SEARCH" -> snapshot(player, "SEARCH".equals(action) ? arg1 : "", "", false, command,
                    "SEARCH".equals(action));
            case "GET_DETAILS" -> context.groups().getGroupDetails(request.groupId()).whenComplete((details, error) ->
                    context.execute(() -> {
                        if (!active(player, session)) return;
                        if (error != null) { failure(player); return; }
                        if (details == null || !member(details, player.getUniqueId())) {
                            context.notice(player, "§c[DM] Группа недоступна.");
                            return;
                        }
                        details(player.getUniqueId(), details);
                        if (command) context.notice(player, "§6[DM] #" + details.id() + " " + details.name() + ": "
                                + String.join(", ", details.members().stream().map(GroupRepository.GroupMember::playerName).toList()));
                    }));
            default -> GroupActionService.mutate(context.groups(), player.getUniqueId(), player.getName(), action,
                            request.groupId(), arg1, arg2)
                    .whenComplete((result, error) -> context.execute(() -> finish(player, session, request, result, error, command)));
        }
    }

    private void finish(Player actor, long session, Messages.GroupAction request, GroupRepository.ActionResult result,
            Throwable error, boolean command) {
        if (error == null && result != null && result.ok()) {
            long groupId = result.details() != null ? result.details().id() : request.groupId();
            if (groupId > 0) context.groupChanged(groupId,
                    "DELETE".equals(request.action()) || "ADMIN_DELETE".equals(request.action()) ? null : result.details());
            for (UUID id : result.affectedPlayers()) {
                if (id.equals(actor.getUniqueId()) && !context.current(actor, session)) continue;
                context.syncTabs(id);
                if (GroupActionService.sendsDetails(request.action()) && result.details() != null && member(result.details(), id))
                    details(id, result.details());
            }
        }
        if (!active(actor, session)) return;
        if (error != null || result == null) { failure(actor); return; }
        if (command || !context.hasClient(actor.getUniqueId()))
            context.notice(actor, (result.ok() ? "§6[DM] §f" : "§c[DM] ") + result.message());
        if (context.hasClient(actor.getUniqueId())) snapshot(actor,
                "ADMIN_DELETE".equals(request.action()) ? request.arg1() : "", result.message(), !result.ok(), false, false);
    }

    private void snapshot(Player player, String query, String status, boolean error, boolean command, boolean search) {
        long session = context.session(player);
        var own = context.groups().listPlayerGroups(player.getUniqueId());
        var found = context.groups().searchGroups(player.getUniqueId(), query, 40);
        CompletableFuture.allOf(own, found).whenComplete((unused, failure) -> context.execute(() -> {
            if (!active(player, session)) return;
            if (failure != null) { failure(player); return; }
            if (context.hasClient(player.getUniqueId())) context.send(player.getUniqueId(), new Messages.GroupsSnapshot(
                    context.config().maxGroupsPerPlayer(), own.join().stream().map(GroupActions::entry).toList(),
                    found.join().stream().map(GroupActions::entry).toList(), status, error, context.allowed(player, ADMIN)));
            if (command) {
                List<GroupRepository.GroupInfo> groups = search ? found.join() : own.join();
                context.notice(player, "§6[DM] " + (search ? "Найденные группы" : "Ваши группы") + ":");
                if (groups.isEmpty()) context.notice(player, "§7Групп пока нет.");
                for (var group : groups) context.notice(player, "§e#" + group.id() + " §f" + group.name()
                        + " §7(" + group.memberCount() + "; " + (group.hasPassword() ? "с паролем" : "открытая") + ")");
            }
        }));
    }

    private void details(UUID player, GroupRepository.GroupDetails details) {
        if (!context.hasClient(player)) return;
        context.send(player, new Messages.GroupDetails(details.id(), details.name(), details.ownerUuid().toString(),
                details.ownerName(), details.hasPassword(), details.voiceEnabled(), details.chatColor(),
                details.members().stream().map(m -> new Messages.MemberEntry(m.playerUuid().toString(), m.playerName(), m.moderator())).toList(), details.voiceMode().ordinal()));
    }

    /** Vanilla fallback; arguments containing passwords are never copied to feedback or logs. */
    public boolean command(Player player, String[] args) {
        if (!permitted(player)) return true;
        if (args.length == 0) { open(player); return true; }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("list".equals(sub)) { dispatch(player, new Messages.GroupAction("LIST_MY", 0, "", ""), true); return true; }
        if ("search".equals(sub)) { dispatch(player, new Messages.GroupAction("SEARCH", 0, tail(args, 1), ""), true); return true; }
        if ("create".equals(sub)) {
            if (args.length < 2 || args.length > 3) { usage(player); return true; }
            dispatch(player, new Messages.GroupAction("CREATE", 0, args[1], args.length == 3 ? args[2] : ""), true);
            return true;
        }
        if (args.length < 2) { usage(player); return true; }
        long id;
        try { id = Long.parseLong(args[1]); }
        catch (NumberFormatException ignored) { context.notice(player, "§c[DM] Укажите числовой ID группы."); return true; }
        if (id <= 0) { context.notice(player, "§c[DM] ID группы должен быть положительным."); return true; }
        String action = switch (sub) {
            case "join" -> "JOIN";
            case "adminjoin" -> "ADMIN_JOIN";
            case "leave" -> "LEAVE";
            case "delete" -> "DELETE";
            case "admindelete" -> "ADMIN_DELETE";
            case "details" -> "GET_DETAILS";
            case "rename" -> "RENAME";
            case "password" -> "SET_PASSWORD";
            case "color" -> "SET_COLOR";
            case "voice" -> "SET_VOICE";
            case "kick" -> "KICK";
            case "promote", "demote" -> "SET_MODERATOR";
            case "transfer" -> "TRANSFER";
            default -> null;
        };
        if ("chat".equals(sub)) {
            String text = tail(args, 2);
            if (InputRules.text(text, context.config().security().limits().maxTextLength(), false))
                context.groupChat(player, id, text);
            else context.notice(player, "§c[DM] Укажите допустимое сообщение для группы.");
            return true;
        }
        if (action == null) { usage(player); return true; }
        if (List.of("KICK", "SET_MODERATOR", "TRANSFER").contains(action)) {
            if (args.length != 3 || !InputRules.text(args[2], InputRules.MAX_TARGET, false)) { usage(player); return true; }
            resolveMember(player, id, action, args[2], Boolean.toString("promote".equals(sub)));
            return true;
        }
        if ((List.of("RENAME", "SET_COLOR", "SET_VOICE").contains(action) && args.length < 3)
                || (List.of("JOIN", "SET_PASSWORD", "SET_COLOR", "SET_VOICE").contains(action) && args.length > 3)
                || (List.of("ADMIN_JOIN", "LEAVE", "DELETE", "ADMIN_DELETE", "GET_DETAILS").contains(action) && args.length != 2)) {
            usage(player); return true;
        }
        String value = tail(args, 2);
        if ("SET_PASSWORD".equals(action) && "-".equals(value)) value = "";
        dispatch(player, new Messages.GroupAction(action, id, value, ""), true);
        return true;
    }

    private void resolveMember(Player player, long groupId, String action, String target, String flag) {
        UUID uuid = GroupActionService.uuid(target);
        if (uuid != null) { dispatch(player, new Messages.GroupAction(action, groupId, uuid.toString(), flag), true); return; }
        if (!budget(player, RequestGuard.Action.READ)) return;
        long session = context.session(player);
        context.groups().getGroupDetails(groupId).whenComplete((group, error) -> context.execute(() -> {
            if (!active(player, session)) return;
            if (error != null) { failure(player); return; }
            if (group == null || !member(group, player.getUniqueId())) { context.notice(player, "§c[DM] Группа недоступна."); return; }
            var match = group.members().stream().filter(m -> m.playerName().equalsIgnoreCase(target)).findFirst();
            if (match.isEmpty()) { context.notice(player, "§c[DM] Участник группы не найден."); return; }
            dispatch(player, new Messages.GroupAction(action, groupId, match.get().playerUuid().toString(), flag), true);
        }));
    }

    private boolean permitted(Player player) {
        if (!context.current(player)) return false;
        if (!context.allowed(player, USE)) { denied(player); return false; }
        return true;
    }
    private boolean active(Player player, long session) { return context.current(player, session) && context.allowed(player, USE); }
    private boolean budget(Player player, RequestGuard.Action action) {
        if (context.guard().allow(player.getUniqueId(), action)) return true;
        if (context.guard().shouldNotify(player.getUniqueId())) context.notice(player, "§c[DM] Слишком много запросов. Попробуйте позже.");
        return false;
    }
    private void denied(Player player) { context.notice(player, context.config().message("command.no_permission")); }
    private void failure(Player player) { context.notice(player, "§c[DM] Ошибка операции с группой."); }
    private static boolean member(GroupRepository.GroupDetails group, UUID player) {
        return group.members().stream().anyMatch(m -> m.playerUuid().equals(player));
    }
    private static String tail(String[] args, int from) { return String.join(" ", Arrays.copyOfRange(args, Math.min(from, args.length), args.length)); }
    private static Messages.GroupEntry entry(GroupRepository.GroupInfo group) {
        return new Messages.GroupEntry(group.id(), group.name(), group.ownerUuid().toString(), group.ownerName(),
                group.hasPassword(), group.memberCount(), group.isMember(), group.chatColor());
    }
    private void usage(Player player) {
        context.notice(player, "§6[DM] /groups list|search <текст>|create <название> [пароль]");
        context.notice(player, "§7/groups join <id> [пароль]; password <id> [новый пароль]; rename|color <id> <значение>");
        context.notice(player, "§7/groups kick|promote|demote|transfer <id> <игрок>; leave|delete|details <id>; chat <id> <текст>");
    }
}
