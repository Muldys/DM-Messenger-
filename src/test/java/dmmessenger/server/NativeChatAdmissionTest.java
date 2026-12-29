package dmmessenger.server;

import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.SignedMessageBody;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

class NativeChatAdmissionTest {
    @Test void identicalBodiesFromDifferentSubmissionsCannotReplaceEachOthersAuthorization() {
        var first = new SignedMessageBody("same input", Instant.EPOCH, 0, LastSeenMessages.EMPTY);
        var second = new SignedMessageBody("same input", Instant.EPOCH, 0, LastSeenMessages.EMPTY);
        assertEquals(first, second);
        var firstKey = new NativeChatBridge.BodyKey(first);
        var secondKey = new NativeChatBridge.BodyKey(second);
        var admissions = new HashMap<NativeChatBridge.BodyKey, Boolean>();
        admissions.put(firstKey, false);
        admissions.put(secondKey, true);
        assertEquals(2, admissions.size());
        assertEquals(false, admissions.remove(new NativeChatBridge.BodyKey(first)));
        assertEquals(true, admissions.remove(new NativeChatBridge.BodyKey(second)));
    }

    @Test void expiredBodyKeysDoNotMatchNewMessagesAndCanBeRemovedWithoutRetainingInput() {
        var body = new SignedMessageBody("input", Instant.EPOCH, 0, LastSeenMessages.EMPTY);
        var expired = new NativeChatBridge.BodyKey(body);
        var fresh = new NativeChatBridge.BodyKey(body);
        assertEquals(expired, fresh);
        expired.clear();
        assertNull(expired.get());
        assertNotEquals(expired, fresh);
        assertEquals(expired, expired);
    }
}
