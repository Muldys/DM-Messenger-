package dmmessenger.paper;

import dmmessenger.config.SecurityOptions;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.groups.GroupActionService;
import dmmessenger.groups.GroupNames;
import dmmessenger.groups.GroupRepository;
import dmmessenger.security.RequestGuard;
import dmmessenger.voice.call.CallSessionService;
import dmmessenger.voice.call.VoiceConversation;
import dmmessenger.voice.group.VoiceGroupControl;
import dmmessenger.voice.group.VoiceGroupIds;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Server-thread bridge. DM membership and password checks remain repository operations. */
final class PaperVoiceGroups implements AutoCloseable {
    interface Context {
        GroupRepository groups();
        RequestGuard guard();
        SecurityOptions security();
        Player player(UUID id, UUID session);
        boolean nativeClient(Player player);
        boolean allowed(Player player, String permission);
        void execute(Runnable action);
        void notice(Player player, String message);
        void groupChanged(long group, GroupRepository.GroupDetails details);
        void syncTabs(UUID player);
        VoiceConversation activeGroup(UUID player, UUID session);
        UUID audioScope(UUID conversation);
        Map<Long, VoiceGroupControl.Group> nativeGroups();
        CallSessionService.Result join(Player player, UUID session, GroupRepository.GroupDetails group);
        CallSessionService.Result leave(Player player, UUID session);
        void publish(UUID player, UUID session, VoiceGroupControl.Snapshot snapshot);
    }
    private record Response(String message, String requestId) { }
    private final Context context;
    private final Map<UUID, UUID> online = new HashMap<>();
    private final Map<UUID, List<GroupRepository.GroupInfo>> catalogs = new HashMap<>();
    private final Map<UUID, VoiceGroupControl.Snapshot> sent = new HashMap<>();
    private final Map<UUID, List<Response>> loading = new HashMap<>();
    private final Set<UUID> busy = new HashSet<>();
    private final Map<UUID, Integer> retryAfter = new HashMap<>();
    private final Map<Long, GroupRepository.GroupDetails> changed = new LinkedHashMap<>();
    private long revision;
    private int tick;
    private boolean closed;

    PaperVoiceGroups(Context context) { this.context = context; }

