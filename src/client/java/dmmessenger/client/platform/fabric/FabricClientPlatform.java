package dmmessenger.client.platform.fabric;

import dmmessenger.client.platform.ClientPlatform;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class FabricClientPlatform implements ClientPlatform {
    private ClientPacketListener connection;
    private PacketSender sender;
    @Override public <T extends CustomPacketPayload> void registerPayload(CustomPacketPayload.Type<T> id, StreamCodec<RegistryFriendlyByteBuf, T> codec) {
        PayloadTypeRegistry.serverboundPlay().register(id, codec);
        PayloadTypeRegistry.clientboundPlay().register(id, codec);
    }
    @Override public <T extends CustomPacketPayload> void registerReceiver(CustomPacketPayload.Type<T> id, BiConsumer<T, ClientPacketListener> receiver) {
        ClientPlayNetworking.registerGlobalReceiver(id, (payload, context) -> {
            if (sender == context.responseSender() && connection == context.client().getConnection())
                receiver.accept(payload, connection);
        });
    }
    @Override public void onJoin(Consumer<ClientPacketListener> callback) {
        ClientPlayConnectionEvents.JOIN.register((handler, responseSender, client) -> {
            connection = handler;
            sender = responseSender;
            callback.accept(handler);
        });
    }
    @Override public void onDisconnect(Consumer<ClientPacketListener> callback) {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            if (connection != handler) return;
            callback.accept(handler);
            connection = null;
            sender = null;
        }));
    }
    @Override public void onTick(Consumer<Minecraft> callback) { ClientTickEvents.END_CLIENT_TICK.register(callback::accept); }
    @Override public boolean canSend(CustomPacketPayload.Type<?> id) { return ClientPlayNetworking.canSend(id); }
    @Override public void send(ClientPacketListener connection, CustomPacketPayload payload) {
        if (connection == this.connection && connection == Minecraft.getInstance().getConnection() && sender != null)
            sender.sendPacket(payload);
    }
    @Override public KeyMapping registerKeyBinding(KeyMapping key) { return KeyMappingHelper.registerKeyMapping(key); }
    @Override public void modifyGameMessage(UnaryOperator<Component> modifier) {
        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> modifier.apply(message));
    }
    @Override public Path configDirectory() { return FabricLoader.getInstance().getConfigDir(); }
    @Override public boolean externalVoiceClientInstalled() {
        return FabricLoader.getInstance().isModLoaded("plasmovoice") || FabricLoader.getInstance().isModLoaded("voicechat");
    }
}
