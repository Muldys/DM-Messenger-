package dmmessenger.paper;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.ReportInput;
import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Native commands remain available to clients without the companion mod. */
public final class ReportActions {
    private static final String OWN = "dmmessenger.report.view.own", ALL = "dmmessenger.report.view.all";
    private static final String STATUS = "dmmessenger.report.status", TELEPORT = "dmmessenger.report.teleport";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(ZoneId.systemDefault());

    public interface Context extends PaperAccess {
        ConfigSnapshot config();
        ModerationRepository moderation();
        RequestGuard guard();
        boolean allowed(Player player, String permission);
        void execute(Runnable task);
        void notice(Player player, String text);
        void notifyReports(String text);
        void openReports(Player player, boolean ownOnly);
        CompletableFuture<KnownPlayer> reportTarget(String exactName);
    }

    private final Context context;
    public ReportActions(Context context) { this.context = context; }

    public boolean command(Player player, String command, String[] args) {
        if (!context.current(player)) return true;
        switch (command.toLowerCase(Locale.ROOT)) {
            case "report" -> create(player, args);
            case "myreports" -> { if (permitted(player, OWN)) context.openReports(player, true); }
            case "reports" -> {
                if (args.length == 0) {
                    if (context.allowed(player, ALL) || permitted(player, OWN)) context.openReports(player, false);
                }
                else if ("list".equalsIgnoreCase(args[0]) && args.length == 1) list(player, false);
                else if ("status".equalsIgnoreCase(args[0]) && args.length == 3) status(player, args[1], args[2]);
                else if (("teleport".equalsIgnoreCase(args[0]) || "tp".equalsIgnoreCase(args[0])) && args.length == 2)
                    teleport(player, args[1]);
                else usage(player);
            }
            default -> { return false; }
        }
        return true;
    }

    private void create(Player player, String[] args) {
        if (!permitted(player, "dmmessenger.report.create")) return;
        ReportInput input = ReportInput.split(String.join(" ", args));
        if (!InputRules.text(input.original(), context.config().security().limits().maxTextLength() + 17, false)) {
            context.notice(player, "§6[DM] /report [ник нарушителя] <текст обращения>");
            return;
        }
        if (!budget(player, RequestGuard.Action.GROUP_WRITE)) return;
        long session = context.session(player);
        Location position = player.getLocation();
        String world = player.getWorld().getKey().toString();
        var target = input.mayBePlayerName() ? context.reportTarget(input.firstToken())
                : CompletableFuture.<KnownPlayer>completedFuture(null);
        target.whenComplete((known, lookupError) -> context.execute(() -> {
            if (!context.current(player, session) || !context.allowed(player, "dmmessenger.report.create")) return;
            if (lookupError != null) { failure(player); return; }
            var parsed = input.resolve(known == null ? null : known.uuid(), known == null ? null : known.name());
            if (!InputRules.text(parsed.body(), context.config().security().limits().maxTextLength(), false)) {
                context.notice(player, "§6[DM] /report [ник нарушителя] <текст обращения>"); return;
            }
            context.moderation().createReport(player.getUniqueId(), player.getName(), parsed.body(),
                world, position.getX(), position.getY(), position.getZ(), parsed.targetUuid(), parsed.targetName())
                .whenComplete((id, error) -> context.execute(() -> {
                    if (error == null && id != null) context.notifyReports(context.config().message("report.admin_notification"));
                    if (!context.current(player, session)) return;
                    context.notice(player, error == null && id != null ? "§6[DM] §fРепорт #" + id + " создан (статус: Открыт)."
                            : "§c[DM] Не удалось сохранить репорт.");
                }));
        }));
    }

