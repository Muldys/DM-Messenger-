package dmmessenger.paper;

import dmmessenger.moderation.ModerationRepository.ReportSummary;
import dmmessenger.security.RequestGuard;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Vanilla chest navigation. Every asynchronous result belongs to one player and one open view. */
final class PaperReportsMenu implements Listener, AutoCloseable {
    private static final String OWN = "dmmessenger.report.view.own", ALL = "dmmessenger.report.view.all";
    static final int PAGE_SIZE = 45;

    interface View {
        Inventory top(Player player);
        boolean owns(Inventory inventory);
        Inventory create(Player player, Page page, boolean manage, boolean teleport);
        void open(Player player, Inventory inventory);
        void close(Player player);
        void defer(Runnable action);
        void sound(Player player);
    }

    record Page(String status, boolean newestFirst, int number, int totalPages, int count,
                long open, long inProgress, long resolved, List<ReportSummary> reports) {
        static Page select(List<ReportSummary> all, String status, boolean newestFirst, int requestedPage) {
            Comparator<ReportSummary> order = Comparator.comparingLong(ReportSummary::id);
            if (newestFirst) order = order.reversed();
            List<ReportSummary> filtered = all.stream().filter(r -> status.equals(r.status())).sorted(order).toList();
            int total = Math.max(1, (filtered.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            int number = Math.max(0, Math.min(requestedPage, total - 1));
            int start = number * PAGE_SIZE;
            return new Page(status, newestFirst, number, total, filtered.size(),
                    all.stream().filter(r -> "OPEN".equals(r.status())).count(),
                    all.stream().filter(r -> "IN_PROGRESS".equals(r.status())).count(),
                    all.stream().filter(r -> "RESOLVED".equals(r.status())).count(),
                    List.copyOf(filtered.subList(start, Math.min(start + PAGE_SIZE, filtered.size()))));
        }
    }

    private static final class Session {
        final Player player;
        final boolean ownOnly;
        final boolean all;
        final long admission;
        Inventory inventory;
        Page page;
        boolean pending;
        long request;
        Session(Player player, boolean ownOnly, boolean all, Inventory inventory, long admission) {
            this.player = player; this.ownOnly = ownOnly; this.all = all; this.inventory = inventory;
            this.admission = admission;
        }
    }

    private final ReportActions.Context context;
    private final ReportActions actions;
    private final View view;
    private final Map<UUID, Session> sessions = new HashMap<>();

    PaperReportsMenu(ReportActions.Context context, ReportActions actions, View view) {
        this.context = context; this.actions = actions; this.view = view;
    }

    void open(Player player, boolean ownOnly) {
        if (!context.current(player)) return;
        boolean all = !ownOnly && context.allowed(player, ALL);
        if (!all && !context.allowed(player, OWN)) {
            context.notice(player, context.config().message("command.no_permission")); return;
        }
        Session session = new Session(player, ownOnly, all, view.top(player), context.session(player));
        sessions.put(player.getUniqueId(), session);
        load(session, "OPEN", true, 0);
    }

    private boolean active(Session session) {
        return sessions.get(session.player.getUniqueId()) == session && context.current(session.player, session.admission)
                && view.top(session.player) == session.inventory
                && context.allowed(session.player, session.all ? ALL : OWN);
    }

    private void load(Session session, String status, boolean newestFirst, int page) {
        if (!active(session)) return;
        if (!context.guard().allow(session.player.getUniqueId(), RequestGuard.Action.READ)) {
            if (context.guard().shouldNotify(session.player.getUniqueId()))
                context.notice(session.player, "§c[DM] Слишком много запросов. Попробуйте позже.");
            return;
        }
        long request = ++session.request;
        session.pending = true;
        context.moderation().listReports(session.all ? null : session.player.getUniqueId(), 250)
                .whenComplete((reports, error) -> context.execute(() -> {
                    if (!active(session) || session.request != request) return;
                    session.pending = false;
                    if (error != null) { context.notice(session.player, "§c[DM] Ошибка чтения репортов."); return; }
                    // Filter again at the UI boundary: own-only pages never expose another author.
                    List<ReportSummary> visible = session.all ? reports : reports.stream()
                            .filter(r -> session.player.getUniqueId().toString().equals(r.authorUuid())).toList();
                    session.page = Page.select(visible, status, newestFirst, page);
                    Inventory inventory = view.create(session.player, session.page,
                            !session.ownOnly && context.allowed(session.player, "dmmessenger.report.status"),
                            !session.ownOnly && context.allowed(session.player, "dmmessenger.report.teleport"));
                    // Set this before opening: the old inventory's close event must not cancel the new view.
                    session.inventory = inventory;
                    view.open(session.player, inventory);
                }));
    }

    private Session session(Player player, Inventory inventory) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && session.player == player && session.page != null
                && session.inventory == inventory ? session : null;
    }

    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory top = event.getView().getTopInventory();
        if (!view.owns(top)) return;
        // Includes bottom inventory, hotbar swaps, shift-click, double-click and outside drops.
        event.setCancelled(true);
        click(player, top, event.getRawSlot(), event.getClick());
    }

