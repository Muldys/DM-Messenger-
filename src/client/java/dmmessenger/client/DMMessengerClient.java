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
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import dmmessenger.client.platform.ClientPlatform;

public final class DMMessengerClient {
    public static final KeyMapping.Category KEY_CATEGORY = KeyMapping.Category.register(net.minecraft.resources.Identifier.fromNamespaceAndPath("dm_messenger", "messenger"));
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
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_M,
                DMMessengerClient.KEY_CATEGORY
        ));

        hooks.onTick(client -> {
            ClientCallStore.tick(client);
            while (messengerKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null
                        && (ClientTransport.canSend(MessengerActionPayload.ID) || ClientFallbackMessenger.active())) {
                    ClientTransport.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                    client.gui.setScreen(new MessengerScreen());
                }
            }
        });
    }

    private static void receive(CustomPacketPayload payload, Minecraft client) {
        switch (payload) {
            case TabsSyncPayload value -> ClientTabStore.get().setTabs(value.tabs());
            case TabMessagePayload value -> ClientTabStore.get().onTabMessage(value.tabId(), value.message());
            case OpenGroupsGuiPayload ignored -> client.gui.setScreen(new GroupsScreen());
            case GroupsSnapshotPayload value -> ClientGroupsStore.get().onSnapshot(value);
            case GroupDetailsPayload value -> ClientGroupsStore.get().onDetails(value);
            case OpenMessengerPayload value -> {
                if (!value.initialPeerUuid().isEmpty()) {
                    ClientMessengerStore.get().selectPeer(value.initialPeerUuid(), value.initialPeerName());
                }
                client.gui.setScreen(new MessengerScreen());
            }
            case MessengerDialogsPayload value -> ClientMessengerStore.get().onDialogs(value);
            case MessengerHistoryPayload value -> ClientMessengerStore.get().onHistory(value);
            case MessengerEventPayload value -> ClientMessengerStore.get().onEvent(value);
            case VoiceAvailabilityPayload value -> {
                ClientVoiceAvailabilityStore.get().update(value.availability());
                if (client.gui.screen() instanceof MessengerScreen screen) screen.onVoiceAvailabilityChanged();
            }
            case VoiceDataPayload value -> VoiceAudioEngine.get().receiveVoice(value.voiceId(), value.audioData());
            default -> { }
        }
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
