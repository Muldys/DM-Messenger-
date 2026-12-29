package dmmessenger.paper;

import dmmessenger.config.SecurityOptions;
import dmmessenger.creators.*;
import dmmessenger.security.RequestGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class PaperCreatorsTest {
    @Test void linkLiveAndApprovalHaveIndependentPermissionsAndOnlyAdminsReceivePendingUrls() {
        var f = new Fixture();
        Player creator = f.player("Creator", "dmmessenger.youtube.link");
        Player ordinary = f.player("Reader");
        Player moderator = f.player("Reviewer", "dmmessenger.youtube.confirm");
        f.commands.command(creator, CreatorPlatform.YOUTUBE, new String[]{"url", "\"https://youtube.com/@creator\""});
        assertEquals(1, f.repository.requests.size());
        assertEquals(1, f.adminMessages.size());
        assertSame(moderator, f.adminMessages.getFirst().getKey());
        assertTrue(visible(f.adminMessages.getFirst().getValue()).contains("https://www.youtube.com/@creator"));
        assertTrue(f.adminMessages.stream().noneMatch(entry -> entry.getKey() == ordinary));

        f.commands.command(creator, CreatorPlatform.YOUTUBE, new String[]{"on"});
        f.commands.command(creator, CreatorPlatform.YOUTUBE, new String[]{"confirm", "Creator"});
        f.commands.command(ordinary, CreatorPlatform.YOUTUBE, new String[]{"requests"});
        assertEquals(0, f.repository.liveCalls);
        assertEquals(0, f.repository.confirmCalls);
        assertEquals(0, f.repository.pendingCalls);

        f.commands.command(moderator, CreatorPlatform.YOUTUBE, new String[]{"confirm", "Creator"});
        assertEquals(1, f.repository.confirmCalls);
        assertEquals(1, f.changed.size());
    }

    @Test void malformedUrlsAndFormattingWithoutRightsNeverReachStorage() {
        var f = new Fixture();
        Player player = f.player("Creator", "dmmessenger.youtube.link", "dmmessenger.customprefix");
        for (String url : List.of("https://youtube.com.evil.example/@creator", "https://twitch.tv/creator", "https://youtube.com/watch?v=123"))
            f.commands.command(player, CreatorPlatform.YOUTUBE, new String[]{"url", url});
        assertTrue(f.repository.requests.isEmpty());
        var prefixFixture = new Fixture();
        Player prefixPlayer = prefixFixture.player("Creator", "dmmessenger.customprefix");
        prefixFixture.commands.prefix(prefixPlayer, "<gradient:#FF0000:#0000FF>Prefix</gradient>");
        assertEquals(0, prefixFixture.repository.prefixCalls);
        prefixFixture.commands.prefix(prefixPlayer, "plain");
        assertEquals(1, prefixFixture.repository.prefixCalls);
        prefixFixture.clock.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
        prefixFixture.commands.prefix(prefixPlayer, "reset");
        assertEquals(2, prefixFixture.repository.prefixCalls);
        assertNull(prefixFixture.repository.lastPrefix);
    }

    @Test void revokedSessionDoesNotReceiveDelayedSuccessAndPendingNotificationsRequireCurrentRights() {
        var f = new Fixture();
        Player creator = f.player("Creator", "dmmessenger.customprefix");
        var saved = new CompletableFuture<CreatorProfile>();
        f.repository.nextPrefix = saved;
        f.commands.prefix(creator, "plain");
        f.messages.clear();
        f.epochs.put(creator, 2L);
        saved.complete(new CreatorProfile(f.id(creator), "Creator", "plain", "", "", false, false));
        assertTrue(f.messages.isEmpty());
        assertEquals(1, f.changed.size(), "a committed update still synchronizes authorized recipients");

        Player reviewer = f.player("Reviewer", "dmmessenger.youtube.confirm");
        var pending = new CompletableFuture<List<CreatorLinkRequest>>();
        f.repository.nextPending = pending;
        f.commands.notifyPending(reviewer);
        f.permissions.get(reviewer).clear();
        pending.complete(List.of(new CreatorLinkRequest(f.id(creator), "Creator", CreatorPlatform.YOUTUBE,
                "https://www.youtube.com/@creator", 1)));
        assertTrue(f.adminMessages.isEmpty());
    }

    @Test void liveSuffixIsAfterNicknameAndUsesOneServiceOrCombinedColor() {
        UUID id = UUID.randomUUID();
        var context = new dmmessenger.format.ChatTemplate.Context("Nick", "Real", id.toString(), "Prefix ", "", "world", "general", "", "hello", true, true, true, true);
        var youtube = new CreatorProfile(id, "Real", null, "https://www.youtube.com/@creator", "", true, false);
        Component rendered = PaperText.format("{prefix}{player}: {message}", context, null, null, youtube);
        assertEquals("Prefix Nick ● LIVE: hello", visible(rendered));
        assertEquals(0xFF3B30, PaperText.liveBadge(youtube).color().value());
        assertEquals(0x9146FF, PaperText.liveBadge(new CreatorProfile(id, "Real", null, "", "https://www.twitch.tv/creator", false, true)).color().value());
        assertEquals(0x2F80ED, PaperText.liveBadge(new CreatorProfile(id, "Real", null, youtube.youtubeUrl(), "https://www.twitch.tv/creator", true, true)).color().value());
        assertEquals("", visible(PaperText.liveBadge(CreatorProfile.empty(id, "Real"))));
        assertEquals(2, clickCommands(rendered).stream().filter("/msg Real "::equals).count(), "both prefix and nickname open the same player menu");
    }

    @Test void privateMessagesDecorateTheOtherPlayerWithoutChangingTheClickTarget() {
        var profile = new CreatorProfile(UUID.randomUUID(), "Real", null,
                "https://www.youtube.com/@creator", "", true, false);
        Component outgoing = PaperText.privateLine(true, "Real", "hello", profile);
        Component incoming = PaperText.privateLine(false, "Real", "hello", profile);
        assertEquals("[я > Real ● LIVE] hello", visible(outgoing));
        assertEquals("[Real ● LIVE > я] hello", visible(incoming));
        assertEquals(List.of("/msg Real "), clickCommands(outgoing));
        assertEquals(List.of("/msg Real "), clickCommands(incoming));
        assertEquals("[я > Real] hello", visible(PaperText.privateLine(true, "Real", "hello")));
    }

    private static String visible(Component component) { return PlainTextComponentSerializer.plainText().serialize(component); }
    private static List<String> clickCommands(Component component) {
        var result = new ArrayList<String>();
        if (component.clickEvent() != null && component.clickEvent().payload() instanceof net.kyori.adventure.text.event.ClickEvent.Payload.Text text)
            result.add(text.value());
        for (Component child : component.children()) result.addAll(clickCommands(child));
        return result;
    }

    private static final class Fixture implements PaperCreators.Context {
        final Repository repository = new Repository();
        final CreatorService service = new CreatorService(repository);
        final Map<Player, UUID> ids = new IdentityHashMap<>();
        final Map<Player, Set<String>> permissions = new IdentityHashMap<>();
        final Map<Player, Long> epochs = new IdentityHashMap<>();
        final List<Map.Entry<CommandSender, String>> messages = new ArrayList<>();
        final List<Map.Entry<Player, Component>> adminMessages = new ArrayList<>();
        final List<CreatorProfile> changed = new ArrayList<>();
        final java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        final RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, clock::get);
        final PaperCreators commands = new PaperCreators(this);
        Player player(String name, String... rights) {
            UUID id = UUID.randomUUID();
            Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "getUniqueId" -> id;
                case "getName" -> name;
                default -> throw new UnsupportedOperationException(method.getName());
            });
            ids.put(player, id); permissions.put(player, new HashSet<>(List.of(rights))); epochs.put(player, 1L);
            return player;
        }
        UUID id(Player player) { return ids.get(player); }
        public CreatorService creatorService() { return service; }
        public boolean current(Player player) { return ids.containsKey(player); }
        public long session(Player player) { return epochs.getOrDefault(player, 0L); }
        public boolean allowed(CommandSender source, String permission) { return source instanceof Player player && current(player) && permissions.get(player).contains(permission); }
        public RequestGuard guard() { return guard; }
        public Collection<? extends Player> players() { return ids.keySet(); }
        public void execute(Runnable action) { action.run(); }
        public void notice(CommandSender source, String message) { messages.add(Map.entry(source, message)); }
        public void notifyAdmin(Player admin, Component message) { adminMessages.add(Map.entry(admin, message)); }
        public void creatorChanged(CreatorProfile profile) { changed.add(profile); }
        public void failure(String description, Throwable error) { fail(description, error); }
    }

    private static final class Repository implements CreatorRepository {
        final List<CreatorLinkRequest> requests = new ArrayList<>();
        int prefixCalls, liveCalls, confirmCalls, pendingCalls;
        String lastPrefix;
        CompletableFuture<CreatorProfile> nextPrefix;
        CompletableFuture<List<CreatorLinkRequest>> nextPending;
        public CompletableFuture<Map<UUID, CreatorProfile>> loadProfiles() { return CompletableFuture.completedFuture(Map.of()); }
        public CompletableFuture<CreatorProfile> setPrefix(UUID player, String name, String prefix) {
            prefixCalls++; lastPrefix = prefix;
            return nextPrefix != null ? nextPrefix : CompletableFuture.completedFuture(new CreatorProfile(player, name, prefix, "", "", false, false));
        }
        public CompletableFuture<CreatorLinkRequest> requestLink(UUID player, String name, CreatorPlatform platform, String url) {
            var request = new CreatorLinkRequest(player, name, platform, url, 1); requests.add(request); return CompletableFuture.completedFuture(request);
        }
        public CompletableFuture<CreatorProfile> confirmLink(CreatorPlatform platform, String name) {
            confirmCalls++;
            var request = requests.getFirst();
            return CompletableFuture.completedFuture(new CreatorProfile(request.playerUuid(), name, null,
                    platform == CreatorPlatform.YOUTUBE ? request.url() : "", platform == CreatorPlatform.TWITCH ? request.url() : "", false, false));
        }
        public CompletableFuture<CreatorProfile> setLive(UUID player, String name, CreatorPlatform platform, boolean live) {
            liveCalls++; return CompletableFuture.completedFuture(CreatorProfile.empty(player, name));
        }
        public CompletableFuture<List<CreatorLinkRequest>> pending(CreatorPlatform platform) {
            pendingCalls++; return nextPending != null ? nextPending : CompletableFuture.completedFuture(List.copyOf(requests));
        }
    }
}
