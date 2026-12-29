package dmmessenger.server;

import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;

/** Called after loader chat vetoes, before Minecraft broadcasts or logs the accepted message. */
public final class NativeChatBridge {
    private static volatile ServerRuntime active;
    private record Admission(ServerRuntime runtime, ServerPlayer player, long revision) { }
    // Copies made by the decorator/filter retain the signed body; cancelled messages expire with it.
    private static final java.lang.ref.ReferenceQueue<net.minecraft.network.chat.SignedMessageBody> expired =
            new java.lang.ref.ReferenceQueue<>();
    private static final java.util.Map<BodyKey, Admission> admissions = new java.util.HashMap<>();
    static final class BodyKey extends java.lang.ref.WeakReference<net.minecraft.network.chat.SignedMessageBody> {
        private final int hash;
        BodyKey(net.minecraft.network.chat.SignedMessageBody body) {
            super(body, expired);
            hash = System.identityHashCode(body);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (this == other) return true;
            var body = get();
            return body != null && other instanceof BodyKey key && body == key.get();
        }
    }
    private static void discardExpired() {
        java.lang.ref.Reference<? extends net.minecraft.network.chat.SignedMessageBody> key;
        while ((key = expired.poll()) != null) admissions.remove(key);
    }

    private NativeChatBridge() { }

    static synchronized void activate(ServerRuntime runtime) { admissions.clear(); active = runtime; }
    static synchronized void deactivate(ServerRuntime runtime) {
        if (active == runtime) { active = null; admissions.clear(); }
    }

    /** Capture before loader authentication/decorators, not after a password may have granted access. */
    public static synchronized void capture(ServerPlayer player, PlayerChatMessage message) {
        discardExpired();
        ServerRuntime runtime = active;
        if (runtime != null && runtime.connected(player))
            admissions.put(new BodyKey(message.signedBody()), new Admission(runtime, player, runtime.accessRevision(player)));
    }

    public static boolean intercept(ServerPlayer sender, PlayerChatMessage message) {
        ServerRuntime runtime = active;
        if (runtime == null || !runtime.connected(sender)) return false;
        Admission admission;
        synchronized (NativeChatBridge.class) {
            discardExpired();
            admission = admissions.remove(new BodyKey(message.signedBody()));
        }
        long revision = admission != null && admission.runtime() == runtime && admission.player() == sender
                ? admission.revision() : runtime.uncapturedChatRevision(sender);
        runtime.acceptNativeChat(sender, message, revision);
        return true;
    }
}
