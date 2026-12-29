package dmmessenger.creators;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreatorRulesTest {
    @Test void acceptsOnlyRecognizedChannelShapesAndNormalizesHosts() {
        assertEquals("https://www.twitch.tv/example_user", CreatorRules.channelUrl(CreatorPlatform.TWITCH, "https://Twitch.TV/Example_User/"));
        assertEquals("https://www.twitch.tv/example_user", CreatorRules.channelUrl(CreatorPlatform.TWITCH, "https://www.twitch.tv:443/example_user"));
        for (String path : List.of("/@Example", "/@Дисонька", "/channel/UC" + "a".repeat(22), "/c/Example", "/user/Example"))
            assertEquals("https://www.youtube.com" + path, CreatorRules.channelUrl(CreatorPlatform.YOUTUBE, "https://m.youtube.com" + path));
    }

    @Test void rejectsDomainSpoofingUnsafeUrisAndLinksToVideos() {
        for (String url : List.of("http://twitch.tv/example", "https://twitch.tv.evil.test/example", "https://evil.twitch.tv/example",
                "https://twitch.tv@evil.test/example", "https://user@twitch.tv/example", "https://twitch.tv:444/example",
                "https://twitch.tv/example?x=1", "https://twitch.tv/example#test", "https://twitch.tv/directory", "https://twitch.tv/example/videos",
                "https://twitch.tv/%65xample", " https://twitch.tv/example", "https://twitch.tv/example\n", "https://twitch.tv/example\u202e"))
            assertEquals(CreatorException.Code.INVALID_URL, assertThrows(CreatorException.class,
                    () -> CreatorRules.channelUrl(CreatorPlatform.TWITCH, url)).code(), url);
        for (String url : List.of("https://youtu.be/abcd", "https://youtube.com/watch?v=abcd", "https://youtube.com/shorts/abcd",
                "https://youtube.com.evil.test/@Example", "https://youtube.com/@Example/../../watch", "https://youtube.com/", "https://youtube.com/@ab"))
            assertThrows(CreatorException.class, () -> CreatorRules.channelUrl(CreatorPlatform.YOUTUBE, url), url);
        assertThrows(CreatorException.class, () -> CreatorRules.channelUrl(CreatorPlatform.YOUTUBE, "https://twitch.tv/example"));
        assertThrows(CreatorException.class, () -> CreatorRules.channelUrl(CreatorPlatform.TWITCH, "https://youtube.com/@Example"));
    }

    @Test void prefixUsesVisibleCodePointsRatherThanFormattingLength() {
        String text = "<gradient:#680CC3:#D200FF>" + "☺".repeat(32) + "</gradient>";
        assertEquals(text, CreatorRules.prefix(text));
        assertEquals("😀".repeat(32), CreatorRules.prefix("😀".repeat(32)));
        assertNull(CreatorRules.prefix(null));
        for (String invalid : List.of("", " ", "x".repeat(33), "<red>" + "x".repeat(33) + "</red>", "&a", "§aPrefix", "a\nb", "\uD800", "x".repeat(2001)))
            assertEquals(CreatorException.Code.INVALID_PREFIX, assertThrows(CreatorException.class, () -> CreatorRules.prefix(invalid)).code());
    }

    @Test void liveStateCannotExistWithoutAnApprovedChannel() {
        var empty = new CreatorProfile(java.util.UUID.randomUUID(), "Example", null, "", "", true, true);
        assertFalse(empty.hasChannels()); assertFalse(empty.hasLive()); assertEquals(0, empty.liveColor());
        var both = new CreatorProfile(empty.playerUuid(), "Example", null, "https://www.youtube.com/@Example", "https://www.twitch.tv/example", true, true);
        assertTrue(both.hasChannels()); assertTrue(both.hasLive()); assertEquals(0x2F80ED, both.liveColor());
    }
}
