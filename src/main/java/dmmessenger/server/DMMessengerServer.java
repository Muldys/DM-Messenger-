package dmmessenger.server;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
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
        registerReceiver(HelloPayload.ID);
        registerReceiver(TabChatSendPayload.ID);
        registerReceiver(GroupActionPayload.ID);
        registerReceiver(MessengerActionPayload.ID);
        registerReceiver(VoiceSendPayload.ID);
        registerReceiver(VoiceRequestPayload.ID);
        registerReceiver(VoiceFragmentPayload.ID);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> controller.join(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> controller.disconnect(handler.player));
        DMMessenger.LOGGER.info("DM Messenger: адаптер Fabric зарегистрирован; протокол {}", HelloPayload.PROTOCOL);
    }
    private <T extends CustomPacketPayload> void registerReceiver(CustomPacketPayload.Type<T> id) {
        ServerPlayNetworking.registerGlobalReceiver(id.id(), (server, player, handler, buffer, responseSender) -> {
            long admission = controller.packetAdmission(player);
            T payload;
            FabricPacketIngress.enter(player);
            try {
                FabricPacketIngress.beforeDecode(buffer.readableBytes());
                payload = PayloadRegistry.decode(id, buffer);
            } finally {
                FabricPacketIngress.exit();
            }
            server.execute(() -> {
                if (player.connection != handler || !handler.isAcceptingMessages()) return;
                if (!(payload instanceof HelloPayload) && !controller.packetStillAdmitted(player, admission)) return;
                if (payload instanceof HelloPayload value) controller.receive(player, value);
                else if (payload instanceof TabChatSendPayload value) controller.receive(player, value);
                else if (payload instanceof GroupActionPayload value) controller.receive(player, value);
                else if (payload instanceof MessengerActionPayload value) controller.receive(player, value);
                else if (payload instanceof VoiceSendPayload value) controller.receive(player, value);
                else if (payload instanceof VoiceRequestPayload value) controller.receive(player, value);
                else if (payload instanceof VoiceFragmentPayload value) controller.receive(player, value);
            });
        });
    }
}
