package dmmessenger.chat;

import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.groups.GroupRepository;
import dmmessenger.groups.GroupRepository.GroupDetails;
import dmmessenger.groups.GroupRepository.GroupMember;
import dmmessenger.moderation.ModerationRepository.ActiveMute;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ChatServiceTest {
    @Test
    void localUsesSquareRangeSameWorldAndReaderPermissionWhileSenderAlwaysReceives() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        UUID corner = f.add("corner", "overworld", 10, 10);
        f.add("far", "overworld", 10.1, 0);
        f.add("other-world", "nether", 0, 0);
        UUID denied = f.add("denied", "overworld", 1, 1);
        f.denied.add(denied + ":local.read");
        f.denied.add(sender + ":local.read");

        f.service.handleGeneralChatMessage(sender, "hello", false);

        assertEquals(List.of(sender, corner), f.deliveredIds());
        assertEquals(List.of(sender, corner), f.history.getFirst());
    }

    @Test
    void globalPrefixOverridesLocalAndHonorsDimensionsAndPermission() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        UUID far = f.add("far", "overworld", 1_000, 1_000);
        f.add("other-world", "nether", 0, 0);
        UUID denied = f.add("denied", "overworld", 0, 0);
        f.denied.add(denied + ":global.read");

        f.service.handleGeneralChatMessage(sender, "! hello", false);

        assertEquals(List.of(sender, far), f.deliveredIds());
        assertTrue(f.deliveries.stream().allMatch(d -> d.body().equals("global:hello")));
    }

    @Test
    void allDimensionsGlobalRoutesTwoHundredRecipientsWithoutDuplicates() {
        Fixture f = new Fixture(true);
        UUID sender = f.add("sender", "overworld", 0, 0);
        for (int i = 1; i < 200; i++) f.add("reader" + i, i % 2 == 0 ? "overworld" : "nether", i * 100, i * 100);
        UUID denied = f.add("denied", "nether", 0, 0);
        f.denied.add(denied + ":global.read");
        f.denied.add(sender + ":global.read");

        f.service.handleGeneralChatMessage(sender, "hello", true);

        assertEquals(200, f.deliveries.size());
        assertEquals(new HashSet<>(f.online.keySet()).stream().filter(id -> !id.equals(denied)).collect(java.util.stream.Collectors.toSet()),
                new HashSet<>(f.deliveredIds()));
        assertEquals(f.deliveredIds(), f.history.getFirst());
    }

    @Test
    void localWithoutOtherReadersNotifiesSenderAndRecordsOnlyOriginalMessage() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.service.handleChatMessage(sender, "hello");
        assertEquals(List.of("local:hello", "nobody nearby"), f.deliveries.stream().map(Delivery::body).toList());
        assertEquals(List.of(List.of(sender)), f.history);
    }

    @Test
    void invalidAndMutedMessagesCannotReachRecipientsAndBypassRestoresRouting() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.denied.add(sender + ":dmmessenger.mute.bypass");
        f.mutes.put(sender, new ActiveMute(sender, "sender", "admin", "reason", 0, null));
        f.service.handleGeneralChatMessage(sender, "\u0000", false);
        f.service.handleGeneralChatMessage(sender, "hello", true);
        assertTrue(f.deliveries.isEmpty());
        assertEquals(List.of(sender), f.muted);
        f.denied.clear();
        f.service.handleGeneralChatMessage(sender, "hello", true);
        assertEquals(List.of(sender), f.deliveredIds());
    }

    @Test
    void adminModdedExposurePreservesAuthorizedVanillaHistoryAndConsoleIdentity() {
        Fixture f = new Fixture();
        UUID modded = f.add("modded", "overworld", 0, 0);
        UUID vanilla = f.add("vanilla", "nether", 0, 0);
        UUID denied = f.add("denied", "overworld", 0, 0);
        f.modClients.add(modded);
        f.denied.add(denied + ":admin.read");

        assertEquals(1, f.service.handleAdminCommand(null, "hello", p -> true, fail -> fail(fail)));
        assertEquals(List.of(modded), f.deliveredIds());
        assertEquals(List.of(modded, vanilla), f.history.getFirst());
        assertEquals(new UUID(0, 0), f.historySender);
    }

    @Test
    void asyncGroupDiscardsDisconnectedAndReconnectedSenderSession() {
        for (boolean reconnect : new boolean[]{false, true}) {
            Fixture f = new Fixture();
            UUID sender = f.add("sender", "overworld", 0, 0);
            f.modClients.add(sender);
            f.service.handleTabChat(sender, "group:7", "hello");
            f.groupResult.complete(f.group(sender));
            if (reconnect) f.online.put(sender, new PlayerSnapshot(sender, "sender", "overworld", 0, 0, 999));
            else f.online.remove(sender);
            f.runCallbacks();
            assertTrue(f.deliveries.isEmpty());
            assertTrue(f.history.isEmpty());
        }
    }

    @Test
    void asyncGroupRechecksMuteAfterLookupBeforeDelivery() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.denied.add(sender + ":dmmessenger.mute.bypass");
        f.modClients.add(sender);
        f.service.handleTabChat(sender, "group:7", "hello");
        f.groupResult.complete(f.group(sender));
        f.mutes.put(sender, new ActiveMute(sender, "sender", "admin", "reason", 0, null));
        f.runCallbacks();
        assertTrue(f.deliveries.isEmpty());
        assertEquals(List.of(sender), f.muted);
    }

    @Test
    void groupRequiresMembershipAndDeliversToOnlineVanillaAndModdedMembers() {
        Fixture rejected = new Fixture();
        UUID outsider = rejected.add("outsider", "overworld", 0, 0);
        rejected.service.handleTabChat(outsider, "group:7", "hello");
        rejected.groupResult.complete(rejected.group(UUID.randomUUID()));
        rejected.runCallbacks();
        assertEquals(1, rejected.deliveries.size());
        assertTrue(rejected.history.isEmpty());

        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        UUID vanilla = f.add("vanilla", "overworld", 0, 0);
        UUID offline = UUID.randomUUID();
        f.modClients.add(sender);
        f.modClients.add(offline);
        f.service.handleTabChat(sender, "group:7", "hello");
        f.groupResult.complete(f.group(sender, vanilla, offline));
        assertTrue(f.deliveries.isEmpty());
        f.runCallbacks();
        assertEquals(List.of(sender, vanilla), f.deliveredIds());
        assertEquals(List.of(sender, vanilla, offline), f.history.getFirst());
    }

    @Test void selectedAdminAndForcedGlobalRetainNativeRecipientRestrictionsInHistory() {
        for (String selected : List.of("admin", "general:global")) {
            Fixture f = new Fixture();
            UUID sender = f.add("sender", "overworld", 0, 0);
            UUID allowed = f.add("allowed", "overworld", 0, 0);
            f.modClients.add(allowed);
            f.add("blocked", "overworld", 0, 0);
            if (selected.equals("admin")) f.service.handleTabChat(sender, selected, "hello", allowed::equals);
            else f.service.handleGeneralChatMessage(sender, "hello", true, allowed::equals);
            assertEquals(List.of(allowed), f.deliveredIds(), selected);
            assertEquals(List.of(List.of(allowed)), f.history, selected);
        }
    }

    @Test void delayedGroupCannotGiveFilteredOnlineMemberHistoryByDisconnectingDuringLookup() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        UUID allowed = f.add("allowed", "overworld", 0, 0);
        UUID filtered = f.add("filtered", "overworld", 0, 0);
        UUID offline = UUID.randomUUID();
        f.service.handleTabChat(sender, "group:7", "hello", id -> id.equals(sender) || id.equals(allowed));
        f.online.remove(filtered);
        f.groupResult.complete(f.group(sender, allowed, filtered, offline));
        f.runCallbacks();
        assertEquals(List.of(sender, allowed), f.deliveredIds());
        assertEquals(List.of(List.of(sender, allowed, offline)), f.history);
    }

    @Test void malformedGroupTargetNeverFallsBackToPublicChat() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.service.handleTabChat(sender, "group:invalid", "private body");
        assertTrue(f.history.isEmpty());
        assertTrue(f.deliveries.isEmpty());
    }

    private record Delivery(UUID uuid, String tab, String body) { }

    @Test void deniedColorsNeverReachChatOrHistoryThroughGeneralAdminAndGroupRoutes() {
        for (String route : List.of("local", "global", "admin", "group:7")) {
            Fixture f = new Fixture();
            UUID sender = f.add("sender", "overworld", 0, 0);
            f.denied.add(sender + ":dmmessenger.format.color");
            f.denied.add(sender + ":dmmessenger.format.hex");
            if (route.equals("local") || route.equals("global"))
                f.service.handleGeneralChatMessage(sender, "&#680CC3Hello", route.equals("global"));
            else f.service.handleTabChat(sender, route, "&#680CC3Hello");
            assertTrue(f.deliveries.isEmpty(), route);
            assertTrue(f.history.isEmpty(), route);
            assertEquals(1, f.notices.size(), route);
            assertTrue(f.notices.getFirst().contains("dmmessenger.format.color"));
        }
    }

    @Test void gradientDoesNotRequireSolidColorPermissionAndPlainChatStillWorks() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.denied.add(sender + ":dmmessenger.format.color");
        f.denied.add(sender + ":dmmessenger.format.hex");
        f.service.handleGeneralChatMessage(sender, "<gradient:#000000:#FFFFFF>Hi</gradient>", true);
        f.service.handleGeneralChatMessage(sender, "Plain ☺", true);
        assertEquals(2, f.history.size());
        assertTrue(f.notices.isEmpty());
    }

    @Test void groupFormattingPermissionIsRecheckedAfterAsyncMembershipLookup() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "overworld", 0, 0);
        f.service.handleTabChat(sender, "group:7", "<gradient:#000000:#FFFFFF>Hi</gradient>");
        f.denied.add(sender + ":dmmessenger.format.gradient");
        f.groupResult.complete(f.group(sender));
        f.runCallbacks();
        assertTrue(f.deliveries.isEmpty());
        assertTrue(f.history.isEmpty());
        assertTrue(f.notices.getFirst().contains("dmmessenger.format.gradient"));
    }

    private static final class Fixture implements ChatPlatform<String> {
        final Map<UUID, PlayerSnapshot> online = new LinkedHashMap<>();
        final Set<String> denied = new HashSet<>();
        final Set<UUID> modClients = new HashSet<>();
        final Map<UUID, ActiveMute> mutes = new HashMap<>();
        final List<Delivery> deliveries = new ArrayList<>();
        final List<UUID> muted = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        final List<List<UUID>> history = new ArrayList<>();
        final List<Runnable> callbacks = new ArrayList<>();
        final CompletableFuture<GroupDetails> groupResult = new CompletableFuture<>();
        final ChatService<String> service;
        UUID historySender;

        Fixture() { this(false); }

        Fixture(boolean allDimensions) {
            Map<String, ChannelDefinition> channels = new HashMap<>();
            for (String id : List.of("local", "global", "admin", "admin_system")) {
                channels.put(id, new ChannelDefinition(id, true, id, id + ".read", id + ".send",
                        id.startsWith("admin") ? "modded_only" : "everyone", "{message}", 10, "!", allDimensions));
            }
            ConfigSnapshot config = new ConfigSnapshot(null, channels, List.of(),
                    Map.of("command.no_permission", "denied", "local.no_receivers", "nobody nearby"), Map.of(), Map.of());
            GroupRepository groups = (GroupRepository) Proxy.newProxyInstance(GroupRepository.class.getClassLoader(),
                    new Class<?>[]{GroupRepository.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getGroupDetails")) return groupResult;
                        throw new UnsupportedOperationException(method.getName());
                    });
            service = new ChatService<>(() -> config, this, mutes::get, id -> false, groups);
            service.setChannelListener((tab, type, id, name, body, recipients) -> {
                history.add(recipients);
                historySender = id;
            });
        }

        UUID add(String name, String world, double x, double z) {
            UUID id = UUID.randomUUID();
            online.put(id, new PlayerSnapshot(id, name, world, x, z, online.size() + 1));
            return id;
        }
        GroupDetails group(UUID... members) {
            return new GroupDetails(7, "group", members[0], "owner", false, true, 0xffffff,
                    java.util.Arrays.stream(members).map(id -> new GroupMember(id, "member", 0, false)).toList());
        }
        void runCallbacks() {
            List<Runnable> pending = List.copyOf(callbacks);
            callbacks.clear();
            pending.forEach(Runnable::run);
        }
        List<UUID> deliveredIds() { return deliveries.stream().map(Delivery::uuid).toList(); }
        @Override public PlayerSnapshot player(UUID uuid) { return online.get(uuid); }
        @Override public List<PlayerSnapshot> players() { return List.copyOf(online.values()); }
        @Override public boolean allowed(UUID uuid, String permission) { return !denied.contains(uuid + ":" + permission); }
        @Override public boolean hasModClient(UUID uuid) { return modClients.contains(uuid); }
        @Override public void execute(Runnable action) { callbacks.add(action); }
        @Override public String format(PlayerSnapshot sender, String channel, String template, String body, GroupDetails group) {
            return channel + ":" + body;
        }
        @Override public String literal(String message) { return message; }
        @Override public String systemMessage(String message) { return message; }
        @Override public void deliver(UUID recipient, String tab, String body) { deliveries.add(new Delivery(recipient, tab, body)); }
        @Override public void notice(UUID recipient, String message) { notices.add(message); }
        @Override public void throttled(UUID recipient) { }
        @Override public void muted(UUID recipient, ActiveMute mute) { muted.add(recipient); }
        @Override public void log(String channel, String sender, String body) { }
    }
}
