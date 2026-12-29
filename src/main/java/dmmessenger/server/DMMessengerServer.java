package dmmessenger.server;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import dmmessenger.DMMessenger;
import dmmessenger.config.ConfigPaths;
import dmmessenger.network.*;
import dmmessenger.platform.fabric.FabricServerPlatform;
import dmmessenger.security.PacketIngressGuard;

public final class DMMessengerServer implements DedicatedServerModInitializer {
    private final ServerController controller = new ServerController();

    @Override
    public void onInitializeServer() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (!FabricLoader.getInstance().isModLoaded("luckperms"))
                throw new IllegalStateException("DM Messenger: установите серверный LuckPerms для вашей версии Fabric");
            if (!controller.start(server, ConfigPaths.serverDirectory(FabricLoader.getInstance().getConfigDir()),
                    new FabricServerPlatform())) return;
            ServerRuntime started = controller.runtime();
            FabricPacketIngress.activate(new PacketIngressGuard(started.requestGuard(), started::securityOptions));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            FabricPacketIngress.close();
            controller.stop();
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> controller.registerCommands(dispatcher));
        ServerTickEvents.END_SERVER_TICK.register(server -> controller.tick());
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) ->
                controller.onChat(sender, message.decoratedContent().getString()));
        ServerPlayNetworking.registerGlobalReceiver(HelloPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(TabChatSendPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(GroupActionPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(MessengerActionPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(VoiceSendPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(VoiceRequestPayload.ID, (payload, context) ->
                controller.receive(context.player(), payload));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> controller.join(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> controller.disconnect(handler.player.getUUID()));
        DMMessenger.LOGGER.info("DM Messenger: адаптер Fabric зарегистрирован; протокол {}", HelloPayload.PROTOCOL);
    }
}
