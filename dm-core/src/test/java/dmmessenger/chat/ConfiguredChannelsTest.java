package dmmessenger.chat;

import dmmessenger.config.*;
import dmmessenger.groups.GroupRepository.GroupDetails;
import dmmessenger.moderation.ModerationRepository.ActiveMute;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfiguredChannelsTest {
    @Test void historyAccessChangesWithWorldReadPermissionAndExposure() {
        Fixture f = new Fixture();
        UUID viewer = f.add("viewer", "minecraft:overworld", 0);
        f.channels.put("trade", channel("trade", "global", "modded_only", false, Set.of("minecraft:overworld")));
        ConfigSnapshot snapshot = new ConfigSnapshot(null,f.channels,List.of(),Map.of(),Map.of(),Map.of());
        assertFalse(ChannelAccess.readableTypes(snapshot,f.player(viewer),false,node -> true).contains("trade"));
        assertTrue(ChannelAccess.readableTypes(snapshot,f.player(viewer),true,node -> true).contains("trade"));
        assertFalse(ChannelAccess.readableTypes(snapshot,f.player(viewer),true,node -> !node.equals("trade.read")).contains("trade"));
        PlayerSnapshot moved = new PlayerSnapshot(viewer,"viewer","minecraft:the_nether",0,0,1);
        assertFalse(ChannelAccess.readableTypes(snapshot,moved,true,node -> true).contains("trade"));
        var route = dmmessenger.messenger.VoiceRoutingPolicy.channel(snapshot,"general:local",false,moved,
                List.of(moved),id -> true,(id,node) -> true);
        assertNull(route.denial());
        f.channels.put("local",channel("local","local_xz","vanilla_allowed",true,Set.of("minecraft:overworld")));
        snapshot = new ConfigSnapshot(null,f.channels,List.of(),Map.of(),Map.of(),Map.of());
        assertNotNull(dmmessenger.messenger.VoiceRoutingPolicy.channel(snapshot,"general:local",false,moved,
                List.of(moved),id -> true,(id,node) -> true).denial());
    }
    @Test void worldsRadiusNativeAudienceAndHistoryAreIntersected() {
        Fixture f = new Fixture();
        f.channels.put("local", channel("local", "local_xz", "vanilla_allowed", true, Set.of("minecraft:overworld")));
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        UUID allowed = f.add("allowed", "minecraft:overworld", 10);
        f.add("native-hidden", "minecraft:overworld", 1);
        f.add("far", "minecraft:overworld", 11);
        f.add("other-world", "minecraft:the_nether", 0);
        f.service.handleChatMessage(sender, "hello", id -> id.equals(allowed));
        assertEquals(List.of(allowed), f.delivered);
        assertEquals(List.of(allowed), f.history);
    }

    @Test void customPrefixDoesNotChangeDefaultModeAndRechecksPermissions() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        f.add("reader", "minecraft:overworld", 0);
        f.channels.put("trade", channel("trade", "global", "vanilla_allowed", false, Set.of()));
        f.service.handleChatMessage(sender, "^sale");
        assertEquals("trade", f.lastType);
        f.service.handleChatMessage(sender, "local after custom prefix");
        assertEquals("local", f.lastType);
        f.service.handleChatMessage(sender, "!general");
        assertEquals("global", f.lastType);
        f.denied.add(sender + ":trade.send");
        f.delivered.clear();
        f.service.handleChatMessage(sender, "^denied prefix");
        assertTrue(f.delivered.isEmpty());
        f.service.handleChatMessage(sender, "local again");
        assertEquals("local", f.lastType);
    }

    @Test void quietLocalAndModdedExposureAreRealSettings() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        UUID vanilla = f.add("vanilla", "minecraft:overworld", 0);
        f.modded.add(sender);
        f.channels.put("local", channel("local", "local_xz", "modded_only", false, Set.of()));
        f.service.handleChatMessage(sender, "message");
        assertEquals(List.of(sender), f.delivered);
        assertFalse(f.delivered.contains(vanilla));
        assertEquals(1, f.texts.size());
    }

    @Test void customTabCannotBeSpoofedAndUsesItsConfiguredChannel() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        f.channels.put("trade", channel("trade", "global", "vanilla_allowed", false, Set.of()));
        f.tabs.add(new TabDefinition("market", "Market", "trade.tab", "trade", true, List.of("trade")));
        f.denied.add(sender + ":trade.tab");
        f.service.handleTabChat(sender, "market", "denied");
        f.service.handleTabChat(sender, "invented", "denied");
        assertTrue(f.delivered.isEmpty());
        f.denied.clear();
        f.service.handleTabChat(sender, "market", "allowed");
        assertEquals(List.of(sender), f.delivered);
        assertEquals("market", f.lastTab);
    }

    @Test void adminCommandHonorsMuteAndWorldAndCanReachVanillaStaff() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        UUID staff = f.add("staff", "minecraft:overworld", 0);
        f.add("otherworld", "minecraft:the_nether", 0);
        f.channels.put("admin", channel("admin", "authorized_broadcast", "vanilla_allowed", false, Set.of("minecraft:overworld")));
        f.mutes.put(sender, new ActiveMute(sender, "sender", "admin", "reason", 0, null));
        f.denied.add(sender + ":dmmessenger.mute.bypass");
        assertEquals(0, f.service.handleAdminCommand(sender, "muted", node -> true, error -> fail(error)));
        f.mutes.clear();
        assertEquals(1, f.service.handleAdminCommand(sender, "staff message", node -> true, error -> fail(error)));
        assertEquals(List.of(sender, staff), f.delivered);
    }

    @Test void repeatedTextCannotMoveBetweenGeneralAndCustomChannel() {
        Fixture f = new Fixture();
        UUID sender = f.add("sender", "minecraft:overworld", 0);
        f.channels.put("trade", channel("trade", "global", "vanilla_allowed", false, Set.of()));
        f.service.handleChatMessage(sender, "same");
        f.delivered.clear();
        f.service.handleChatMessage(sender, "^SAME");
        assertTrue(f.delivered.isEmpty());
    }

    static ChannelDefinition channel(String id, String routing, String exposure, boolean notice, Set<String> worlds) {
        return new ChannelDefinition(id, true, routing, id + ".read", id + ".send", exposure,
                "{message}", 10, id.equals("global") ? "!" : "^", true, notice, worlds);
    }

    static class Fixture implements ChatPlatform<String> {
        final Map<String, ChannelDefinition> channels = new HashMap<>();
        final List<TabDefinition> tabs = new ArrayList<>();
        final Map<UUID, PlayerSnapshot> players = new LinkedHashMap<>();
        final Set<String> denied = new HashSet<>();
        final Set<UUID> modded = new HashSet<>();
        final Map<UUID, ActiveMute> mutes = new HashMap<>();
        final List<UUID> delivered = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        List<UUID> history = List.of(); String lastType, lastTab;
        final ChatService<String> service;
        Fixture() {
            channels.put("local", channel("local", "local_xz", "vanilla_allowed", false, Set.of()));
            channels.put("global", channel("global", "global", "vanilla_allowed", false, Set.of()));
            service = new ChatService<>(() -> new ConfigSnapshot(null, channels, tabs,
                    Map.of("command.no_permission", "denied", "local.no_receivers", "nobody"), Map.of(), Map.of()),
                    this, mutes::get, id -> false, null);
            service.setChannelListener((tab,type,id,name,body,recipients) -> { lastTab=tab; lastType=type; history=recipients; });
        }
        UUID add(String name, String world, double x) { UUID id=UUID.randomUUID(); players.put(id,new PlayerSnapshot(id,name,world,x,0,1)); return id; }
        public PlayerSnapshot player(UUID id) { return players.get(id); }
        public List<PlayerSnapshot> players() { return List.copyOf(players.values()); }
        public boolean allowed(UUID id,String permission) { return !denied.contains(id+":"+permission); }
        public boolean hasModClient(UUID id) { return modded.contains(id); }
        public void execute(Runnable action) { action.run(); }
        public String format(PlayerSnapshot sender,String id,String format,String body,GroupDetails group) { return body; }
        public String literal(String text) { return text; }
        public String systemMessage(String text) { return text; }
        public void deliver(UUID id,String tab,String text) { delivered.add(id); texts.add(text); }
        public void notice(UUID id,String text) { }
        public void throttled(UUID id) { }
        public void muted(UUID id,ActiveMute mute) { }
        public void log(String channel,String sender,String body) { }
    }
}
