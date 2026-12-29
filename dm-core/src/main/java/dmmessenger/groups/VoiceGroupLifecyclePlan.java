package dmmessenger.groups;

import java.util.List;
import java.util.UUID;

/** Re-evaluates an asynchronous ownership write against the current ordered voice roster. */
public record VoiceGroupLifecyclePlan(boolean needed, UUID replacement) {
    public static VoiceGroupLifecyclePlan afterOwnershipWrite(UUID owner, List<UUID> currentVoiceJoinOrder) {
        if (currentVoiceJoinOrder.contains(owner)) return new VoiceGroupLifecyclePlan(false, null);
        return new VoiceGroupLifecyclePlan(true, currentVoiceJoinOrder.isEmpty() ? null : currentVoiceJoinOrder.getFirst());
    }
}
