package dmmessenger.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dmmessenger.platform.ServerPlatform;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

class ServerControllerTest {
    @Test void databaseStartupFailurePreservesVanillaCommandsAndChat() {
        var dispatcher = new CommandDispatcher<ServerCommandSource>();
        var vanillaMsg = dispatcher.register(LiteralArgumentBuilder.<ServerCommandSource>literal("msg")
                .executes(context -> 73));
        var controller = new ServerController();
        controller.registerCommands(dispatcher);
        var platform = new ServerPlatform() {
            public boolean canSend(ServerPlayerEntity player, CustomPayload.Id<?> id) { return false; }
            public void send(ServerPlayerEntity player, CustomPayload payload) { fail("Transport must stay disabled"); }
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
