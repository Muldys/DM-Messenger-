package dmmessenger.network;

import dmmessenger.security.PacketIngressGuard;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/** Associates the current Netty decoding call with its authenticated play connection, never a payload UUID. */
public final class FabricPacketIngress {
    private static final class Context {
        private final PacketIngressGuard guard;
        private final java.util.UUID player;
        private boolean admitted;
        private boolean malformed;

        private Context(PacketIngressGuard guard, java.util.UUID player) {
            this.guard = guard;
            this.player = player;
        }
    }
    private static volatile PacketIngressGuard active;
    private static final ThreadLocal<Context> DECODING = new ThreadLocal<>();
    private FabricPacketIngress() { }

    public static void activate(PacketIngressGuard guard) { active = guard; }
    public static void close() { active = null; }

    public static void enter(ChannelHandlerContext context) {
        PacketIngressGuard guard = active;
        Connection connection = context.pipeline().get(Connection.class);
        if (guard != null && connection != null && connection.getPacketListener() instanceof ServerGamePacketListenerImpl play)
            DECODING.set(new Context(guard, play.player.getUUID()));
    }

    public static void exit() { DECODING.remove(); }

    public static void enter(net.minecraft.server.level.ServerPlayer player) {
        PacketIngressGuard guard = active;
        if (guard != null) DECODING.set(new Context(guard, player.getUUID()));
    }

    public static boolean isDecoding() { return DECODING.get() != null; }

    public static void beforeDecode(int bytes) {
        Context context = DECODING.get();
        if (context == null || context.admitted) return;
        if (!context.guard.allow(context.player, bytes))
            throw new DecoderException("DM Messenger incoming payload limit exceeded");
        context.admitted = true;
    }

    public static boolean malformed() {
        Context context = DECODING.get();
        if (context == null) return false;
        if (!context.malformed) {
            context.guard.malformed(context.player);
            context.malformed = true;
        }
        return true;
    }
}