    boolean command(Player actor, UUID session, String[] args) {
        if (!context.nativeClient(actor)) return false;
        if (!context.allowed(actor, "dmmessenger.groups.use")) { context.notice(actor, "[DM] FORBIDDEN"); return true; }
        String sub = args.length == 0 ? "browse" : args[0].toLowerCase(Locale.ROOT);
        VoiceGroupControl.Action action = switch (sub) {
            case "browse", "list" -> VoiceGroupControl.Action.LIST;
            case "info" -> VoiceGroupControl.Action.DETAILS;
            case "create" -> VoiceGroupControl.Action.CREATE;
            case "join" -> VoiceGroupControl.Action.JOIN;
            case "leave" -> args.length == 1 ? VoiceGroupControl.Action.LEAVE : null;
            case "rename" -> VoiceGroupControl.Action.RENAME;
            case "password" -> VoiceGroupControl.Action.SET_PASSWORD;
            case "mode" -> VoiceGroupControl.Action.SET_MODE;
            case "delete" -> args.length == 1 ? VoiceGroupControl.Action.DELETE : null;
            case "kick" -> VoiceGroupControl.Action.KICK;
            case "transfer" -> VoiceGroupControl.Action.TRANSFER;
            case "set", "unset" -> null;
            default -> null;
        };
        if ((sub.equals("set") || sub.equals("unset")) && args.length >= 2)
            action = args[1].equals("name") ? VoiceGroupControl.Action.RENAME : args[1].equals("password") ? VoiceGroupControl.Action.SET_PASSWORD : null;
        if (action == null) return false;
        var active = context.activeGroup(actor.getUniqueId(), session);
        UUID group = active == null ? null : VoiceGroupIds.fromDmId(active.groupId());
        String name = "", password = ""; UUID target = null;
        if (action == VoiceGroupControl.Action.CREATE) {
            var flags = nativeFlags(args);
            if (flags == null) { context.notice(actor, "[DM] /groups create name: <название> password: <пароль>"); return true; }
            name = flags.getOrDefault("name", ""); password = flags.getOrDefault("password", "");
        } else if (action == VoiceGroupControl.Action.JOIN) {
            if (args.length < 2 || (group = parseGroup(args[1])) == null || args.length > 3) {
                context.notice(actor, "[DM] /groups join <UUID или ID группы> [пароль]"); return true;
            }
            password = args.length == 3 ? args[2] : "";
        } else if (action == VoiceGroupControl.Action.RENAME || action == VoiceGroupControl.Action.SET_PASSWORD || action == VoiceGroupControl.Action.SET_MODE) {
            int start = sub.equals("set") || sub.equals("unset") ? 2 : 1;
            String value = sub.equals("unset") ? "" : String.join(" ", Arrays.copyOfRange(args, Math.min(start, args.length), args.length));
            if (action == VoiceGroupControl.Action.RENAME || action == VoiceGroupControl.Action.SET_MODE)
                name = action == VoiceGroupControl.Action.SET_MODE ? value.toUpperCase(Locale.ROOT) : value;
            else password = value.equals("-") ? "" : value;
        } else if (action == VoiceGroupControl.Action.KICK || action == VoiceGroupControl.Action.TRANSFER) {
            if (group == null || args.length != 2) { context.notice(actor, "[DM] /groups " + sub + " <участник>"); return true; }
            try { target = UUID.fromString(args[1]); } catch (IllegalArgumentException ignored) { }
            if (target == null) {
                if (!context.guard().allow(actor.getUniqueId(), RequestGuard.Action.READ)) { context.notice(actor, "[DM] THROTTLED"); return true; }
                UUID selectedGroup = group; var selectedAction = action;
                context.groups().getGroupDetails(VoiceGroupIds.toDmId(group)).whenComplete((details, error) -> context.execute(() -> {
                    if (context.player(actor.getUniqueId(), session) != actor) return;
                    var member = details == null ? null : details.members().stream().filter(m -> m.playerName().equalsIgnoreCase(args[1])).findFirst().orElse(null);
                    if (error != null || member == null) context.notice(actor, "[DM] Участник не найден.");
                    else handle(new VoiceGroupControl.Request(actor.getUniqueId(), session, selectedAction, selectedGroup, "", "", member.playerUuid(), "command:action"));
                }));
                return true;
            }
        }
        handle(new VoiceGroupControl.Request(actor.getUniqueId(), session, action, group, name, password, target,
                action == VoiceGroupControl.Action.LIST ? "command:list" : action == VoiceGroupControl.Action.DETAILS ? "command:info" : "command:action"));
        return true;
    }

    private static UUID parseGroup(String value) {
        try { UUID id = UUID.fromString(value); return VoiceGroupIds.toDmId(id) > 0 ? id : null; }
        catch (IllegalArgumentException ignored) {
            try { long id = Long.parseLong(value); return id > 0 ? VoiceGroupIds.fromDmId(id) : null; }
            catch (IllegalArgumentException invalid) { return null; }
        }
    }
    static Map<String, String> nativeFlags(String[] args) {
        var values = new LinkedHashMap<String, String>();
        if (args.length == 1) return values;
        if (!args[1].endsWith(":")) {
            if (args.length > 3) return null;
            values.put("name", args[1]); if (args.length == 3) values.put("password", args[2]); return values;
        }
        String key = null;
        for (int i = 1; i < args.length; i++) {
            if (args[i].endsWith(":")) {
                key = args[i].substring(0, args[i].length() - 1);
                if (!List.of("name", "password", "persistent").contains(key) || values.containsKey(key)) return null;
                values.put(key, "");
            } else if (key == null) return null;
            else values.put(key, values.get(key).isEmpty() ? args[i] : values.get(key) + " " + args[i]);
        }
        if (values.containsKey("persistent") && !values.get("persistent").equals("false")) return null;
        return values;
    }

    void tick(Map<UUID, UUID> sessions) {
        if (closed) return;
        for (var entry : List.copyOf(online.entrySet())) if (!entry.getValue().equals(sessions.get(entry.getKey()))) {
            UUID id = entry.getKey(); catalogs.remove(id); sent.remove(id); loading.remove(id); busy.remove(id); retryAfter.remove(id);
        }
        online.clear(); online.putAll(sessions); tick++;
        for (var entry : online.entrySet()) {
            Player player = context.player(entry.getKey(), entry.getValue());
            if (player == null || !context.nativeClient(player)) continue;
            if (!context.allowed(player, "dmmessenger.groups.use")) {
                send(entry.getKey(), entry.getValue(), new VoiceGroupControl.Snapshot(List.of(), null, null, "FORBIDDEN"));
                continue;
            }
            if ((!catalogs.containsKey(entry.getKey()) || tick % 200 == 0) && tick >= retryAfter.getOrDefault(entry.getKey(), 0))
                load(entry.getKey(), entry.getValue(), "", "");
            publish(entry.getKey(), entry.getValue(), "", "");
        }
    }

