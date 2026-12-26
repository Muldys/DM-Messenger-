package dmmessenger.client.platform.fabric;

import dmmessenger.client.platform.ClientPlatform;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class FabricClientPlatform implements ClientPlatform {
    private ClientPlayNetworkHandler connection;
    private PacketSender sender;
    @Override public <T extends CustomPayload> void registerPayload(CustomPayload.Id<T> id, PacketCodec<RegistryByteBuf, T> codec) {
        PayloadTypeRegistry.playC2S().register(id, codec);
        PayloadTypeRegistry.playS2C().register(id, codec);
    }
    @Override public <T extends CustomPayload> void registerReceiver(CustomPayload.Id<T> id, BiConsumer<T, ClientPlayNetworkHandler> receiver) {
        ClientPlayNetworking.registerGlobalReceiver(id, (payload, context) -> {
            if (sender == context.responseSender() && connection == context.client().getNetworkHandler())
                receiver.accept(payload, connection);
        });
    }
    @Override public void onJoin(Consumer<ClientPlayNetworkHandler> callback) {
        ClientPlayConnectionEvents.JOIN.register((handler, responseSender, client) -> {
            connection = handler;
            sender = responseSender;
            callback.accept(handler);
        });
    }
    @Override public void onDisconnect(Consumer<ClientPlayNetworkHandler> callback) {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            if (connection != handler) return;
            callback.accept(handler);
            connection = null;
            sender = null;
        }));
    }
    @Override public void onTick(Consumer<MinecraftClient> callback) { ClientTickEvents.END_CLIENT_TICK.register(callback::accept); }
    @Override public boolean canSend(CustomPayload.Id<?> id) { return ClientPlayNetworking.canSend(id); }
    @Override public void send(ClientPlayNetworkHandler connection, CustomPayload payload) {
        if (connection == this.connection && connection == MinecraftClient.getInstance().getNetworkHandler() && sender != null)
            sender.sendPacket(payload);
    }
    @Override public KeyBinding registerKeyBinding(KeyBinding key) { return KeyBindingHelper.registerKeyBinding(key); }
    @Override public void modifyGameMessage(UnaryOperator<Text> modifier) {
        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> modifier.apply(message));
    }
    @Override public Path configDirectory() { return FabricLoader.getInstance().getConfigDir(); }
    @Override public boolean externalVoiceClientInstalled() {
        return FabricLoader.getInstance().isModLoaded("plasmovoice") || FabricLoader.getInstance().isModLoaded("voicechat");
    }
}
