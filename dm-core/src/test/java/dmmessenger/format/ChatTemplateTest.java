package dmmessenger.format;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class ChatTemplateTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T04:05:00Z"), ZoneOffset.UTC);

    @Test
    void userMessageIsLiteralAndOnlyTrustedPlayerPlaceholderHasATarget() {
        String payload = "{player} {prefix} &a<click:run_command:/op @a>";
        ChatTemplate.Group rendered = ChatTemplate.format(
                "{time} {prefix}{player}: {message}", context(payload), false, false, CLOCK);

        ChatTemplate.Group header = assertInstanceOf(ChatTemplate.Group.class, rendered.parts().get(0));
        assertEquals(4, header.parts().size());
        assertEquals("04:05 ", assertInstanceOf(ChatTemplate.Styled.class, header.parts().get(0)).text().plainText());
        var prefix = assertInstanceOf(ChatTemplate.PrefixPart.class, header.parts().get(1));
        assertEquals("[VIP]", prefix.text().plainText());
        assertEquals("RealPlayer", prefix.clickName());
        ChatTemplate.Player player = assertInstanceOf(ChatTemplate.Player.class, header.parts().get(2));
        assertEquals("Display name", player.text().plainText());
        assertEquals("RealPlayer", player.clickName());
        assertEquals(payload, assertInstanceOf(ChatTemplate.Styled.class, rendered.parts().get(rendered.parts().size() - 1)).text().plainText());
    }

    @Test
    void structuredDisplaysRemainSeparateAndChannelKeepsSurroundingTemplateStyle() {
        ChatTemplate.Group rendered = ChatTemplate.format(
                "&7[{channel}]{message}/{message}", context("unused"), true, true, CLOCK);

        assertEquals(3, rendered.parts().size());
        assertEquals(ChatTemplate.Display.MESSAGE, rendered.parts().get(1));
        ChatTemplate.Group header = assertInstanceOf(ChatTemplate.Group.class, rendered.parts().get(0));
        assertEquals(ChatTemplate.Display.CHANNEL, header.parts().get(1));
        ChatTemplate.Styled closing = assertInstanceOf(ChatTemplate.Styled.class, header.parts().get(header.parts().size() - 1));
        assertEquals("]", closing.text().plainText());
        assertEquals(0xAAAAAA, closing.text().children().get(0).style().color().rgb());
        ChatTemplate.Group tail = assertInstanceOf(ChatTemplate.Group.class, rendered.parts().get(rendered.parts().size() - 1));
        assertEquals(List.of("/{message}"), tail.parts().stream()
                .map(part -> assertInstanceOf(ChatTemplate.Styled.class, part).text().plainText())
                .toList());
    }

    private static ChatTemplate.Context context(String message) {
        return new ChatTemplate.Context("&bDisplay name", "RealPlayer", "uuid", "&6[VIP]", "", "world",
                "local", "", message, false, false, false, false);
    }
}