    void handle(VoiceGroupControl.Request request) {
        if (closed || request == null) return;
        Player player = context.player(request.playerId(), request.sessionId());
        if (player == null) return;
        if (!context.nativeClient(player) || !context.allowed(player, "dmmessenger.groups.use")) { reply(request, "FORBIDDEN"); return; }
        if (request.action() == VoiceGroupControl.Action.LIST || request.action() == VoiceGroupControl.Action.DETAILS) {
            if (request.action() == VoiceGroupControl.Action.DETAILS && request.groupId() != null
                    && VoiceGroupIds.toDmId(request.groupId()) <= 0) { reply(request, "NOT_FOUND"); return; }
            if (!context.guard().allow(request.playerId(), RequestGuard.Action.READ)) { reply(request, "THROTTLED"); return; }
            load(request.playerId(), request.sessionId(), "", request.requestId()); return;
        }
        if (busy.contains(request.playerId())) { reply(request, "BUSY"); return; }
        if (request.action() == VoiceGroupControl.Action.LEAVE) {
            if (!context.guard().allow(request.playerId(), RequestGuard.Action.GROUP_WRITE)) { reply(request, "THROTTLED"); return; }
            var result = context.leave(player, request.sessionId()); reply(request, code(result)); return;
        }
        long id = VoiceGroupIds.toDmId(request.groupId());
        if (request.action() != VoiceGroupControl.Action.CREATE && id <= 0) { reply(request, "NOT_FOUND"); return; }
        if (request.action() == VoiceGroupControl.Action.JOIN) {
            if (!context.guard().allow(request.playerId(), RequestGuard.Action.PASSWORD_TRY)) { reply(request, "THROTTLED"); return; }
            busy.add(request.playerId()); long before = revision;
            context.groups().getGroupDetails(id).orTimeout(5, TimeUnit.SECONDS).whenComplete((group, error) -> context.execute(() -> {
                if (!current(request)) return;
                if (error != null || before != revision) { done(request, "UNAVAILABLE"); return; }
                if (group == null || !group.voiceEnabled()) { done(request, "FORBIDDEN"); return; }
                if (group.members().stream().anyMatch(member -> member.playerUuid().equals(request.playerId()))) {
                    done(request, code(context.join(player, request.sessionId(), group)));
                } else mutate(player, request, "JOIN", id, request.password(), "");
            }));
            return;
        }
        String action = request.action().name();
        String name = request.name(), password = request.password();
        if (request.action() == VoiceGroupControl.Action.UPDATE_SETTINGS) {
            if (!context.guard().allow(request.playerId(), RequestGuard.Action.GROUP_WRITE)
                    || !context.guard().allow(request.playerId(), RequestGuard.Action.PASSWORD_TRY)
                    || name != null && !GroupActionService.valid("RENAME", id, name, "", context.security())
                    || password != null && !GroupActionService.valid("SET_PASSWORD", id, password, "", context.security())) {
                reply(request, "FORBIDDEN"); return;
            }
            if (name != null && FormattingPermissions.missingGroupAction("RENAME", name,
                    node -> context.allowed(player, node)) != null) { reply(request, "FORBIDDEN"); return; }
            busy.add(request.playerId());
            complete(player, request, context.groups().updateSettings(id, request.playerId(), name, password)); return;
        }
        if (request.action() == VoiceGroupControl.Action.CREATE && (name == null || name.isBlank())) name = "Группа " + player.getName();
        String arg1 = switch (request.action()) {
            case CREATE, RENAME, SET_MODE -> name;
            case SET_PASSWORD -> password;
            case KICK, TRANSFER -> request.targetPlayer() == null ? "" : request.targetPlayer().toString();
            default -> "";
        };
        String arg2 = request.action() == VoiceGroupControl.Action.CREATE ? Objects.requireNonNullElse(password, "") : "";
        if (!GroupActionService.valid(action, id, Objects.requireNonNullElse(arg1, ""), arg2, context.security())
                || !context.guard().allow(request.playerId(), GroupActionService.budget(action))
                || FormattingPermissions.missingGroupAction(action, Objects.requireNonNullElse(arg1, ""),
                        node -> context.allowed(player, node)) != null) { reply(request, "FORBIDDEN"); return; }
        busy.add(request.playerId()); mutate(player, request, action, id, arg1, arg2);
    }

