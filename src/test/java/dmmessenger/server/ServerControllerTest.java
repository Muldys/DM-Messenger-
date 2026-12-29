package dmmessenger.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dmmessenger.platform.ServerPlatform;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.CompletionException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

import static org.junit.jupiter.api.Assertions.*;

class ServerControllerTest {
    @Test void databaseStartupFailurePreservesVanillaCommandsAndChat() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        var vanillaMsg = dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("msg")
                .executes(context -> 73));
        var controller = new ServerController();
        controller.registerCommands(dispatcher);
        var platform = new ServerPlatform() {
            public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> id) { return false; }
            public void send(ServerPlayer player, CustomPacketPayload payload) { fail("Transport must stay disabled"); }
        };

        assertFalse(controller.start(platform, () -> {
            throw new CompletionException(new SQLException("Selected database is unavailable"));
        }));
        assertNull(controller.runtime());
        assertSame(vanillaMsg, dispatcher.getRoot().getChild("msg"));
        assertEquals(73, assertDoesNotThrow(() -> dispatcher.execute("msg", null)));
        assertTrue(controller.onChat(null, "ordinary Minecraft chat"));
        assertDoesNotThrow(controller::tick);
        assertDoesNotThrow(controller::stop);
    }
}
