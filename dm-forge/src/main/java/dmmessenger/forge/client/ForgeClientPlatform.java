package dmmessenger.forge.client;

import dmmessenger.client.DMMessengerClient;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.forge.ForgeNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.SystemMessageReceivedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class ForgeClientPlatform implements ClientPlatform {
    @Override public boolean externalVoiceClientInstalled() {
        return net.minecraftforge.fml.ModList.isLoaded("plasmovoice")
                || net.minecraftforge.fml.ModList.isLoaded("voicechat");
    }
    private ClientPacketListener connection;

    private ForgeClientPlatform() { }

    public static void initialize() { DMMessengerClient.initialize(new ForgeClientPlatform()); }

    @Override public <T extends CustomPacketPayload> void registerPayload(CustomPacketPayload.Type<T> id, StreamCodec<RegistryFriendlyByteBuf, T> codec) {
        ForgeNetwork.registerPayload(id, codec);
    }
    @Override public <T extends CustomPacketPayload> void registerReceiver(CustomPacketPayload.Type<T> id, BiConsumer<T, ClientPacketListener> receiver) {
        ForgeNetwork.registerClientReceiver(id, (payload, channel) -> {
            ClientPacketListener current = connection;
            if (current != null && current.getConnection() == channel && current == Minecraft.getInstance().getConnection())
                receiver.accept(payload, current);
        });
    }
    @Override public void onJoin(Consumer<ClientPacketListener> callback) {
        ClientPlayerNetworkEvent.LoggingIn.BUS.addListener(event -> {
            ClientPacketListener handler = Minecraft.getInstance().getConnection();
            if (handler == null || handler.getConnection() != event.getConnection()) return;
            connection = handler;
            callback.accept(handler);
        });
    }
    @Override public void onDisconnect(Consumer<ClientPacketListener> callback) {
        ClientPlayerNetworkEvent.LoggingOut.BUS.addListener(event -> {
            ClientPacketListener previous = connection;
            if (previous == null || previous.getConnection() != event.getConnection()) return;
            callback.accept(previous);
            connection = null;
        });
    }
    @Override public void onTick(Consumer<Minecraft> callback) {
        TickEvent.ClientTickEvent.Post.BUS.addListener(event -> callback.accept(Minecraft.getInstance()));
    }
    @Override public boolean canSend(CustomPacketPayload.Type<?> id) {
        return connection != null && connection == Minecraft.getInstance().getConnection()
                && ForgeNetwork.canSend(connection.getConnection(), id);
    }
    @Override public void send(ClientPacketListener handler, CustomPacketPayload payload) {
        if (handler == connection && handler == Minecraft.getInstance().getConnection())
            ForgeNetwork.send(handler.getConnection(), payload);
    }
    @Override public void sendVoiceControl(ClientPacketListener handler, CustomPacketPayload payload) {
        if (handler == connection && handler == Minecraft.getInstance().getConnection())
            ForgeNetwork.sendVoiceControl(handler.getConnection(), payload);
    }
    @Override public KeyMapping registerKeyBinding(KeyMapping key) {
        RegisterKeyMappingsEvent.BUS.addListener(event -> event.register(key));
        return key;
    }
    @Override public void modifyGameMessage(UnaryOperator<Component> modifier) {
        SystemMessageReceivedEvent.BUS.addListener(event -> {
            event.setMessage(modifier.apply(event.getMessage()));
        });
    }
    @Override public Path configDirectory() { return FMLPaths.CONFIGDIR.get(); }
}
