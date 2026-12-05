package dmmessenger;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dmmessenger.network.GroupActionPayload;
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

public final class DMMessenger implements ModInitializer {
    public static final String ID = "dm_messenger";
    public static final String MOD_ID = ID;
    public static final Logger LOGGER = LoggerFactory.getLogger(ID);

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(HelloPayload.ID, HelloPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(TabChatSendPayload.ID, TabChatSendPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(GroupActionPayload.ID, GroupActionPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(MessengerActionPayload.ID, MessengerActionPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(VoiceSendPayload.ID, VoiceSendPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(VoiceRequestPayload.ID, VoiceRequestPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(WelcomePayload.ID, WelcomePayload.CODEC);
        PayloadTypeRegistry.playS2C().register(TabsSyncPayload.ID, TabsSyncPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(TabMessagePayload.ID, TabMessagePayload.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenGroupsGuiPayload.ID, OpenGroupsGuiPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(GroupsSnapshotPayload.ID, GroupsSnapshotPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(GroupDetailsPayload.ID, GroupDetailsPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenMessengerPayload.ID, OpenMessengerPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(MessengerDialogsPayload.ID, MessengerDialogsPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(MessengerHistoryPayload.ID, MessengerHistoryPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(MessengerEventPayload.ID, MessengerEventPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(VoiceDataPayload.ID, VoiceDataPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(VoiceAvailabilityPayload.ID, VoiceAvailabilityPayload.CODEC);
    }
}
