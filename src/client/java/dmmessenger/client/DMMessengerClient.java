package dmmessenger.client;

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
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.packet.CustomPayload;
import org.lwjgl.glfw.GLFW;

public final class DMMessengerClient implements ClientModInitializer {
    private static KeyBinding messengerKey;

    @Override
    public void onInitializeClient() {
        ClientTransport.initialize(DMMessengerClient::receive, DMMessengerClient::reset);
        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> ModText.localizeChatMessage(message));
        messengerKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.dmmessenger.messenger",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_M,
                "category.dmmessenger"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (messengerKey.wasPressed()) {
                if (client.player != null && client.currentScreen == null
                        && ClientTransport.canSend(MessengerActionPayload.ID)) {
                    ClientTransport.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                    client.setScreen(new MessengerScreen());
                }
            }
        });
    }

    private static void receive(CustomPayload payload, MinecraftClient client) {
        switch (payload) {
            case TabsSyncPayload value -> ClientTabStore.get().setTabs(value.tabs());
            case TabMessagePayload value -> ClientTabStore.get().onTabMessage(value.tabId(), value.message());
            case OpenGroupsGuiPayload ignored -> client.setScreen(new GroupsScreen());
            case GroupsSnapshotPayload value -> ClientGroupsStore.get().onSnapshot(value);
            case GroupDetailsPayload value -> ClientGroupsStore.get().onDetails(value);
            case OpenMessengerPayload value -> {
                if (!value.initialPeerUuid().isEmpty()) {
                    ClientMessengerStore.get().selectPeer(value.initialPeerUuid(), value.initialPeerName());
                }
                client.setScreen(new MessengerScreen());
            }
            case MessengerDialogsPayload value -> ClientMessengerStore.get().onDialogs(value);
            case MessengerHistoryPayload value -> ClientMessengerStore.get().onHistory(value);
            case MessengerEventPayload value -> ClientMessengerStore.get().onEvent(value);
            case VoiceAvailabilityPayload value -> {
                ClientVoiceAvailabilityStore.get().update(value.availability());
                if (client.currentScreen instanceof MessengerScreen screen) screen.onVoiceAvailabilityChanged();
            }
            case VoiceDataPayload value -> VoiceAudioEngine.get().receiveVoice(value.voiceId(), value.audioData());
            default -> { }
        }
    }

    private static void reset() {
        ClientTabStore.get().reset();
        ClientGroupsStore.get().reset();
        ClientMessengerStore.get().reset();
        ClientVoiceAvailabilityStore.get().reset();
        VoiceAudioEngine.get().reset();
    }
}
