package dmmessenger.client.ui;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import net.minecraft.client.GuiMessageTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Fail before distribution if an input or chat mixin targets a newer Minecraft API. */
class ClientMixinSignatureTest {
    @Test void inputAndHudHooksMatchMinecraft1201() throws ReflectiveOperationException {
        KeyboardHandler.class.getDeclaredMethod("keyPress", long.class, int.class, int.class, int.class, int.class);
        MouseHandler.class.getDeclaredMethod("onPress", long.class, int.class, int.class, int.class);
        Gui.class.getDeclaredMethod("render", GuiGraphics.class, float.class);
        ChatScreen.class.getDeclaredMethod("render", GuiGraphics.class, int.class, int.class, float.class);
        assertEquals(CommandSuggestions.class, ChatScreen.class.getDeclaredField("commandSuggestions").getType());
        CommandSuggestions.class.getDeclaredMethod("render", GuiGraphics.class, int.class, int.class);
        CommandSuggestions.class.getDeclaredMethod("mouseClicked", double.class, double.class, int.class);
        CommandSuggestions.class.getDeclaredMethod("mouseScrolled", double.class);
        CommandSuggestions.class.getDeclaredMethod("keyPressed", int.class, int.class, int.class);
        assertEquals(boolean.class, ChatScreen.class.getDeclaredMethod("handleChatInput", String.class, boolean.class).getReturnType());
    }

    @Test void chatHistoryAccessorAndCaptureTargetsExist() throws ReflectiveOperationException {
        ChatComponent.class.getDeclaredField("allMessages");
        ChatComponent.class.getDeclaredMethod("refreshTrimmedMessage");
        ChatComponent.class.getDeclaredMethod("addMessage", Component.class, MessageSignature.class, GuiMessageTag.class);
    }
}
