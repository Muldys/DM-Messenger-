package dmmessenger.forge.client;

import dmmessenger.client.DMMessengerClient;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.forge.ForgeNetwork;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.SystemMessageReceivedEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class ForgeClientPlatform implements ClientPlatform {
    @Override public boolean externalVoiceClientInstalled() {
        return net.minecraftforge.fml.ModList.get().isLoaded("plasmovoice")
                || net.minecraftforge.fml.ModList.get().isLoaded("voicechat");
    }
    private final IEventBus modBus;
    private ClientPlayNetworkHandler connection;

    private ForgeClientPlatform(IEventBus modBus) { this.modBus = modBus; }

    public static void initialize(IEventBus modBus) { DMMessengerClient.initialize(new ForgeClientPlatform(modBus)); }

    @Override public <T extends CustomPayload> void registerPayload(CustomPayload.Id<T> id, PacketCodec<RegistryByteBuf, T> codec) {
        ForgeNetwork.registerPayload(id, codec);
    }
    @Override public <T extends CustomPayload> void registerReceiver(CustomPayload.Id<T> id, BiConsumer<T, ClientPlayNetworkHandler> receiver) {
        ForgeNetwork.registerClientReceiver(id, (payload, channel) -> {
            ClientPlayNetworkHandler current = connection;
            if (current != null && current.getConnection() == channel && current == MinecraftClient.getInstance().getNetworkHandler())
                receiver.accept(payload, current);
        });
    }
    @Override public void onJoin(Consumer<ClientPlayNetworkHandler> callback) {
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            ClientPlayNetworkHandler handler = MinecraftClient.getInstance().getNetworkHandler();
            if (handler == null || handler.getConnection() != event.getConnection()) return;
            connection = handler;
            callback.accept(handler);
        });
    }
    @Override public void onDisconnect(Consumer<ClientPlayNetworkHandler> callback) {
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            ClientPlayNetworkHandler previous = connection;
            if (previous == null || previous.getConnection() != event.getConnection()) return;
            callback.accept(previous);
            connection = null;
        });
    }
    @Override public void onTick(Consumer<MinecraftClient> callback) {
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent.Post event) -> callback.accept(MinecraftClient.getInstance()));
    }
    @Override public boolean canSend(CustomPayload.Id<?> id) {
        return connection != null && connection == MinecraftClient.getInstance().getNetworkHandler()
                && ForgeNetwork.canSend(connection.getConnection(), id);
    }
    @Override public void send(ClientPlayNetworkHandler handler, CustomPayload payload) {
        if (handler == connection && handler == MinecraftClient.getInstance().getNetworkHandler())
            ForgeNetwork.send(handler.getConnection(), payload);
    }
    @Override public KeyBinding registerKeyBinding(KeyBinding key) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key));
        return key;
    }
    @Override public void modifyGameMessage(UnaryOperator<Text> modifier) {
        MinecraftForge.EVENT_BUS.addListener((SystemMessageReceivedEvent event) -> event.setMessage(modifier.apply(event.getMessage())));
    }
    @Override public Path configDirectory() { return FMLPaths.CONFIGDIR.get(); }
}
