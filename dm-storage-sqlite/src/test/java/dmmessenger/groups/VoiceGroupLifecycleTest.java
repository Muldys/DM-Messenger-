package dmmessenger.groups;

import dmmessenger.database.SqliteStore;
import dmmessenger.voice.call.CallSessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VoiceGroupLifecycleTest {
    @TempDir Path directory;
    @Test void ownershipFollowsVoiceJoinOrderRatherThanTextMembershipOrderAndLastLeaveDeletesOnlyItsHistory() {
        UUID owner=UUID.randomUUID(), earlyText=UUID.randomUUID(), earlyVoice=UUID.randomUUID();
        try (var db=new SqliteStore(directory.resolve("test.db"),5000,64); var groups=new GroupStore(db)) {
            db.initialize().join();
            long id=groups.createGroup(owner,"Owner","Voice","").join().details().id();
            long other=groups.createGroup(owner,"Owner","Keep","").join().details().id();
            assertTrue(groups.joinGroup(id,earlyText,"TextFirst","").join().ok());
            assertTrue(groups.joinGroup(id,earlyVoice,"VoiceFirst","").join().ok());
            var facts=List.of(access(owner),access(earlyText),access(earlyVoice));
            var service=new CallSessionService(()->0L,(a,b)->true);
            service.publish(facts,List.of(new CallSessionService.GroupAccess(id,true,Map.of(owner,CallSessionService.Role.OWNER,
                    earlyText,CallSessionService.Role.MEMBER,earlyVoice,CallSessionService.Role.MEMBER))));
            var sessions=new HashMap<UUID,UUID>(); for(var f:facts)sessions.put(f.playerId(),f.sessionId());
            service.joinGroup(earlyVoice,sessions.get(earlyVoice),id); service.joinGroup(earlyText,sessions.get(earlyText),id);
            service.joinGroup(owner,sessions.get(owner),id); service.leave(owner,sessions.get(owner));
            assertEquals(earlyVoice,service.groupJoinOrder(id).getFirst());
            assertTrue(groups.finishVoiceParticipation(id,owner,service.groupJoinOrder(id).getFirst()).join().ok());
            assertEquals(earlyVoice,groups.getGroupDetails(id).join().ownerUuid());
            assertTrue(groups.setVoiceMode(id,earlyVoice,GroupVoiceMode.OPEN).join().ok());
            assertEquals(GroupVoiceMode.OPEN,groups.getGroupDetails(id).join().voiceMode());
            db.submit(c->{try(var s=c.prepareStatement("INSERT INTO channel_messages(channel_type,channel_key,sub_type,sender_uuid,sender_name,body,created_at) VALUES('group',?,'',?,'Owner','history',1)")) {
                for(long target:new long[]{id,other}) {s.setString(1,Long.toString(target));s.setString(2,owner.toString());s.executeUpdate();}
            }return null;}).join();
            service.leave(earlyVoice,sessions.get(earlyVoice)); service.leave(earlyText,sessions.get(earlyText));
            assertTrue(service.groupJoinOrder(id).isEmpty());
            assertTrue(groups.finishVoiceParticipation(id,earlyVoice,null).join().ok());
            assertNull(groups.getGroupDetails(id).join()); assertNotNull(groups.getGroupDetails(other).join());
            assertEquals(1,db.submit(c->{try(var s=c.createStatement();var r=s.executeQuery("SELECT COUNT(*) FROM channel_messages")){r.next();return r.getInt(1);}}).join());
        }
    }
    private static CallSessionService.PlayerAccess access(UUID id) {return new CallSessionService.PlayerAccess(id,UUID.randomUUID(),true,true,true,true,false,false);}
}
