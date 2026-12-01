package sotchat.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import sotchat.SoTChat;
import sotchat.client.audio.VoiceAudioEngine;
import sotchat.client.ui.GroupsScreen;
import sotchat.client.ui.MessengerScreen;
import sotchat.network.GroupDetailsPayload;
import sotchat.network.GroupsSnapshotPayload;
import sotchat.network.HelloPayload;
import sotchat.network.MessengerActionPayload;
import sotchat.network.MessengerDialogsPayload;
import sotchat.network.MessengerEventPayload;
import sotchat.network.MessengerHistoryPayload;
import sotchat.network.OpenGroupsGuiPayload;
import sotchat.network.OpenMessengerPayload;
import sotchat.network.TabMessagePayload;
import sotchat.network.TabsSyncPayload;
import sotchat.network.VoiceDataPayload;
import sotchat.network.WelcomePayload;

public final class SoTChatClient implements ClientModInitializer {
    private static KeyBinding messengerKey;

    @Override
    public void onInitializeClient() {
        messengerKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.sotchat.messenger",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_M,
                "category.dm_messenger"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (messengerKey.wasPressed()) {
                if (client.player != null && client.currentScreen == null) {
                    if (ClientPlayNetworking.canSend(MessengerActionPayload.ID)) {
                        ClientPlayNetworking.send(new MessengerActionPayload("LOAD_DIALOGS", "", 0L, ""));
                    }
                    client.setScreen(new MessengerScreen());
                }
            }
        });

        ClientPlayNetworking.registerGlobalReceiver(WelcomePayload.ID, (payload, context) -> {
            if (payload.protocol() == HelloPayload.PROTOCOL) {
                SoTChat.LOGGER.info("Соединение DM Messenger согласовано; возможности: {}", payload.capabilities());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(TabsSyncPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientTabStore.get().setTabs(payload.tabs())));
        ClientPlayNetworking.registerGlobalReceiver(TabMessagePayload.ID, (payload, context) ->
                context.client().execute(() -> ClientTabStore.get().onTabMessage(payload.tabId(), payload.message())));
        ClientPlayNetworking.registerGlobalReceiver(OpenGroupsGuiPayload.ID, (payload, context) ->
                context.client().execute(() -> context.client().setScreen(new GroupsScreen())));
        ClientPlayNetworking.registerGlobalReceiver(GroupsSnapshotPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientGroupsStore.get().onSnapshot(payload)));
        ClientPlayNetworking.registerGlobalReceiver(GroupDetailsPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientGroupsStore.get().onDetails(payload)));
        ClientPlayNetworking.registerGlobalReceiver(OpenMessengerPayload.ID, (payload, context) ->
                context.client().execute(() -> {
                    if (!payload.initialPeerUuid().isEmpty()) {
                        ClientMessengerStore.get().selectPeer(payload.initialPeerUuid(), payload.initialPeerName());
                    }
                    context.client().setScreen(new MessengerScreen());
                }));
        ClientPlayNetworking.registerGlobalReceiver(MessengerDialogsPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientMessengerStore.get().onDialogs(payload)));
        ClientPlayNetworking.registerGlobalReceiver(MessengerHistoryPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientMessengerStore.get().onHistory(payload)));
        ClientPlayNetworking.registerGlobalReceiver(MessengerEventPayload.ID, (payload, context) ->
                context.client().execute(() -> ClientMessengerStore.get().onEvent(payload)));
        ClientPlayNetworking.registerGlobalReceiver(VoiceDataPayload.ID, (payload, context) ->
                context.client().execute(() -> {
                    VoiceAudioEngine.get().cacheVoice(payload.voiceId(), payload.audioData());
                    VoiceAudioEngine.get().play(payload.voiceId(), payload.audioData());
                }));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            ClientTabStore.get().reset();
            ClientGroupsStore.get().reset();
            ClientMessengerStore.get().reset();
            VoiceAudioEngine.get().reset();
            if (ClientPlayNetworking.canSend(HelloPayload.ID)) {
                ClientPlayNetworking.send(new HelloPayload(
                        HelloPayload.PROTOCOL, HelloPayload.SUPPORTED_CAPABILITIES));
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientTabStore.get().reset();
            ClientGroupsStore.get().reset();
            ClientMessengerStore.get().reset();
            VoiceAudioEngine.get().reset();
        });
    }
}
