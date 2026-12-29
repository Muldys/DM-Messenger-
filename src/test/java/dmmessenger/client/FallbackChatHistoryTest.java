package dmmessenger.client;

import java.net.URI;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FallbackChatHistoryTest {
    @BeforeAll
    static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    @Test
    void preservesNativeLinksAndStylesWithoutParsingPrivateMessages() {
        var history = new FallbackChatHistory();
        var link = new ClickEvent.OpenUrl(URI.create("https://example.test/"));
        var nativeText = Component.literal("[Server] Alice whispers: ")
                .append(Component.literal("link").withStyle(style -> style.withClickEvent(link).withBold(true)));
        var entry = history.append("general", nativeText, false, 1);
        assertEquals(nativeText, history.component(entry));
        assertEquals(1, history.entries("general").size());
        assertTrue(history.entries("Alice").isEmpty());
        assertFalse(entry.outgoing());
        assertFalse(entry.read());
    }

    @Test
    void boundsHistoryAndClearsEverythingBetweenConnections() {
        var history = new FallbackChatHistory();
        for (int i = 0; i < 250; i++) history.append("general", Component.literal("message " + i), false, i);
        assertEquals(200, history.entries("general").size());
        assertEquals("message 50", history.entries("general").getFirst().body());
        history.append("recipient", Component.literal("private command"), true, 1);
        assertFalse(history.entries("recipient").getFirst().read());
        history.clear();
        assertTrue(history.entries("general").isEmpty());
        assertTrue(history.entries("recipient").isEmpty());
    }
}
