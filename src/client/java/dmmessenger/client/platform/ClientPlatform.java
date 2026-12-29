package dmmessenger.client.platform;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Loader hooks used by the shared client controller and transport. */
public interface ClientPlatform {
    <T extends CustomPacketPayload> void registerPayload(CustomPacketPayload.Type<T> id, StreamCodec<RegistryFriendlyByteBuf, T> codec);
    <T extends CustomPacketPayload> void registerReceiver(CustomPacketPayload.Type<T> id, BiConsumer<T, ClientPacketListener> receiver);
    void onJoin(Consumer<ClientPacketListener> callback);
    void onDisconnect(Consumer<ClientPacketListener> callback);
    void onTick(Consumer<Minecraft> callback);
    boolean canSend(CustomPacketPayload.Type<?> id);
    void send(ClientPacketListener connection, CustomPacketPayload payload);
    /** Native voice clients may probe their small control channel before a server advertises it. */
    default void sendVoiceControl(ClientPacketListener connection, CustomPacketPayload payload) { send(connection, payload); }
    KeyMapping registerKeyBinding(KeyMapping key);
    void modifyGameMessage(UnaryOperator<Component> modifier);
    Path configDirectory();
    default boolean externalVoiceClientInstalled() { return false; }
}
