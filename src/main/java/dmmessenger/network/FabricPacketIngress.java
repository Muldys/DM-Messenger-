package dmmessenger.network;

import dmmessenger.security.PacketIngressGuard;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.ClientConnection;
import net.minecraft.server.network.ServerPlayNetworkHandler;

/** Associates the current Netty decoding call with its authenticated play connection, never a payload UUID. */
public final class FabricPacketIngress {
    private record Context(PacketIngressGuard guard, java.util.UUID player) { }
    private static volatile PacketIngressGuard active;
    private static final ThreadLocal<Context> DECODING = new ThreadLocal<>();
    private FabricPacketIngress() { }

    public static void activate(PacketIngressGuard guard) { active = guard; }
    public static void close() { active = null; }

    public static void enter(ChannelHandlerContext context) {
        PacketIngressGuard guard = active;
        ClientConnection connection = context.pipeline().get(ClientConnection.class);
        if (guard != null && connection != null && connection.getPacketListener() instanceof ServerPlayNetworkHandler play)
            DECODING.set(new Context(guard, play.player.getUuid()));
    }

    public static void exit() { DECODING.remove(); }

    static void beforeDecode(int bytes) {
        Context context = DECODING.get();
        if (context != null && !context.guard.allow(context.player, bytes))
            throw new DecoderException("DM Messenger incoming payload limit exceeded");
    }

    static void malformed() {
        Context context = DECODING.get();
        if (context != null) context.guard.malformed(context.player);
    }
}
