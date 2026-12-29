package dmmessenger.chat;

import dmmessenger.creators.CreatorProfile;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ChatRouterCreatorPresentationTest {
    @Test void privateChatShowsLiveAfterTheOtherPlayersNameAndPreservesBody() {
        var profile = new CreatorProfile(UUID.randomUUID(), "RealSteve", null,
                "https://www.youtube.com/@steve", "", true, false);
        Component result = ChatRouter.buildPrivateLine(false, "Display", "RealSteve", Component.literal("hello"), profile);
        assertEquals("[Display ● LIVE > я] hello", result.getString());
    }

    @Test void ordinaryPrivateChatDoesNotAcquireCreatorDecoration() {
        assertEquals("[я > Display] hello", ChatRouter.buildPrivateLine(true, "Display", "RealSteve",
                Component.literal("hello"), null).getString());
    }
}
