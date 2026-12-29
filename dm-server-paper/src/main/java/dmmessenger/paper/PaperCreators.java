package dmmessenger.paper;

import dmmessenger.creators.CreatorException;
import dmmessenger.creators.CreatorLinkRequest;
import dmmessenger.creators.CreatorPlatform;
import dmmessenger.creators.CreatorProfile;
import dmmessenger.creators.CreatorService;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Server-side commands for approved channel links and player-owned prefix overrides. */
final class PaperCreators {
    interface Context extends PaperAccess {
        CreatorService creatorService();
        boolean allowed(CommandSender source, String permission);
        RequestGuard guard();
        Collection<? extends Player> players();
        void execute(Runnable action);
        void notice(CommandSender source, String message);
        void notifyAdmin(Player admin, Component message);
        void creatorChanged(CreatorProfile profile);
        void failure(String description, Throwable error);
    }

    private final Context context;
    PaperCreators(Context context) { this.context = context; }

    void prefix(Player player, String raw) {
        if (!context.current(player) || !permitted(player, "dmmessenger.customprefix")) return;
        if (!InputRules.text(raw, InputRules.MAX_TEXT, false)) { usage(player, "/customprefix <префикс|reset>"); return; }
        String text = raw.strip();
        String value = text.equalsIgnoreCase("reset") || text.equalsIgnoreCase("off") ? null : text;
        String missing = FormattingPermissions.missing(value, FormattingPermissions.Scope.PREFIX,
                node -> context.allowed(player, node));
        if (missing != null) { context.notice(player, "[DM] Недостаточно прав: " + missing); return; }
        if (!budget(player, RequestGuard.Action.GROUP_WRITE)) return;
        long session = context.session(player);
        complete(player, session, context.creatorService().setPrefix(player.getUniqueId(), player.getName(), value),
                profile -> {
                    context.creatorChanged(profile);
                    if (context.current(player, session)) context.notice(player,
                            value == null ? "[DM] Префикс LuckPerms восстановлен." : "[DM] Префикс обновлён.");
                });
    }

