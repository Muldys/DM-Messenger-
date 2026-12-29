package dmmessenger.server;

import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeChatHookSignatureTest {
    private static final String PUBLIC_BROADCAST = "(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V";
    private static final String PRIVATE_BROADCAST = "(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V";

    @Test void capturesDecodedMessageBeforeItsDecorationAndInterceptsTheFinalBroadcast() throws Exception {
        var capture = ServerGamePacketListenerImpl.class.getDeclaredMethod("getSignedMessage",
                ServerboundChatPacket.class, LastSeenMessages.class);
        assertEquals(PlayerChatMessage.class, capture.getReturnType());
        var broadcast = PlayerList.class.getDeclaredMethod("broadcastChatMessage",
                PlayerChatMessage.class, ServerPlayer.class, ChatType.Bound.class);
        assertEquals(void.class, broadcast.getReturnType());
    }

    @Test void publicBroadcastReachesPrivateDeliveryOnlyAfterHeadVetoes() throws Exception {
        ClassNode playerList = readClass("/net/minecraft/server/players/PlayerList.class");
        var broadcast = playerList.methods.stream().filter(method -> method.name.equals("broadcastChatMessage")
                && method.desc.equals(PUBLIC_BROADCAST)).findFirst().orElseThrow();
        int dispatches = 0;
        for (var instruction : broadcast.instructions) {
            if (instruction instanceof MethodInsnNode call && call.owner.equals(playerList.name)
                    && call.name.equals("broadcastChatMessage") && call.desc.equals(PRIVATE_BROADCAST)) {
                assertEquals(Opcodes.INVOKEVIRTUAL, call.getOpcode());
                dispatches++;
            }
        }
        assertEquals(1, dispatches, "The public entry point must reach exactly one identifiable native delivery boundary");
        var delivery = playerList.methods.stream().filter(method -> method.name.equals("broadcastChatMessage")
                && method.desc.equals(PRIVATE_BROADCAST)).findFirst().orElseThrow();
        assertTrue((delivery.access & Opcodes.ACC_PRIVATE) != 0);

        ClassNode mixin = readClass("/dmmessenger/mixin/NativeChatBroadcastMixin.class");
        var handler = mixin.methods.stream().filter(method -> method.name.equals("dmmessenger$acceptedChat"))
                .findFirst().orElseThrow();
        AnnotationNode inject = handler.visibleAnnotations.stream()
                .filter(annotation -> annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;"))
                .findFirst().orElseThrow();
        assertEquals(List.of("broadcastChatMessage" + PUBLIC_BROADCAST), annotationValue(inject, "method"));
        assertEquals(Boolean.TRUE, annotationValue(inject, "cancellable"));
        var at = (AnnotationNode) ((List<?>) annotationValue(inject, "at")).getFirst();
        assertEquals("INVOKE", annotationValue(at, "value"), "HEAD takeover can suppress another mod's authentication handler");
        assertEquals("Lnet/minecraft/server/players/PlayerList;broadcastChatMessage" + PRIVATE_BROADCAST,
                annotationValue(at, "target"));
        Object shift = annotationValue(at, "shift");
        assertTrue(shift == null || ((String[]) shift)[1].equals("NONE"), "Takeover must precede logging and visible delivery");
    }

    private static ClassNode readClass(String resource) throws Exception {
        try (var stream = NativeChatHookSignatureTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream, resource);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private static Object annotationValue(AnnotationNode annotation, String name) {
        for (int i = 0; i < annotation.values.size(); i += 2)
            if (annotation.values.get(i).equals(name)) return annotation.values.get(i + 1);
        return null;
    }
}
