package dmmessenger.paper;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.ModerationRepository.ReportSummary;
import dmmessenger.security.RequestGuard;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

class PaperReportsMenuTest {
    @Test void defaultCommandsOpenChestAndExplicitListStillUsesChat() {
        Fixture f = new Fixture();
        f.actions.command(f.player, "reports", new String[0]);
        assertEquals(List.of(false), f.menuRequests);
        f.actions.command(f.player, "myreports", new String[0]);
        assertEquals(List.of(false, true), f.menuRequests);
        f.actions.command(f.player, "reports", new String[]{"list"});
        assertEquals(List.of(false, true), f.menuRequests);
        assertEquals(1, f.loads.size());
    }

    @Test void paginationFiltersCountsAndKeepsStableNewestOrOldestOrder() {
        List<ReportSummary> reports = new ArrayList<>(LongStream.rangeClosed(1, 47)
                .mapToObj(id -> report(id, UUID.randomUUID(), "OPEN")).toList());
        reports.add(report(48, UUID.randomUUID(), "RESOLVED"));
        reports.add(report(49, UUID.randomUUID(), "IN_PROGRESS"));
        var first = PaperReportsMenu.Page.select(reports, "OPEN", true, 0);
        assertEquals(45, first.reports().size());
        assertEquals(47, first.reports().get(0).id());
        assertEquals(3, first.reports().get(first.reports().size() - 1).id());
        assertEquals(2, first.totalPages());
        assertEquals(47, first.open());
        assertEquals(1, first.resolved());
        assertEquals(1, first.inProgress());
        var last = PaperReportsMenu.Page.select(reports, "OPEN", true, 50);
        assertEquals(List.of(2L, 1L), last.reports().stream().map(ReportSummary::id).toList());
        assertEquals(1, PaperReportsMenu.Page.select(reports, "OPEN", false, -1).reports().get(0).id());
        assertEquals(1, PaperReportsMenu.Page.select(List.of(), "RESOLVED", true, 7).totalPages());
    }

