package dmmessenger.client;

import dmmessenger.client.ClientGroupsStore.VoiceAvailability;
import dmmessenger.messenger.VoiceRoutingPolicy;
import dmmessenger.protocol.Messages;

public final class ClientVoiceAvailabilityStore {
    private static final ClientVoiceAvailabilityStore INSTANCE = new ClientVoiceAvailabilityStore();

    private Messages.VoiceAvailability availability;

    ClientVoiceAvailabilityStore() { }

    public static ClientVoiceAvailabilityStore get() { return INSTANCE; }

    public void update(Messages.VoiceAvailability availability) { this.availability = availability; }

    public void reset() { availability = null; }

    public VoiceAvailability channelAvailability(String dialogId, boolean generalVoiceGlobal, boolean supported) {
        if (!VoiceRoutingPolicy.isChannelTarget(dialogId)) return VoiceAvailability.ALLOWED;
        if (availability == null) return supported ? VoiceAvailability.UNKNOWN : VoiceAvailability.ALLOWED;
        boolean enabled = switch (dialogId) {
            case "general" -> generalVoiceGlobal ? availability.global() : availability.local();
            case "general:local" -> availability.local();
            case "general:global" -> availability.global();
            case "admin" -> availability.admin();
            default -> availability.groups();
        };
        return enabled ? VoiceAvailability.ALLOWED : VoiceAvailability.DISABLED;
    }
}
