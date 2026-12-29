package dmmessenger.voice;

import dmmessenger.groups.GroupVoiceMode;
import dmmessenger.voice.call.VoiceConversation;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GroupVoiceModeRoutingTest {
    @Test void allThreeModesKeepRoomAudioGlobalAndUseProximityOnlyForOutsideAudio() {
        for (var mode : GroupVoiceMode.values()) {
            var router = new LiveVoiceRouter(32, true);
            var a = session("world", 0); var b = session("nether", 1000); var outsider = session("world", 5);
            var far = session("world", 1000);
            for (var s : List.of(a,b,outsider,far)) router.connect(s);
            UUID room = UUID.randomUUID();
            router.publishConversations(List.of(group(room, mode, a,b)));
            var fromGroup = router.route(frame(a));
            assertTrue(fromGroup.recipients().contains(b), "Room members hear each other across worlds");
            assertEquals(mode == GroupVoiceMode.OPEN, fromGroup.recipients().contains(outsider));
            assertFalse(fromGroup.recipients().contains(far));
            assertEquals(mode != GroupVoiceMode.ISOLATED, router.route(frame(outsider)).recipients().contains(a));
            assertFalse(router.route(frame(outsider)).recipients().contains(b), "Outside voice stays spatial");
            assertNull(router.deliveryScope(fromGroup, outsider.playerId()));
            assertEquals(router.audioScope(room), router.deliveryScope(fromGroup, b.playerId()));
        }
    }
    @Test void changingModeInvalidatesQueuedOutsideAudio() {
        var router = new LiveVoiceRouter(32, true);
        var a = session("world", 0); var outsider = session("world", 1);
        router.connect(a); router.connect(outsider); UUID id = UUID.randomUUID();
        router.publishConversations(List.of(group(id, GroupVoiceMode.OPEN, a)));
        var route = router.route(frame(a)); assertTrue(router.canDeliver(route, outsider));
        UUID oldScope = router.audioScope(id);
        router.publishConversations(List.of(group(id, GroupVoiceMode.ISOLATED, a)));
        assertFalse(router.canDeliver(route, outsider)); assertNotEquals(oldScope, router.audioScope(id));
    }
    private static LiveVoiceSession session(String world, double x) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), world, x,0,0,true,true,false,false);
    }
    private static LiveVoiceFrame frame(LiveVoiceSession s) { return new LiveVoiceFrame(s.playerId(),s.sessionId(),1,32,new byte[]{1}); }
    private static VoiceConversation group(UUID id, GroupVoiceMode mode, LiveVoiceSession... members) {
        var map = new HashMap<UUID,VoiceConversation.Participant>();
        for (var s : members) map.put(s.playerId(),new VoiceConversation.Participant(s.playerId(),s.sessionId(),true,true));
        return new VoiceConversation(id,VoiceConversation.Kind.GROUP,7,map,"",mode);
    }
}
