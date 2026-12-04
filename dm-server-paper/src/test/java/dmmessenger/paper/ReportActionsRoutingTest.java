package dmmessenger.paper;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.ModerationRepository.ReportSummary;
import dmmessenger.security.RequestGuard;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ReportActionsRoutingTest {
    @Test void reportFloodWithExhaustedWriteBudgetDoesNotReachLookupOrPersistence() {
        Fixture f = new Fixture();
        for (int i = 0; i < 4; i++) assertTrue(f.guard.allow(f.moderatorId, RequestGuard.Action.GROUP_WRITE));
        for (int i = 0; i < 1000; i++) f.actions.command(f.moderator, "report", new String[]{"target", "reason"});
        f.drain();
        assertEquals(0, f.nameLookups);
        assertNull(f.createdBody);
        assertEquals(1, f.notices.size());
    }
    @Test void targetedCreationStoresCanonicalUuidReasonAndOriginalSubmissionPosition() {
        Fixture f = new Fixture();
        f.actions.command(f.moderator, "report", new String[]{"TaRgEt", "мешает", "строить"});
        f.moderatorPosition = new Location(f.world, 99, 99, 99);
        f.known.complete(new KnownPlayer(f.targetId, "target")); f.drain();
        assertEquals(f.targetId, f.createdTarget);
        assertEquals("target", f.createdTargetName);
        assertEquals("мешает строить", f.createdBody);
        assertEquals(10, f.createdX);
    }

    @Test void laterMentionOfNicknameAndUnknownFirstWordAreServerReports() {
        Fixture f = new Fixture();
        f.actions.command(f.moderator, "report", new String[]{"Игрок", "target", "нашёл", "ошибку"}); f.drain();
        assertEquals(0, f.nameLookups);
        assertNull(f.createdTarget);
        assertEquals("Игрок target нашёл ошибку", f.createdBody);
        Fixture unknown = new Fixture();
        unknown.actions.command(unknown.moderator, "report", new String[]{"Unknown", "ошибка"});
        unknown.known.complete(null); unknown.drain();
        assertNull(unknown.createdTarget); assertEquals("Unknown ошибка", unknown.createdBody);
    }

    @Test void missingReasonDoesNotCreatePlayerReportAndRevokedPermissionCancelsLookup() {
        Fixture f = new Fixture();
        f.actions.command(f.moderator, "report", new String[]{"target"});
        f.known.complete(new KnownPlayer(f.targetId, "target")); f.drain();
        assertNull(f.createdBody);
        assertEquals(1, f.notices.size());
        Fixture revoked = new Fixture();
        revoked.actions.command(revoked.moderator, "report", new String[]{"target", "reason"});
        revoked.permissions.remove("dmmessenger.report.create");
        revoked.known.complete(new KnownPlayer(revoked.targetId, "target")); revoked.drain();
        assertNull(revoked.createdBody);
    }

    @Test void failedOrDisconnectedTargetLookupNeverSilentlyCreatesDifferentReportType() {
        Fixture f = new Fixture();
        f.actions.command(f.moderator, "report", new String[]{"target", "reason"});
        f.known.completeExceptionally(new IllegalStateException("storage unavailable")); f.drain();
        assertNull(f.createdBody);
        Fixture gone = new Fixture();
        gone.actions.command(gone.moderator, "report", new String[]{"target", "reason"});
        gone.online.remove(gone.moderatorId);
        gone.known.complete(new KnownPlayer(gone.targetId, "target")); gone.drain();
        assertNull(gone.createdBody);
    }

    @Test void rightClickDestinationUsesTargetUuidAndCurrentLocationWithoutSuccessChat() {
        Fixture f = new Fixture();
        f.actions.teleport(f.moderator, "1", false, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertEquals(f.targetId, f.lastPlayerLookup);
        assertEquals(f.targetPosition, f.movedTo);
        assertEquals(1, f.closed); assertTrue(f.notices.isEmpty());
    }

    @Test void shiftRightDestinationUsesAuthorEvenForPlayerReport() {
        Fixture f = new Fixture();
        f.actions.teleport(f.moderator, "1", true, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertEquals(f.authorId, f.lastPlayerLookup);
        assertEquals(f.authorPosition, f.movedTo);
        assertTrue(f.notices.isEmpty());
    }

    @Test void serverReportDefaultDestinationUsesSavedCoordinates() {
        Fixture f = new Fixture();
        f.actions.teleport(f.moderator, "1", false, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(false)); f.drain();
        assertNull(f.lastPlayerLookup);
        assertEquals(4, f.movedTo.getX()); assertEquals(65, f.movedTo.getY()); assertEquals(6, f.movedTo.getZ());
        assertEquals(f.world, f.movedTo.getWorld()); assertTrue(f.notices.isEmpty());
    }

    @Test void offlineTargetUsesLastSavedLocationByUuidAndNeverSubmissionCoordinates() {
        Fixture f = new Fixture();
        f.online.remove(f.targetId);
        Location saved = new Location(f.world, 321, 45, 654);
        f.savedPositions.put(f.targetId, saved);
        f.actions.teleport(f.moderator, "1", false, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertEquals(saved, f.movedTo); assertEquals(1, f.closed);
        assertEquals(f.targetId, f.lastOfflineLookup); assertTrue(f.notices.isEmpty());
    }

    @Test void offlineAuthorUsesAuthorsSavedLocationAndUnknownPositionDoesNotTeleport() {
        Fixture f = new Fixture();
        f.online.remove(f.authorId);
        Location saved = new Location(f.world, -25, 100, -30);
        f.savedPositions.put(f.authorId, saved);
        f.actions.teleport(f.moderator, "1", true, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertEquals(saved, f.movedTo); assertEquals(f.authorId, f.lastOfflineLookup);
        Fixture unknown = new Fixture();
        unknown.online.remove(unknown.targetId);
        unknown.actions.teleport(unknown.moderator, "1", false, () -> true, () -> unknown.closed++);
        unknown.lookup.complete(unknown.report(true)); unknown.drain();
        assertNull(unknown.movedTo); assertEquals(0, unknown.closed); assertEquals(1, unknown.notices.size());
    }

    @Test void malformedLastSavedCoordinatesAreRejected() {
        Fixture f = new Fixture();
        f.online.remove(f.targetId);
        f.savedPositions.put(f.targetId, new Location(f.world, Double.NaN, 64, 0));
        f.actions.teleport(f.moderator, "1", false, () -> true, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertNull(f.movedTo); assertEquals(0, f.closed); assertEquals(1, f.notices.size());
    }

    @Test void closedViewOrRevokedTeleportPermissionBlocksDestinationResolution() {
        Fixture f = new Fixture();
        f.actions.teleport(f.moderator, "1", true, () -> false, () -> f.closed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertNull(f.lastPlayerLookup); assertNull(f.movedTo);
        Fixture revoked = new Fixture();
        revoked.actions.teleport(revoked.moderator, "1", true, () -> true, () -> revoked.closed++);
        revoked.permissions.remove("dmmessenger.report.teleport");
        revoked.lookup.complete(revoked.report(true)); revoked.drain();
        assertNull(revoked.lastPlayerLookup); assertNull(revoked.movedTo);
    }

    @Test void menuStatusIsSilentPassesExpectedStatusAndStillRefreshes() {
        Fixture f = new Fixture();
        f.actions.changeStatus(f.moderator, "1", "IN_PROGRESS", "OPEN", () -> true, () -> f.refreshed++);
        f.lookup.complete(f.report(true)); f.drain();
        assertEquals("OPEN", f.expectedStatus);
        f.updated.complete(true); f.drain();
        assertEquals(1, f.refreshed); assertTrue(f.notices.isEmpty());
        Fixture stale = new Fixture();
        stale.actions.changeStatus(stale.moderator, "1", "IN_PROGRESS", "OPEN", () -> true, () -> stale.refreshed++);
        stale.lookup.complete(stale.report(true)); stale.drain(); stale.updated.complete(false); stale.drain();
        assertEquals(0, stale.refreshed); assertEquals(1, stale.notices.size());
    }

    private static final class Fixture implements ReportActions.Context {
        final UUID moderatorId = UUID.randomUUID(), targetId = UUID.randomUUID(), authorId = UUID.randomUUID();
        final ConfigSnapshot config = new ConfigSnapshot(null, Map.of(), List.of(), Map.of("command.no_permission", "denied"), Map.of(), Map.of());
        final RequestGuard guard = new RequestGuard(config.security(), () -> 0L);
        final Set<String> permissions = new HashSet<>(Set.of("dmmessenger.report.view.all", "dmmessenger.report.create",
                "dmmessenger.report.status", "dmmessenger.report.teleport"));
        final Map<UUID, Player> online = new HashMap<>();
        final Map<UUID, Location> savedPositions = new HashMap<>();
        final List<Runnable> callbacks = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        final CompletableFuture<KnownPlayer> known = new CompletableFuture<>();
        final CompletableFuture<ReportSummary> lookup = new CompletableFuture<>();
        final CompletableFuture<Boolean> updated = new CompletableFuture<>();
        final World world = proxy(World.class, (method, args) -> switch (method) {
            case "getKey" -> NamespacedKey.minecraft("overworld");
            case "getEnvironment" -> World.Environment.NORMAL;
            default -> throw new UnsupportedOperationException(method);
        });
        final Server server = proxy(Server.class, (method, args) -> switch (method) {
            case "getPlayer" -> { lastPlayerLookup = (UUID) args[0]; yield online.get(this.lastPlayerLookup); }
            case "getOfflinePlayer" -> {
                lastOfflineLookup = (UUID) args[0];
                UUID uuid = (UUID) args[0];
                yield proxy(OfflinePlayer.class, (methodName, arguments) -> switch (methodName) {
                    case "getLocation" -> savedPositions.get(uuid);
                    case "getUniqueId" -> uuid;
                    default -> throw new UnsupportedOperationException(methodName);
                });
            }
            case "getWorld" -> world;
            case "getWorlds" -> List.of(world);
            default -> throw new UnsupportedOperationException(method);
        });
        Location moderatorPosition = new Location(world, 10, 64, 20);
        final Location targetPosition = new Location(world, 101, 72, 203), authorPosition = new Location(world, 7, 80, 9);
        final Player moderator = player(moderatorId, "moderator"), target = player(targetId, "target"), author = player(authorId, "author");
        final ModerationRepository repository = proxy(ModerationRepository.class, (method, args) -> switch (method) {
            case "createReport" -> {
                createdBody = (String) args[2]; createdX = (double) args[4];
                createdTarget = (UUID) args[7]; createdTargetName = (String) args[8];
                yield CompletableFuture.completedFuture(1L);
            }
            case "getReport" -> lookup;
            case "updateReportStatus" -> { expectedStatus = (String) args[4]; yield updated; }
            default -> throw new UnsupportedOperationException(method);
        });
        final ReportActions actions = new ReportActions(this);
        String createdBody, createdTargetName, expectedStatus;
        UUID createdTarget, lastPlayerLookup, lastOfflineLookup;
        double createdX;
        int nameLookups, closed, refreshed;
        Location movedTo;

        Fixture() { online.put(moderatorId, moderator); online.put(targetId, target); online.put(authorId, author); }
        Player player(UUID uuid, String name) {
            return proxy(Player.class, (method, args) -> switch (method) {
                case "getUniqueId" -> uuid;
                case "getName" -> name;
                case "getServer" -> server;
                case "getWorld" -> world;
                case "getLocation" -> uuid.equals(targetId) ? targetPosition : uuid.equals(authorId) ? authorPosition : moderatorPosition;
                case "getYaw", "getPitch" -> 0F;
                case "teleport" -> { movedTo = (Location) args[0]; yield true; }
                default -> throw new UnsupportedOperationException(method);
            });
        }
        ReportSummary report(boolean targeted) {
            // Deliberately misleading label: teleport must exclusively use the persisted UUID.
            return new ReportSummary(1, authorId.toString(), "author", "body", "OPEN", 0, "minecraft:overworld", 4, 65, 6,
                    targeted ? targetId.toString() : null, targeted ? "moderator" : null, null, null, null, null);
        }
        void drain() { var pending = List.copyOf(callbacks); callbacks.clear(); pending.forEach(Runnable::run); }
        @Override public ConfigSnapshot config() { return config; }
        @Override public ModerationRepository moderation() { return repository; }
        @Override public RequestGuard guard() { return guard; }
        @Override public boolean allowed(Player player, String node) { return permissions.contains(node); }
        @Override public void execute(Runnable action) { callbacks.add(action); }
        @Override public boolean current(Player player) { return player != null && online.get(player.getUniqueId()) == player; }
        @Override public void notice(Player player, String text) { notices.add(text); }
        @Override public void notifyReports(String text) { }
        @Override public void openReports(Player player, boolean ownOnly) { }
        @Override public CompletableFuture<KnownPlayer> reportTarget(String exactName) { nameLookups++; return known; }
    }

    private interface Call { Object invoke(String name, Object[] args); }
    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Call call) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> type.getSimpleName() + "Stub";
            default -> call.invoke(method.getName(), args);
        });
    }
}
