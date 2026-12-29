package dmmessenger.groups;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class VoiceGroupLifecyclePlanTest {
    @Test void delayedOwnershipTransferUsesTheRosterAtCompletionWhenItsCandidateHasAlreadyLeft() {
        UUID candidate=UUID.randomUUID(), next=UUID.randomUUID();
        var roster=new AtomicReference<>(List.of(candidate,next));
        var database=new CompletableFuture<UUID>();
        var decision=database.thenApply(owner->VoiceGroupLifecyclePlan.afterOwnershipWrite(owner,roster.get()));
        roster.set(List.of(next)); database.complete(candidate);
        assertTrue(decision.join().needed()); assertEquals(next,decision.join().replacement());
    }
    @Test void lastDepartureDuringAnOwnershipWriteStillDeletesTheEmptyRoomAfterCompletion() {
        UUID candidate=UUID.randomUUID();
        var roster=new AtomicReference<>(List.of(candidate));
        var database=new CompletableFuture<UUID>();
        var decision=database.thenApply(owner->VoiceGroupLifecyclePlan.afterOwnershipWrite(owner,roster.get()));
        roster.set(List.of()); database.complete(candidate);
        assertTrue(decision.join().needed()); assertNull(decision.join().replacement());
    }
}
