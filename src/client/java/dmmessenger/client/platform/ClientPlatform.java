package dmmessenger.client.platform;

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

/** Loader hooks used by the shared client controller and transport. */
public interface ClientPlatform {
    <T extends CustomPayload> void registerPayload(CustomPayload.Id<T> id, PacketCodec<RegistryByteBuf, T> codec);
    <T extends CustomPayload> void registerReceiver(CustomPayload.Id<T> id, BiConsumer<T, ClientPlayNetworkHandler> receiver);
    void onJoin(Consumer<ClientPlayNetworkHandler> callback);
    void onDisconnect(Consumer<ClientPlayNetworkHandler> callback);
    void onTick(Consumer<MinecraftClient> callback);
    boolean canSend(CustomPayload.Id<?> id);
    void send(ClientPlayNetworkHandler connection, CustomPayload payload);
    KeyBinding registerKeyBinding(KeyBinding key);
    void modifyGameMessage(UnaryOperator<Text> modifier);
    Path configDirectory();
    default boolean externalVoiceClientInstalled() { return false; }
}