    private void mutate(Player actor, VoiceGroupControl.Request request, String action, long id, String arg1, String arg2) {
        var operation = GroupActionService.mutate(context.groups(), request.playerId(), actor.getName(), action, id, arg1, arg2);
        if (request.action() == VoiceGroupControl.Action.CREATE && request.groupMode() >= 0)
            operation = operation.thenCompose(result -> result.ok() && result.details() != null
                    ? context.groups().setVoiceMode(result.details().id(), request.playerId(), dmmessenger.groups.GroupVoiceMode.fromWire(request.groupMode()))
                    : CompletableFuture.completedFuture(result));
        complete(actor, request, operation);
    }
    private void complete(Player actor, VoiceGroupControl.Request request, CompletableFuture<GroupRepository.ActionResult> operation) {
        operation.orTimeout(10, TimeUnit.SECONDS).whenComplete((result, error) -> context.execute(() -> {
            if (closed) return;
            if (error == null && result != null && result.ok()) {
                long id = result.details() != null ? result.details().id() : VoiceGroupIds.toDmId(request.groupId());
                context.groupChanged(id, result.details());
                for (UUID member : result.affectedPlayers()) context.syncTabs(member);
            }
            if (!current(request)) return;
            if (error != null || result == null) { done(request, "FAILED"); return; }
            if (!result.ok()) {
                context.notice(actor, "[DM] " + result.message());
                done(request, request.action() == VoiceGroupControl.Action.JOIN && result.message().toLowerCase(Locale.ROOT).contains("парол")
                        ? "WRONG_PASSWORD" : "FORBIDDEN"); return;
            }
            if (request.action() == VoiceGroupControl.Action.CREATE || request.action() == VoiceGroupControl.Action.JOIN) {
                if (result.details() == null) { done(request, "FAILED"); return; }
                done(request, code(context.join(actor, request.sessionId(), result.details())));
            } else done(request, "OK");
        }));
    }

    private boolean current(VoiceGroupControl.Request request) {
        return !closed && context.player(request.playerId(), request.sessionId()) != null;
    }
    private static String code(CallSessionService.Result result) { return result.code() == CallSessionService.Code.OK ? "OK" : result.code().name(); }
    private void done(VoiceGroupControl.Request request, String message) { busy.remove(request.playerId()); reply(request, message); }
    private void reply(VoiceGroupControl.Request request, String message) {
        publish(request.playerId(), request.sessionId(), message, request.requestId());
    }

    private void load(UUID id, UUID session, String message, String requestId) {
        if (closed || context.player(id, session) == null) return;
        var responses = loading.get(id);
        if (responses != null) { if ((!requestId.isEmpty() || !message.isEmpty()) && responses.size() < 16) responses.add(new Response(message, requestId)); return; }
        if (loading.size() >= 16 || tick < retryAfter.getOrDefault(id, 0)) {
            if (!requestId.isEmpty()) publish(id, session, "THROTTLED", requestId);
            return;
        }
        retryAfter.put(id, tick + 200);
        var waiting = new ArrayList<Response>(); waiting.add(new Response(message, requestId)); loading.put(id, waiting);
        long before = revision;
        var own = context.groups().listPlayerGroups(id);
        var found = context.groups().searchGroups(id, "", 256);
        own.thenCombine(found, (mine, publicGroups) -> {
            var unique = new LinkedHashMap<Long, GroupRepository.GroupInfo>();
            for (var group : mine) if (unique.size() < 512) unique.put(group.id(), group);
            for (var group : publicGroups) if (unique.size() < 512) unique.put(group.id(), group);
            return List.copyOf(unique.values());
        }).orTimeout(5, TimeUnit.SECONDS).whenComplete((groups, error) -> context.execute(() -> {
            if (loading.get(id) != waiting) return;
            loading.remove(id);
            if (closed || context.player(id, session) == null) return;
            if (before != revision) { retryAfter.remove(id); for (var response : waiting) load(id, session, response.message(), response.requestId()); return; }
            if (error != null) { for (var response : waiting) publish(id, session, "FAILED", response.requestId()); return; }
            catalogs.put(id, groups);
            for (var response : waiting) publish(id, session, response.message(), response.requestId());
        }));
    }

