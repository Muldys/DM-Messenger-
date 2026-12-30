package dmmessenger.voice.plasmo;

import com.google.common.io.ByteArrayDataInput;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.udp.PacketUdp;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;

import java.io.IOException;
import java.util.UUID;

/** Makes the Java 8-compatible upstream codec fail closed on invalid packets. */
final class PlasmoUdpCodec {
    private PlasmoUdpCodec() { }

    static PacketUdp decodeThrowing(ByteArrayDataInput input, PacketDirection direction) throws IOException {
        return PacketUdpCodec.decode(input, direction)
                .orElseThrow(() -> new IOException("Invalid Plasmo Voice UDP packet"));
    }

    static byte[] encodeThrowing(Packet<?> packet, UUID secret) throws IOException {
        byte[] bytes = PacketUdpCodec.encode(packet, secret);
        if (bytes == null) throw new IOException("Cannot encode Plasmo Voice UDP packet");
        return bytes;
    }
}