    void command(CommandSender source, CreatorPlatform platform, String[] args) {
        if (source instanceof Player player && !context.current(player)) return;
        String root = platform.name().toLowerCase(Locale.ROOT);
        if (args.length == 0) { usage(source, "/" + root + " url <ссылка>|on|off|confirm <игрок>|requests"); return; }
        String action = args[0].toLowerCase(Locale.ROOT);
        String permission = permission(platform, action);
        if (permission == null) { usage(source, "/" + root + " url <ссылка>|on|off|confirm <игрок>|requests"); return; }
        if (!permitted(source, permission)) return;
        if (action.equals("requests")) {
            if (args.length != 1) { usage(source, "/" + root + " requests"); return; }
            pending(source, platform);
            return;
        }
        if (action.equals("confirm")) {
            if (args.length != 2 || !validName(args[1])) { usage(source, "/" + root + " confirm <игрок>"); return; }
            if (!budget(source, RequestGuard.Action.GROUP_WRITE)) return;
            long session = session(source);
            complete(source, session, context.creatorService().confirmLink(platform, args[1]), profile -> {
                context.creatorChanged(profile);
                if (active(source, session)) context.notice(source, "[DM] Привязка " + label(platform)
                        + " для " + profile.playerName() + " одобрена.");
                for (Player player : context.players()) if (context.current(player)
                        && player.getUniqueId().equals(profile.playerUuid()))
                    context.notice(player, "[DM] Привязка " + label(platform) + " одобрена.");
            });
            return;
        }
        if (!(source instanceof Player player)) { context.notice(source, "[DM] Команда доступна только игроку."); return; }
        if (action.equals("url")) {
            if (args.length < 2) { usage(source, "/" + root + " url <ссылка>"); return; }
            String url = unquote(String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
            if (!InputRules.text(url, 2048, false)) { context.notice(source, "[DM] Некорректная ссылка на канал."); return; }
            if (!budget(player, RequestGuard.Action.GROUP_WRITE)) return;
            long session = context.session(player);
            complete(source, session, context.creatorService().requestLink(player.getUniqueId(), player.getName(), platform, url), request -> {
                if (context.current(player, session)) context.notice(player,
                        "[DM] Заявка на привязку " + label(platform) + " отправлена. Предыдущая заявка этого сервиса заменена.");
                notifyRequest(request);
            });
            return;
        }
        if (args.length != 1) { usage(source, "/" + root + " " + action); return; }
        if (!budget(player, RequestGuard.Action.GROUP_WRITE)) return;
        long session = context.session(player);
        boolean enabled = action.equals("on");
        complete(player, session, context.creatorService().setLive(player.getUniqueId(), player.getName(), platform, enabled), profile -> {
            context.creatorChanged(profile);
            if (context.current(player, session)) context.notice(player,
                    "[DM] LIVE " + label(platform) + ": " + (enabled ? "включено." : "выключено."));
        });
    }

    void notifyPending(Player player) {
        long session = context.session(player);
        for (CreatorPlatform platform : CreatorPlatform.values()) {
            String permission = permission(platform, "confirm");
            if (!context.allowed(player, permission)) continue;
            context.creatorService().pending(platform).whenComplete((requests, error) -> context.execute(() -> {
                if (!context.current(player, session) || !context.allowed(player, permission)) return;
                if (error != null) { context.failure("Cannot load pending creator links", error); return; }
                for (CreatorLinkRequest request : requests.stream().limit(20).toList()) context.notifyAdmin(player, requestNotice(request));
                if (requests.size() > 20) context.notice(player, "[DM] Ещё заявки: /" + platform.name().toLowerCase(Locale.ROOT) + " requests");
            }));
        }
    }

    List<String> suggestions(CommandSender source, CreatorPlatform platform, String[] args) {
        if (source instanceof Player player && !context.current(player)) return List.of();
        if (args.length == 1) {
            var result = new ArrayList<String>();
            for (String action : List.of("url", "on", "off", "confirm", "requests"))
                if (context.allowed(source, permission(platform, action)) && (source instanceof Player || action.equals("confirm") || action.equals("requests")))
                    result.add(action);
            return List.copyOf(result);
        }
        return List.of();
    }

    private void pending(CommandSender source, CreatorPlatform platform) {
        if (!budget(source, RequestGuard.Action.READ)) return;
        long session = session(source);
        complete(source, session, context.creatorService().pending(platform), requests -> {
            if (!active(source, session) || !context.allowed(source, permission(platform, "confirm"))) return;
            if (requests.isEmpty()) context.notice(source, "[DM] Ожидающих заявок " + label(platform) + " нет.");
            for (CreatorLinkRequest request : requests.stream().limit(50).toList()) {
                if (source instanceof Player admin) context.notifyAdmin(admin, requestNotice(request));
                else context.notice(source, "[DM] " + request.playerName() + ": " + request.url()
                        + " — /" + platform.name().toLowerCase(Locale.ROOT) + " confirm " + request.playerName());
            }
            if (requests.size() > 50) context.notice(source, "[DM] Показаны первые 50 заявок из " + requests.size() + ".");
        });
    }

    private void notifyRequest(CreatorLinkRequest request) {
        String permission = permission(request.platform(), "confirm");
        for (Player admin : context.players()) if (context.current(admin) && context.allowed(admin, permission))
            context.notifyAdmin(admin, requestNotice(request));
    }

    static Component requestNotice(CreatorLinkRequest request) {
        String root = request.platform().name().toLowerCase(Locale.ROOT);
        return Component.text("[DM] ", NamedTextColor.GOLD)
                .append(Component.text(request.playerName() + " просит привязать " + label(request.platform()) + ": ", NamedTextColor.WHITE))
                .append(Component.text(request.url(), NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(request.url())))
                .append(Component.text(" [Одобрить последнюю заявку]", NamedTextColor.GREEN)
                        .clickEvent(ClickEvent.suggestCommand("/" + root + " confirm " + request.playerName())));
    }

    static String permission(CreatorPlatform platform, String action) {
        String suffix = switch (action) {
            case "url" -> "link";
            case "on", "off" -> "live";
            case "confirm", "requests" -> "confirm";
            default -> null;
        };
        return suffix == null ? null : "dmmessenger." + platform.name().toLowerCase(Locale.ROOT) + "." + suffix;
    }

    private <T> void complete(CommandSender source, long session, CompletableFuture<T> future, java.util.function.Consumer<T> success) {
        future.whenComplete((value, error) -> context.execute(() -> {
            if (error != null) {
                if (active(source, session)) context.notice(source, errorMessage(error));
                if (!(unwrap(error) instanceof CreatorException)) context.failure("Cannot update creator profile", error);
            } else success.accept(value);
        }));
    }

    private static Throwable unwrap(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error;
    }

    static String errorMessage(Throwable error) {
        Throwable cause = unwrap(error);
        if (!(cause instanceof CreatorException creator)) return "[DM] Не удалось сохранить изменения. Попробуйте позже.";
        return switch (creator.code()) {
            case INVALID_URL -> "[DM] Нужна корректная HTTPS-ссылка на канал соответствующего сервиса.";
            case INVALID_PREFIX -> "[DM] Префикс должен содержать от 1 до 32 видимых символов.";
            case INVALID_PLAYER -> "[DM] Некорректное имя игрока.";
            case NO_PENDING_REQUEST -> "[DM] У этого игрока нет ожидающей заявки на данный сервис.";
            case AMBIGUOUS_REQUEST -> "[DM] Имя заявки неоднозначно; проверьте список заявок.";
            case NO_APPROVED_CHANNEL -> "[DM] Сначала привяжите канал и дождитесь одобрения администратора.";
        };
    }

    private boolean permitted(CommandSender source, String node) {
        if (context.allowed(source, node)) return true;
        context.notice(source, "[DM] Недостаточно прав: " + node); return false;
    }
    private boolean budget(CommandSender source, RequestGuard.Action action) {
        if (!(source instanceof Player player) || context.guard().allow(player.getUniqueId(), action)) return true;
        if (context.guard().shouldNotify(player.getUniqueId())) context.notice(source, "[DM] Слишком много запросов. Повторите позже.");
        return false;
    }
    private long session(CommandSender source) { return source instanceof Player player ? context.session(player) : 0L; }
    private boolean active(CommandSender source, long session) { return !(source instanceof Player player) || context.current(player, session); }
    private void usage(CommandSender source, String message) { context.notice(source, message); }
    private static boolean validName(String name) { return name != null && name.matches("[A-Za-z0-9_]{1,16}"); }
    private static String label(CreatorPlatform platform) { return platform == CreatorPlatform.YOUTUBE ? "YouTube" : "Twitch"; }
    static String unquote(String input) {
        String value = input.strip();
        if (value.length() >= 2 && ((value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"')
                || (value.charAt(0) == '\'' && value.charAt(value.length() - 1) == '\''))) return value.substring(1, value.length() - 1);
        return value;
    }
}
