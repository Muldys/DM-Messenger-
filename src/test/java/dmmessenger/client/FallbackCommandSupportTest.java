package dmmessenger.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.RootCommandNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FallbackCommandSupportTest {
    @Test
    void requiresAnAdvertisedPrivateCommandWithRecipientAndMessageArguments() {
        var root = new RootCommandNode<Object>();
        assertEquals("", FallbackCommandSupport.privateMessageCommand(root));
        root.addChild(LiteralArgumentBuilder.<Object>literal("tell").executes(context -> 1).build());
        root.addChild(LiteralArgumentBuilder.<Object>literal("m").executes(context -> 1).build());
        assertEquals("", FallbackCommandSupport.privateMessageCommand(root));
        root.addChild(command("m"));
        assertEquals("m", FallbackCommandSupport.privateMessageCommand(root));
        root.addChild(command("msg"));
        assertEquals("msg", FallbackCommandSupport.privateMessageCommand(root));
    }

    @Test
    void handlesAliasesRedirectingToAdvertisedPrivateCommands() {
        var root = new RootCommandNode<Object>();
        var target = command("private_message");
        root.addChild(LiteralArgumentBuilder.<Object>literal("w").redirect(target).build());
        assertEquals("w", FallbackCommandSupport.privateMessageCommand(root));
    }

    @Test
    void rejectsUnsafeTargetsAndChatControlCharacters() {
        assertTrue(FallbackCommandSupport.safePlayerName("Player_123"));
        for (String invalid : new String[]{"@a", "a b", "a\nkill", "/tell", "", "01234567890123456"})
            assertFalse(FallbackCommandSupport.safePlayerName(invalid));
        assertTrue(FallbackCommandSupport.safeMessage("Hello /tell @a is plain message text"));
        assertFalse(FallbackCommandSupport.safeMessage("hello\ncommand"));
        assertFalse(FallbackCommandSupport.safeMessage("x".repeat(257)));
        assertFalse(FallbackCommandSupport.safeMessage("\u00a7aformatted"));
    }

    @Test
    void includesCommandAndRecipientInTheVanillaLengthLimit() {
        String player = "Player1234567890";
        int limit = FallbackCommandSupport.privateMessageLimit("tell", player);
        assertEquals(256, FallbackCommandSupport.composePrivateMessage("tell", player, "x".repeat(limit)).length());
        assertEquals("", FallbackCommandSupport.composePrivateMessage("tell", player, "x".repeat(limit + 1)));
        assertEquals("", FallbackCommandSupport.composePrivateMessage("tell", "@a", "hello"));
        assertEquals("", FallbackCommandSupport.composePrivateMessage("op", player, "hello"));
    }

    private static com.mojang.brigadier.tree.LiteralCommandNode<Object> command(String name) {
        return LiteralArgumentBuilder.<Object>literal(name)
                .then(RequiredArgumentBuilder.<Object, String>argument("target", StringArgumentType.word())
                        .then(RequiredArgumentBuilder.<Object, String>argument("message", StringArgumentType.greedyString())
                                .executes(context -> 1)))
                .build();
    }
}
