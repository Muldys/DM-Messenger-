package dmmessenger.client.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Raw, bounded control channels for the optional Simple Voice Chat transport. */
public record SimpleVoicePayload(String channel, byte[] bytes) implements CustomPacketPayload {
    public static final String REQUEST_SECRET = "voicechat:request_secret", UPDATE_STATE = "voicechat:update_state";
    private static final Map<String, Type<SimpleVoicePayload>> TYPES = new LinkedHashMap<>();
    static {
        for (String channel : Set.of(REQUEST_SECRET, UPDATE_STATE, "voicechat:secret", "voicechat:state", "voicechat:states",
                "voicechat:remove_state", "voicechat:add_group", "voicechat:remove_group", "voicechat:joined_group"))
            TYPES.put(channel, new Type<>(Identifier.parse(channel)));
    }
    public SimpleVoicePayload {
        if (!TYPES.containsKey(channel)) throw new IllegalArgumentException("Unsupported voice control channel");
        bytes = bytes.clone();
    }
    public static Set<String> channels() { return Set.copyOf(TYPES.keySet()); }
    public static Type<SimpleVoicePayload> type(String channel) {
        var type = TYPES.get(channel);
        if (type == null) throw new IllegalArgumentException("Unsupported voice control channel");
        return type;
    }
    public static StreamCodec<RegistryFriendlyByteBuf, SimpleVoicePayload> codec(String channel) {
        return StreamCodec.of((buffer, payload) -> buffer.writeBytes(payload.bytes), buffer -> {
            int size = buffer.readableBytes();
            if (size < 1 || size > 65_536) {
                buffer.skipBytes(size); return new SimpleVoicePayload(channel, new byte[0]);
            }
            byte[] data = new byte[size]; buffer.readBytes(data); return new SimpleVoicePayload(channel, data);
        });
    }
    @Override public byte[] bytes() { return bytes.clone(); }
    @Override public Type<SimpleVoicePayload> type() { return type(channel); }
}
