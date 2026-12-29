package dmmessenger.platform.fabric;

import dmmessenger.DMMessenger;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.CreatorProfilePayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.HelloPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.OpenGroupsGuiPayload;
import dmmessenger.network.OpenMessengerPayload;
import dmmessenger.network.TabChatSendPayload;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceAvailabilityPayload;
import dmmessenger.network.VoiceDataPayload;
import dmmessenger.network.VoiceRequestPayload;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.network.WelcomePayload;

public final class FabricModInitializer implements ModInitializer {
    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(HelloPayload.ID, HelloPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(TabChatSendPayload.ID, TabChatSendPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(GroupActionPayload.ID, GroupActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(MessengerActionPayload.ID, MessengerActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(VoiceSendPayload.ID, VoiceSendPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(VoiceRequestPayload.ID, VoiceRequestPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(WelcomePayload.ID, WelcomePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(TabsSyncPayload.ID, TabsSyncPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(TabMessagePayload.ID, TabMessagePayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenGroupsGuiPayload.ID, OpenGroupsGuiPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(GroupsSnapshotPayload.ID, GroupsSnapshotPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(GroupDetailsPayload.ID, GroupDetailsPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenMessengerPayload.ID, OpenMessengerPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(MessengerDialogsPayload.ID, MessengerDialogsPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(MessengerHistoryPayload.ID, MessengerHistoryPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(MessengerEventPayload.ID, MessengerEventPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VoiceDataPayload.ID, VoiceDataPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(VoiceAvailabilityPayload.ID, VoiceAvailabilityPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(dmmessenger.network.HudPolicyPayload.ID, dmmessenger.network.HudPolicyPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(CreatorProfilePayload.ID, CreatorProfilePayload.CODEC);
    }
}
