package dmmessenger.client;

import com.mojang.blaze3d.platform.InputConstants;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.network.ClientTransport;
import dmmessenger.client.ui.GroupsScreen;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.client.ui.ModText;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.OpenGroupsGuiPayload;
import dmmessenger.network.OpenMessengerPayload;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceAvailabilityPayload;
import dmmessenger.network.VoiceDataPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import dmmessenger.network.CustomPacketPayload;
import dmmessenger.client.platform.ClientPlatform;

public final class DMMessengerClient {
    public static final String KEY_CATEGORY = "key.category.dm_messenger.messenger";
    private static ClientPlatform platform;

    public static ClientPlatform platform() { return platform; }
    private static KeyMapping messengerKey;

    public static void initialize(ClientPlatform hooks) {
        platform = java.util.Objects.requireNonNull(hooks);
        ClientHudSettings.initialize(hooks);
        ClientCreatorStore.initialize(hooks);
        ClientTransport.initialize(hooks, DMMessengerClient::receive, DMMessengerClient::reset);
        ClientFallbackMessenger.initialize(hooks);
        LiveVoiceClientController.initialize(hooks);
        hooks.modifyGameMessage(ModText::localizeChatMessage);
        messengerKey = hooks.registerKeyBinding(new KeyMapping(
                "key.dmmessenger.messenger",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_M,
                DMMessengerClient.KEY_CATEGORY
        ));

        hooks.onTick(client -> {
            ClientCallStore.tick(client);
            while (messengerKey.consumeClick()) {
                if (client.player != null && client.screen == null
                        && (ClientTransport.canSend(MessengerActionPayload.ID) || ClientFallbackMessenger.active())) {
                    ClientTransport.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                    client.setScreen(new MessengerScreen());
                }
            }
        });
    }

    private static void receive(CustomPacketPayload payload, Minecraft client) {
        if (payload instanceof TabsSyncPayload value) ClientTabStore.get().setTabs(value.tabs());
        else if (payload instanceof TabMessagePayload value) ClientTabStore.get().onTabMessage(value.tabId(), value.message());
        else if (payload instanceof OpenGroupsGuiPayload) client.setScreen(new GroupsScreen());
        else if (payload instanceof GroupsSnapshotPayload value) ClientGroupsStore.get().onSnapshot(value);
        else if (payload instanceof GroupDetailsPayload value) ClientGroupsStore.get().onDetails(value);
        else if (payload instanceof OpenMessengerPayload value) {
                if (!value.initialPeerUuid().isEmpty()) {
                    ClientMessengerStore.get().selectPeer(value.initialPeerUuid(), value.initialPeerName());
                }
                client.setScreen(new MessengerScreen());
        }
        else if (payload instanceof MessengerDialogsPayload value) ClientMessengerStore.get().onDialogs(value);
        else if (payload instanceof MessengerHistoryPayload value) ClientMessengerStore.get().onHistory(value);
        else if (payload instanceof MessengerEventPayload value) ClientMessengerStore.get().onEvent(value);
        else if (payload instanceof VoiceAvailabilityPayload value) {
                ClientVoiceAvailabilityStore.get().update(value.availability());
                if (client.screen instanceof MessengerScreen screen) screen.onVoiceAvailabilityChanged();
        }
        else if (payload instanceof VoiceDataPayload value) VoiceAudioEngine.get().receiveVoice(value.voiceId(), value.audioData());
    }

    private static void reset() {
        ClientFallbackMessenger.reset();
        ClientCallStore.reset();
        ClientTabStore.get().reset();
        ClientGroupsStore.get().reset();
        ClientMessengerStore.get().reset();
        ClientVoiceAvailabilityStore.get().reset();
        VoiceAudioEngine.get().reset();
    }
}
