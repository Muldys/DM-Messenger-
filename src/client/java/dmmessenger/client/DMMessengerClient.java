package dmmessenger.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import dmmessenger.DMMessenger;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.ui.GroupsScreen;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.client.ui.ModText;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.HelloPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.OpenGroupsGuiPayload;
import dmmessenger.network.OpenMessengerPayload;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceDataPayload;
import dmmessenger.network.WelcomePayload;

public final class DMMessengerClient implements ClientModInitializer {
    private static KeyBinding messengerKey;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> ModText.localizeChatMessage(message));
        messengerKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.dmmessenger.messenger",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_M,
                "category.dmmessenger"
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
                DMMessenger.LOGGER.info("Соединение DM Messenger согласовано; возможности: {}", payload.capabilities());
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
        ClientPlayNetworking.registerGlobalReceiver(VoiceDataPayload.ID, (payload, context) -> {
                var sourcePlayer = context.player();
                context.client().execute(() -> {
                    if (context.client().player != sourcePlayer) return;
                    VoiceAudioEngine.get().receiveVoice(payload.voiceId(), payload.audioData());
                });
        });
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
