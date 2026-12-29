package dmmessenger.protocol;

import java.nio.ByteBuffer;
import java.util.UUID;

/** Optional server-to-client presentation; pending channel URLs must never be sent here. */
public final class CreatorProfileWire {
    public static final String CHANNEL = "dm_messenger:creator_profile_v1";
    public static final int MAX_BYTES = 4096;
    private CreatorProfileWire() { }

    public record Profile(String playerUuid, String playerName, String youtubeUrl, String twitchUrl,
                          boolean youtubeLive, boolean twitchLive) {
        public Profile {
            if (playerUuid == null || playerName == null || youtubeUrl == null || twitchUrl == null)
                throw new IllegalArgumentException("Missing creator profile field");
            if (playerUuid.isEmpty()) {
                if (!playerName.isEmpty() || !youtubeUrl.isEmpty() || !twitchUrl.isEmpty() || youtubeLive || twitchLive)
                    throw new IllegalArgumentException("Invalid creator reset");
            } else {
                if (!UUID.fromString(playerUuid).toString().equals(playerUuid)
                        || !playerName.matches("[A-Za-z0-9_]{1,16}"))
                    throw new IllegalArgumentException("Invalid creator identity");
            }
            if (youtubeUrl.length() > 512 || twitchUrl.length() > 512
                    || youtubeUrl.chars().anyMatch(Character::isISOControl)
                    || twitchUrl.chars().anyMatch(Character::isISOControl)
                    || (youtubeLive && youtubeUrl.isEmpty()) || (twitchLive && twitchUrl.isEmpty()))
                throw new IllegalArgumentException("Invalid creator channel");
        }
        public static Profile clearAll() { return new Profile("", "", "", "", false, false); }
    }

    public static byte[] encode(Profile profile) {
        ByteBuffer bytes = ByteBuffer.allocate(MAX_BYTES);
        var buffer = WireBuffer.wrap(bytes);
        buffer.writeVarInt(1);
        buffer.writeString(profile.playerUuid(), 36);
        buffer.writeString(profile.playerName(), 16);
        buffer.writeString(profile.youtubeUrl(), 512);
        buffer.writeString(profile.twitchUrl(), 512);
        buffer.writeBoolean(profile.youtubeLive());
        buffer.writeBoolean(profile.twitchLive());
        return java.util.Arrays.copyOf(bytes.array(), bytes.position());
    }

    public static Profile decode(byte[] payload) {
        if (payload == null || payload.length > MAX_BYTES) throw new WireDecodeException("Invalid creator profile size");
        try {
            var buffer = WireBuffer.wrap(ByteBuffer.wrap(payload));
            if (buffer.readVarInt() != 1) throw new WireDecodeException("Unsupported creator profile version");
            var value = new Profile(buffer.readString(36), buffer.readString(16), buffer.readString(512),
                    buffer.readString(512), buffer.readBoolean(), buffer.readBoolean());
            if (buffer.readableBytes() != 0) throw new WireDecodeException("Trailing creator profile data");
            return value;
        } catch (IllegalArgumentException | java.nio.BufferUnderflowException invalid) {
            throw new WireDecodeException("Malformed creator profile");
        }
    }
}