    void groupChanged(long id, GroupRepository.GroupDetails group) {
        if (closed || id <= 0) return;
        revision++;
        if (group == null) changed.remove(id); else changed.put(id, group);
        while (changed.size() > 512) changed.remove(changed.keySet().iterator().next());
        for (var entry : catalogs.entrySet()) {
            var copy = new ArrayList<>(entry.getValue()); copy.removeIf(g -> g.id() == id);
            if (group != null && group.voiceEnabled() && copy.size() < 512) copy.add(new GroupRepository.GroupInfo(group.id(), group.name(),
                    group.ownerUuid(), group.ownerName(), group.hasPassword(), group.members().size(),
                    group.members().stream().anyMatch(m -> m.playerUuid().equals(entry.getKey())), group.chatColor(), group.voiceMode()));
            entry.setValue(List.copyOf(copy));
        }
        for (var entry : online.entrySet()) publish(entry.getKey(), entry.getValue(), "", "");
    }

    private void publish(UUID id, UUID session, String message, String requestId) {
        Player player = context.player(id, session); if (player == null) return;
        boolean allowed = context.allowed(player, "dmmessenger.groups.use");
        var active = allowed ? context.activeGroup(id, session) : null;
        UUID scope = active == null ? null : context.audioScope(active.id());
        UUID joined = scope == null ? null : VoiceGroupIds.fromDmId(active.groupId());
        var voices = context.nativeGroups();
        var result = new LinkedHashMap<UUID, VoiceGroupControl.Group>();
        if (allowed) for (var entry : catalogs.getOrDefault(id, List.of())) {
            var detail = changed.get(entry.id());
            if (detail != null && !detail.voiceEnabled()) continue;
            var voice = voices.get(entry.id());
            result.put(VoiceGroupIds.fromDmId(entry.id()), voice != null ? voice : new VoiceGroupControl.Group(VoiceGroupIds.fromDmId(entry.id()),
                    GroupNames.plainName(detail == null ? entry.name() : detail.name()), detail == null ? entry.hasPassword() : detail.hasPassword(),
                    detail == null ? entry.ownerUuid() : detail.ownerUuid(), detail == null ? entry.ownerName() : detail.ownerName(), List.of(),
                    detail == null ? entry.voiceMode() : detail.voiceMode()));
        }
        if (active != null && voices.containsKey(active.groupId())) result.put(joined, voices.get(active.groupId()));
        var snapshot = new VoiceGroupControl.Snapshot(List.copyOf(result.values()), joined, scope, allowed ? message : "FORBIDDEN", requestId);
        if (!message.isEmpty() || !requestId.isEmpty() || !snapshot.equals(sent.get(id))) send(id, session, snapshot);
    }
    private void send(UUID id, UUID session, VoiceGroupControl.Snapshot snapshot) {
        context.publish(id, session, snapshot); sent.put(id, snapshot);
        Player player = context.player(id, session);
        if (player != null && snapshot.requestId().equals("command:list")) {
            context.notice(player, "[DM] Голосовые группы (вход: /groups join <ID> [пароль]):");
            for (var group : snapshot.groups()) context.notice(player, "[DM] #" + VoiceGroupIds.toDmId(group.id()) + " " + group.name()
                    + (group.passwordProtected() ? " [пароль]" : ""));
        } else if (player != null && snapshot.requestId().equals("command:info")) {
            var group = snapshot.groups().stream().filter(g -> g.id().equals(snapshot.joinedGroup())).findFirst().orElse(null);
            context.notice(player, group == null ? "[DM] Вы не в голосовой группе." : "[DM] " + group.name() + ": "
                    + String.join(", ", group.members().stream().map(VoiceGroupControl.Member::name).toList()));
        } else if (player != null && snapshot.requestId().equals("command:action") && !snapshot.message().isEmpty())
            context.notice(player, "[DM] " + snapshot.message());
    }
    @Override public void close() { closed = true; catalogs.clear(); loading.clear(); busy.clear(); sent.clear(); online.clear(); changed.clear(); }
}
