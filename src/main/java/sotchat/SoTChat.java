package sotchat;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sotchat.network.GroupActionPayload;
import sotchat.network.GroupDetailsPayload;
import sotchat.network.GroupsSnapshotPayload;
import sotchat.network.HelloPayload;
import sotchat.network.MessengerActionPayload;
import sotchat.network.MessengerDialogsPayload;
import sotchat.network.MessengerEventPayload;
import sotchat.network.MessengerHistoryPayload;
import sotchat.network.OpenGroupsGuiPayload;
import sotchat.network.OpenMessengerPayload;
import sotchat.network.TabChatSendPayload;
import sotchat.network.TabMessagePayload;
import sotchat.network.TabsSyncPayload;
import sotchat.network.VoiceDataPayload;
import sotchat.network.VoiceRequestPayload;
import sotchat.network.VoiceSendPayload;
import sotchat.network.WelcomePayload;

public final class SoTChat implements ModInitializer {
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
    }
}