    void click(Player player, Inventory top, int slot, ClickType click) {
        Session session = session(player, top);
        if (session == null || !active(session) || session.pending || slot < 0 || slot >= 54
                || (click != ClickType.LEFT && click != ClickType.RIGHT && click != ClickType.SHIFT_RIGHT)) return;
        session.pending = true;
        // Bukkit forbids opening/closing views inside InventoryClickEvent itself.
        view.defer(() -> {
            if (!active(session)) return;
            session.pending = false;
            Page page = session.page;
            if (slot < page.reports().size()) {
                if (session.ownOnly) return;
                ReportSummary report = page.reports().get(slot);
                if (click == ClickType.LEFT) actions.changeStatus(player, Long.toString(report.id()),
                        nextStatus(report.status()), report.status(), () -> active(session), () -> {
                            view.sound(player);
                            load(session, page.status(), page.newestFirst(), page.number());
                        });
                else actions.teleport(player, Long.toString(report.id()), click == ClickType.SHIFT_RIGHT,
                        () -> active(session), () -> view.close(player));
                return;
            }
            if (click == ClickType.SHIFT_RIGHT) return;
            switch (slot) {
                case 45 -> { if (page.number() > 0) load(session, page.status(), page.newestFirst(), page.number() - 1); }
                case 47 -> load(session, "OPEN", page.newestFirst(), 0);
                case 48 -> load(session, "IN_PROGRESS", page.newestFirst(), 0);
                case 49 -> load(session, page.status(), page.newestFirst(), page.number());
                case 50 -> load(session, "RESOLVED", page.newestFirst(), 0);
                case 51 -> load(session, page.status(), !page.newestFirst(), 0);
                case 53 -> { if (page.number() + 1 < page.totalPages()) load(session, page.status(), page.newestFirst(), page.number() + 1); }
                default -> { return; }
            }
            view.sound(player);
        });
    }

    @EventHandler public void drag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && view.owns(event.getView().getTopInventory())) event.setCancelled(true);
    }

    @EventHandler public void closed(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.player == player && session.inventory == event.getInventory())
            sessions.remove(player.getUniqueId(), session);
    }

    void quit(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.player == player) sessions.remove(player.getUniqueId(), session);
    }

    void revoke(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.player != player) return;
        sessions.remove(player.getUniqueId(), session);
        if (session.page != null && view.top(player) == session.inventory) view.close(player);
    }

    @Override public void close() {
        var open = List.copyOf(sessions.values());
        sessions.clear();
        for (Session session : open) if (session.page != null && context.current(session.player)
                && view.top(session.player) == session.inventory) view.close(session.player);
    }

    static String nextStatus(String current) {
        return switch (current) { case "OPEN" -> "IN_PROGRESS"; case "IN_PROGRESS" -> "RESOLVED"; default -> "OPEN"; };
    }
}