    @Test void ownMenuFiltersStorageAndResultsAndNeverOffersStaffActions() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.all", "dmmessenger.report.status", "dmmessenger.report.teleport"));
        f.menu.open(f.player, true);
        assertEquals(f.uuid, f.filters.get(0));
        f.complete(List.of(report(1, f.uuid, "OPEN"), report(2, UUID.randomUUID(), "OPEN")));
        assertEquals(List.of(1L), f.page.reports().stream().map(ReportSummary::id).toList());
        assertFalse(f.manage); assertFalse(f.teleport);
        f.menu.click(f.player, f.top, 0, ClickType.LEFT); f.tick();
        assertTrue(f.lookups.isEmpty());
    }

    @Test void viewAllUsesUnfilteredStorageAndStaffFlagsFollowActualPermissions() {
        Fixture f = new Fixture();
        f.permissions.addAll(Set.of("dmmessenger.report.view.all", "dmmessenger.report.teleport"));
        f.menu.open(f.player, false);
        assertNull(f.filters.get(0));
        f.complete(List.of(report(1, UUID.randomUUID(), "OPEN")));
        assertEquals(1, f.page.reports().size());
        assertFalse(f.manage); assertTrue(f.teleport);
    }

    @Test void deniedOpenNeverReadsDatabaseAndRevokedPermissionBlocksPendingResult() {
        Fixture f = new Fixture();
        f.permissions.clear(); f.menu.open(f.player, false);
        assertTrue(f.loads.isEmpty());
        f.permissions.add("dmmessenger.report.view.own");
        f.menu.open(f.player, false);
        f.permissions.clear(); f.complete(List.of(report(1, f.uuid, "OPEN")));
        assertEquals(0, f.opens);
    }

    @Test void aNewAuthenticationEpochCannotReopenAnOldReportLookup() {
        Fixture f = new Fixture();
        f.menu.open(f.player, true);
        f.epoch++;
        f.complete(List.of(report(1, f.uuid, "OPEN")));
        assertEquals(0, f.opens);
        f.menu.open(f.player, true);
        f.complete(List.of(report(1, f.uuid, "OPEN")));
        assertEquals(1, f.opens);
    }

    @Test void revocationClosesTheVisibleReportChestAndCancelsPendingNavigation() {
        Fixture f = new Fixture();
        f.menu.open(f.player, true);
        f.complete(List.of(report(1, f.uuid, "OPEN")));
        Inventory old = f.top;
        f.menu.click(f.player, old, 49, ClickType.LEFT);
        f.epoch++;
        f.menu.revoke(f.player);
        assertNotSame(old, f.top);
        f.tick();
        assertEquals(1, f.loads.size());
    }

    @Test void closedOrReplacedViewAndDisconnectedSessionDoNotReopenAfterLookup() {
        Fixture f = new Fixture();
        f.menu.open(f.player, false);
        f.menu.closed(new InventoryCloseEvent(f.inventoryView(f.top)));
        f.complete(List.of());
        assertEquals(0, f.opens);
        f.menu.open(f.player, false);
        f.top = inventory();
        f.complete(List.of());
        assertEquals(0, f.opens);
        f.menu.open(f.player, false);
        f.online = false; f.complete(List.of());
        assertEquals(0, f.opens);
    }

    @Test void latestOpenWinsAndOldCloseDoesNotInvalidateReplacement() {
        Fixture f = new Fixture();
        f.menu.open(f.player, false);
        f.menu.open(f.player, true);
        f.loads.get(0).complete(List.of(report(1, f.uuid, "OPEN"))); f.drain();
        assertEquals(0, f.opens);
        f.complete(List.of(report(2, f.uuid, "OPEN")));
        assertEquals(1, f.opens);
        f.menu.click(f.player, f.top, 51, ClickType.LEFT); f.tick();
        f.complete(List.of(report(2, f.uuid, "OPEN")));
        assertEquals(2, f.opens);
        assertFalse(f.page.newestFirst());
    }

    @Test void controlsDeferUntilNextTickAndPreserveFilterWhenSorting() {
        Fixture f = new Fixture();
        f.menu.open(f.player, false); f.complete(List.of(report(1, f.uuid, "OPEN")));
        f.menu.click(f.player, f.top, 48, ClickType.LEFT);
        assertEquals(1, f.loads.size());
        f.tick(); assertEquals(2, f.loads.size());
        f.complete(List.of(report(2, f.uuid, "IN_PROGRESS")));
        assertEquals("IN_PROGRESS", f.page.status());
        f.menu.click(f.player, f.top, 51, ClickType.LEFT); f.tick();
        f.complete(List.of(report(2, f.uuid, "IN_PROGRESS")));
        assertEquals("IN_PROGRESS", f.page.status()); assertFalse(f.page.newestFirst());
    }

    @Test void statusLookupRechecksOpenViewAndPermissionBeforeWriting() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.report.status");
        f.menu.open(f.player, false); f.complete(List.of(report(1, f.uuid, "OPEN")));
        f.menu.click(f.player, f.top, 0, ClickType.LEFT); f.tick();
        assertEquals(1, f.lookups.size());
        f.menu.closed(new InventoryCloseEvent(f.inventoryView(f.top)));
        f.lookups.get(0).complete(report(1, f.uuid, "OPEN")); f.drain();
        assertTrue(f.statuses.isEmpty());
    }

    @Test void statusCyclesAndRefreshesOnlyAfterSuccessfulWrite() {
        Fixture f = new Fixture();
        f.permissions.add("dmmessenger.report.status");
        f.menu.open(f.player, false); f.complete(List.of(report(1, f.uuid, "OPEN")));
        f.menu.click(f.player, f.top, 0, ClickType.LEFT); f.tick();
        f.lookups.get(0).complete(report(1, f.uuid, "OPEN")); f.drain();
        assertEquals(List.of("IN_PROGRESS"), f.statuses);
        assertEquals(1, f.loads.size());
        f.updated.complete(true); f.drain();
        assertEquals(2, f.loads.size());
        f.complete(List.of(report(1, f.uuid, "IN_PROGRESS")));
        assertTrue(f.page.reports().isEmpty());
        assertEquals("RESOLVED", PaperReportsMenu.nextStatus("IN_PROGRESS"));
        assertEquals("OPEN", PaperReportsMenu.nextStatus("RESOLVED"));
    }

    @Test void allInventoryTransfersAreCancelledIncludingStaleChestAndDrag() {
        Fixture f = new Fixture();
        f.menu.open(f.player, false); f.complete(List.of());
        Inventory old = f.top;
        for (ClickType click : List.of(ClickType.SHIFT_LEFT, ClickType.NUMBER_KEY, ClickType.DOUBLE_CLICK, ClickType.DROP)) {
            var event = new InventoryClickEvent(f.inventoryView(old), InventoryType.SlotType.CONTAINER,
                    60, click, InventoryAction.MOVE_TO_OTHER_INVENTORY);
            f.menu.click(event); assertTrue(event.isCancelled());
        }
        // Drag cancellation needs no live server item registry; the event only retains this cursor stack.
        ItemStack cursor = new ItemStack() { @Override public ItemStack clone() { return this; } };
        var drag = new InventoryDragEvent(f.inventoryView(old), null, cursor, false, Map.of());
        f.menu.drag(drag); assertTrue(drag.isCancelled());
        f.menu.open(f.player, true); // The old menu is protected even while the replacement is still loading.
        var stale = new InventoryClickEvent(f.inventoryView(old), InventoryType.SlotType.CONTAINER,
                0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        f.menu.click(stale); assertTrue(stale.isCancelled());
        assertTrue(f.nextTick.isEmpty());
    }

    @Test void reportTextWrapDoesNotSplitSurrogatePairsOrAllowUnboundedLongLines() {
        String text = "😀".repeat(39) + " hello world";
        List<String> lines = PaperReportsInventory.wrap(text, 38);
        assertEquals(text.replace(" ", ""), String.join("", lines).replace(" ", ""));
        assertTrue(lines.stream().allMatch(line -> line.codePointCount(0, line.length()) <= 38));
    }

    private static ReportSummary report(long id, UUID author, String status) {
        return new ReportSummary(id, author.toString(), "author", "body", status, 0, "minecraft:overworld", 0, 64, 0);
    }
    private static Inventory inventory() {
        return (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(), new Class<?>[]{Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSize" -> 54;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    private static final class Fixture implements ReportActions.Context, PaperReportsMenu.View {
        final UUID uuid = UUID.randomUUID();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> "actor";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final ConfigSnapshot config = new ConfigSnapshot(null, Map.of(), List.of(), Map.of("command.no_permission", "denied"), Map.of(), Map.of());
        final RequestGuard guard = new RequestGuard(config.security());
        final Set<String> permissions = new HashSet<>(Set.of("dmmessenger.report.view.own"));
        final Set<Inventory> owned = new HashSet<>();
        final List<CompletableFuture<List<ReportSummary>>> loads = new ArrayList<>();
        final List<CompletableFuture<ReportSummary>> lookups = new ArrayList<>();
        final List<UUID> filters = new ArrayList<>();
        final List<Boolean> menuRequests = new ArrayList<>();
        final List<String> statuses = new ArrayList<>();
        final List<Runnable> callbacks = new ArrayList<>(), nextTick = new ArrayList<>();
        final CompletableFuture<Boolean> updated = new CompletableFuture<>();
        final ModerationRepository repository = (ModerationRepository) Proxy.newProxyInstance(ModerationRepository.class.getClassLoader(),
                new Class<?>[]{ModerationRepository.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "listReports" -> { filters.add((UUID) args[0]); var future = new CompletableFuture<List<ReportSummary>>(); loads.add(future); yield future; }
                    case "getReport" -> { var future = new CompletableFuture<ReportSummary>(); lookups.add(future); yield future; }
                    case "updateReportStatus" -> { statuses.add((String) args[3]); yield updated; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final ReportActions actions = new ReportActions(this);
        final PaperReportsMenu menu = new PaperReportsMenu(this, actions, this);
        Inventory top = inventory();
        PaperReportsMenu.Page page;
        boolean online = true, manage, teleport;
        int opens;
        long epoch = 1;
        void complete(List<ReportSummary> reports) { loads.get(loads.size() - 1).complete(reports); drain(); }
        void drain() { var pending = List.copyOf(callbacks); callbacks.clear(); pending.forEach(Runnable::run); }
        void tick() { var pending = List.copyOf(nextTick); nextTick.clear(); pending.forEach(Runnable::run); }
        InventoryView inventoryView(Inventory inventory) {
            return new InventoryView() {
                @Override public Player getPlayer() { return player; }
                @Override public Inventory getTopInventory() { return inventory; }
                @Override public Inventory getBottomInventory() { return inventory; }
                @Override public InventoryType getType() { return InventoryType.CHEST; }
                @Override public String getTitle() { return "Reports"; }
                @Override public String getOriginalTitle() { return "Reports"; }
                @Override public void setTitle(String title) { }
            };
        }
        @Override public ConfigSnapshot config() { return config; }
        @Override public ModerationRepository moderation() { return repository; }
        @Override public RequestGuard guard() { return guard; }
        @Override public boolean allowed(Player player, String node) { return permissions.contains(node); }
        @Override public void execute(Runnable action) { callbacks.add(action); }
        @Override public boolean current(Player candidate) { return online && candidate == player; }
        @Override public long session(Player candidate) { return current(candidate) ? epoch : 0L; }
        @Override public void notice(Player player, String text) { }
        @Override public void notifyReports(String text) { fail("unexpected notification"); }
        @Override public void openReports(Player player, boolean ownOnly) { menuRequests.add(ownOnly); }
        @Override public CompletableFuture<dmmessenger.messenger.MessengerRepository.KnownPlayer> reportTarget(String exactName) {
            return CompletableFuture.completedFuture(null);
        }
        @Override public Inventory top(Player player) { return top; }
        @Override public boolean owns(Inventory inventory) { return owned.contains(inventory); }
        @Override public Inventory create(Player player, PaperReportsMenu.Page page, boolean manage, boolean teleport) {
            this.page = page; this.manage = manage; this.teleport = teleport;
            Inventory inventory = inventory(); owned.add(inventory); return inventory;
        }
        @Override public void open(Player player, Inventory inventory) {
            Inventory old = top; top = inventory; opens++;
            menu.closed(new InventoryCloseEvent(inventoryView(old)));
        }
        @Override public void close(Player player) { menu.closed(new InventoryCloseEvent(inventoryView(top))); top = inventory(); }
        @Override public void defer(Runnable action) { nextTick.add(action); }
        @Override public void sound(Player player) { }
    }
}