    private void list(Player player, boolean ownOnly) {
        boolean all = !ownOnly && context.allowed(player, ALL);
        if (!all && !permitted(player, OWN)) return;
        if (!budget(player, RequestGuard.Action.READ)) return;
        long session = context.session(player);
        UUID filter = all ? null : player.getUniqueId();
        context.moderation().listReports(filter, 20).whenComplete((reports, error) -> context.execute(() -> {
            if (!context.current(player, session) || !context.allowed(player, all ? ALL : OWN)) return;
            if (error != null) { failure(player); return; }
            if (reports.isEmpty()) { context.notice(player, "§7[DM] Репортов пока нет."); return; }
            context.notice(player, "§6[DM] " + (all ? "Репорты" : "Ваши репорты") + " (последние " + reports.size() + "):");
            for (var report : reports) context.notice(player, "§e#" + report.id() + " §7[" + title(report.status()) + "] "
                    + DATE.format(Instant.ofEpochMilli(report.createdAt())) + " §f" + report.authorName() + ": " + preview(report.body()));
        }));
    }

    private void status(Player player, String rawId, String rawStatus) {
        changeStatus(player, rawId, rawStatus, null, () -> true, () -> { }, true);
    }

    void changeStatus(Player player, String rawId, String rawStatus, String expectedStatus,
                      BooleanSupplier active, Runnable onSuccess) {
        changeStatus(player, rawId, rawStatus, expectedStatus, active, onSuccess, false);
    }

    private void changeStatus(Player player, String rawId, String rawStatus, String expectedStatus,
                              BooleanSupplier active, Runnable onSuccess, boolean feedback) {
        if (!permitted(player, STATUS)) return;
        Long id = reportId(player, rawId);
        String status = rawStatus.toUpperCase(Locale.ROOT);
        if (id == null) return;
        if (!status.equals("OPEN") && !status.equals("IN_PROGRESS") && !status.equals("RESOLVED")) { usage(player); return; }
        if (!budget(player, RequestGuard.Action.GROUP_WRITE)) return;
        long session = context.session(player);
        context.moderation().getReport(id).whenComplete((report, error) -> context.execute(() -> {
            if (!context.current(player, session) || !active.getAsBoolean() || !context.allowed(player, STATUS)) return;
            if (error != null) { failure(player); return; }
            if (!visible(player, report)) { unavailable(player); return; }
            // Recheck the permission after the asynchronous lookup, immediately before mutation.
            context.moderation().updateReportStatus(id, player.getUniqueId(), player.getName(), status, expectedStatus)
                    .whenComplete((updated, failure) -> context.execute(() -> {
                        if (!context.current(player, session) || !context.allowed(player, STATUS)) return;
                        if (failure != null || !Boolean.TRUE.equals(updated))
                            context.notice(player, "§c[DM] Не удалось изменить статус репорта. Обновите список.");
                        else if (feedback) context.notice(player, "§6[DM] Репорт #" + id + ": " + title(status) + ".");
                        if (failure == null && Boolean.TRUE.equals(updated) && active.getAsBoolean()) onSuccess.run();
                    }));
        }));
    }

    private void teleport(Player player, String rawId) {
        teleport(player, rawId, false, () -> true, () -> { }, true);
    }

    void teleport(Player player, String rawId, boolean author, BooleanSupplier active, Runnable beforeTeleport) {
        teleport(player, rawId, author, active, beforeTeleport, false);
    }

    private void teleport(Player player, String rawId, boolean author, BooleanSupplier active,
                          Runnable beforeTeleport, boolean feedback) {
        if (!permitted(player, TELEPORT)) return;
        Long id = reportId(player, rawId);
        if (id == null || !budget(player, RequestGuard.Action.READ)) return;
        long session = context.session(player);
        context.moderation().getReport(id).whenComplete((report, error) -> context.execute(() -> {
            if (!context.current(player, session) || !active.getAsBoolean() || !context.allowed(player, TELEPORT)) return;
            if (error != null) { failure(player); return; }
            if (!visible(player, report)) { unavailable(player); return; }
            Location target;
            String targetUuid = author ? report.authorUuid() : report.targetUuid();
            if (targetUuid != null) {
                UUID uuid;
                try { uuid = UUID.fromString(targetUuid); }
                catch (IllegalArgumentException invalid) { unavailable(player); return; }
                Player destination = player.getServer().getPlayer(uuid);
                if (context.current(destination)) target = destination.getLocation();
                else {
                    target = offlineLocation(player, uuid);
                    if (target == null || target.getWorld() == null) {
                        context.notice(player, "§c[DM] Последнее место пребывания игрока недоступно."); return;
                    }
                }
            } else {
                World world = reportWorld(player, report.dimensionId());
                if (world == null || !Double.isFinite(report.x()) || !Double.isFinite(report.y()) || !Double.isFinite(report.z())) {
                    context.notice(player, "§c[DM] Мир или координаты репорта недоступны."); return;
                }
                target = new Location(world, report.x(), report.y(), report.z(), player.getYaw(), player.getPitch());
            }
            if (!Double.isFinite(target.getX()) || !Double.isFinite(target.getY()) || !Double.isFinite(target.getZ())
                    || !Float.isFinite(target.getYaw()) || !Float.isFinite(target.getPitch())) {
                context.notice(player, "§c[DM] Координаты игрока недоступны."); return;
            }
            beforeTeleport.run();
            boolean moved = player.teleport(target, PlayerTeleportEvent.TeleportCause.COMMAND);
            if (context.current(player) && (!moved || feedback)) context.notice(player,
                    moved ? "§6[DM] Телепортация к репорту #" + id + "." : "§c[DM] Телепортация отменена.");
        }));
    }

