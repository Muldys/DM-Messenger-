package dmmessenger.paper;

import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.voice.plasmo.PlasmoPackets;
import dmmessenger.voice.simple.SimpleVoiceServer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.ChannelNotRegisteredException;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PaperPluginMessagingTest {
    @Test void paper1201DispatchesBothVoiceProtocolsForPlayers() {
        var messenger = new StandardMessenger();
        Plugin plugin = proxy(Plugin.class, null);
        Player player = proxy(Player.class, null);
        var incoming = new ArrayList<>(SimpleVoiceServer.INCOMING);
        incoming.add(PlasmoPackets.CHANNEL);
        incoming.add(PlasmoPackets.FLAG_CHANNEL);
        var received = new ArrayList<String>();
        for (String channel : incoming) {
            messenger.registerIncomingPluginChannel(plugin, channel, (id, source, payload) -> {
                assertSame(player, source);
                assertArrayEquals(new byte[]{1, 2, 3}, payload);
                received.add(id);
            });
            messenger.dispatchIncomingMessage(player, channel, new byte[]{1, 2, 3});
        }
        assertEquals(incoming, received);
        var outgoing = new ArrayList<>(SimpleVoiceServer.OUTGOING);
        outgoing.add(PlasmoPackets.CHANNEL);
        for (String channel : outgoing) {
            messenger.registerOutgoingPluginChannel(plugin, channel);
            assertDoesNotThrow(() -> StandardMessenger.validatePluginMessage(messenger, plugin, channel, new byte[]{1}));
        }
    }

    @Test void paper1201DispatchDeliversProtocolFiveOnlyOnceAndRespectsUnregistration() {
        var messenger = new StandardMessenger();
        Plugin plugin = proxy(Plugin.class, null);
        Player player = proxy(Player.class, null);
        var hello = new Messages.Hello(V5Protocol.VERSION, V5Protocol.CAPABILITIES);
        var frames = new ArrayList<byte[]>();
        new V5Frames.Sender(V5Protocol.Direction.CLIENT_TO_SERVER).send(V5Protocol.HELLO, hello, frames::add);
        var received = new ArrayList<Messages.Hello>();
        try (var reader = new V5Frames.Reader(V5Protocol.Direction.CLIENT_TO_SERVER,
                new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES))) {
            // 1.20.1 has no configuration phase: plugin messages belong to a joined Player.
            messenger.registerIncomingPluginChannel(plugin, V5Protocol.CHANNEL, (channel, source, frame) -> {
                assertEquals(V5Protocol.CHANNEL, channel);
                assertSame(player, source);
                var message = reader.accept(frame, false, System.nanoTime());
                if (message != null) received.add((Messages.Hello) message.value());
            });
            messenger.dispatchIncomingMessage(player, V5Protocol.CHANNEL, frames.get(0));
            assertEquals(List.of(hello), received);
            messenger.unregisterIncomingPluginChannel(plugin, V5Protocol.CHANNEL);
            messenger.dispatchIncomingMessage(player, V5Protocol.CHANNEL, frames.get(0));
            assertEquals(List.of(hello), received);
        }
    }

    @Test void maximumProtocolFrameRequiresAnExplicitOutgoingRegistration() {
        var messenger = new StandardMessenger();
        Plugin plugin = proxy(Plugin.class, null);
        byte[] frame = new byte[V5Frames.MAX_FRAME_BYTES];
        assertThrows(ChannelNotRegisteredException.class,
                () -> StandardMessenger.validatePluginMessage(messenger, plugin, V5Protocol.CHANNEL, frame));
        messenger.registerOutgoingPluginChannel(plugin, V5Protocol.CHANNEL);
        assertDoesNotThrow(() -> StandardMessenger.validatePluginMessage(messenger, plugin, V5Protocol.CHANNEL, frame));
        messenger.unregisterOutgoingPluginChannel(plugin, V5Protocol.CHANNEL);
        assertThrows(ChannelNotRegisteredException.class,
                () -> StandardMessenger.validatePluginMessage(messenger, plugin, V5Protocol.CHANNEL, frame));
    }

    private static <T> T proxy(Class<T> type, Player player) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "getName" -> "DMMessenger";
                    case "isEnabled" -> true;
                    case "getPlayer" -> player;
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }
}
