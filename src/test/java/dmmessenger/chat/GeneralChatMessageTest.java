package dmmessenger.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeneralChatMessageTest {
    @Test
    void selectorSendsTextWithoutAddingOrRemovingUserContent() {
        assertEquals(new GeneralChatMessage(false, "привет"), GeneralChatMessage.resolve("привет", false, "!"));
        assertEquals(new GeneralChatMessage(true, "привет"), GeneralChatMessage.resolve("привет", true, "!"));
    }

    @Test
    void configuredGlobalPrefixOverridesLocalSelection() {
        assertEquals(new GeneralChatMessage(true, "hello"), GeneralChatMessage.resolve("! hello", false, "!"));
        assertEquals(new GeneralChatMessage(true, "hello"), GeneralChatMessage.resolve("!! hello", false, "!!"));
        assertEquals(new GeneralChatMessage(true, ""), GeneralChatMessage.resolve("! ", false, "!"));
    }

    @Test
    void ordinaryExclamationMarksAndDisabledPrefixRemainText() {
        assertEquals(new GeneralChatMessage(false, "hello!"), GeneralChatMessage.resolve("hello!", false, "!"));
        assertEquals(new GeneralChatMessage(false, "!hello"), GeneralChatMessage.resolve("!hello", false, null));
        assertEquals(new GeneralChatMessage(false, "hello"), GeneralChatMessage.resolve("hello", false, ""));
    }
}