    private static Location offlineLocation(Player player, UUID uuid) {
        // 1.20.1 has no OfflinePlayer#getLocation. Read only the saved NBT position.
        for (World storageWorld : player.getServer().getWorlds()) {
            var file = storageWorld.getWorldFolder().toPath().resolve("playerdata").resolve(uuid + ".dat");
            var saved = SavedPlayerPosition.read(file);
            if (saved == null) continue;
            World world = saved.worldId() == null ? reportWorld(player, saved.dimension())
                    : player.getServer().getWorld(saved.worldId());
            if (world != null) return new Location(world, saved.x(), saved.y(), saved.z(), saved.yaw(), saved.pitch());
        }
        return null;
    }

    private static World reportWorld(Player player, String dimension) {
        NamespacedKey key = dimension == null ? null : NamespacedKey.fromString(dimension);
        if (key == null) return null;
        World exact = player.getServer().getWorld(key);
        if (exact != null) return exact;
        // Shared Fabric databases store vanilla dimension IDs; resolve Paper's default worlds too.
        World.Environment environment = switch (dimension) {
            case "minecraft:overworld" -> World.Environment.NORMAL;
            case "minecraft:the_nether" -> World.Environment.NETHER;
            case "minecraft:the_end" -> World.Environment.THE_END;
            default -> null;
        };
        return environment == null ? null : player.getServer().getWorlds().stream()
                .filter(world -> world.getEnvironment() == environment).findFirst().orElse(null);
    }

    private boolean visible(Player player, ModerationRepository.ReportSummary report) {
        return report != null && (context.allowed(player, ALL) || (context.allowed(player, OWN)
                && player.getUniqueId().toString().equals(report.authorUuid())));
    }
    private boolean permitted(Player player, String permission) {
        if (!context.current(player)) return false;
        if (context.allowed(player, permission)) return true;
        context.notice(player, context.config().message("command.no_permission"));
        return false;
    }
    private boolean budget(Player player, RequestGuard.Action action) {
        if (context.guard().allow(player.getUniqueId(), action)) return true;
        if (context.guard().shouldNotify(player.getUniqueId())) context.notice(player, "§c[DM] Слишком много запросов. Попробуйте позже.");
        return false;
    }
    private Long reportId(Player player, String raw) {
        try { long id = Long.parseLong(raw); if (id > 0) return id; }
        catch (NumberFormatException ignored) { }
        context.notice(player, "§c[DM] Укажите положительный ID репорта.");
        return null;
    }
    private static String title(String status) {
        return switch (status) { case "IN_PROGRESS" -> "В работе"; case "RESOLVED" -> "Решён"; default -> "Открыт"; };
    }
    private static String preview(String text) { return text.length() <= 160 ? text : text.substring(0, 157) + "..."; }
    private void unavailable(Player player) { context.notice(player, "§c[DM] Репорт недоступен."); }
    private void failure(Player player) { context.notice(player, "§c[DM] Ошибка чтения репортов."); }
    private void usage(Player player) {
        context.notice(player, "§6[DM] /reports list; /reports status <id> <OPEN|IN_PROGRESS|RESOLVED>; /reports teleport <id>");
    }
}
