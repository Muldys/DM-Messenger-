package dmmessenger.voice.call;

import dmmessenger.config.ConfigSnapshot;
import java.util.List;
import java.util.function.Predicate;

/** Live shared channels use current text-channel access, independently of recorded voice settings. */
public final class SharedVoicePolicy {
    private SharedVoicePolicy() { }

    public static CallSessionService.ChannelPermissions permissions(ConfigSnapshot config, String key, String world,
            Predicate<String> allowed) {
        if (!VoiceConversation.sharedChannel(key)) return new CallSessionService.ChannelPermissions(false, false);
        boolean send = false, receive = false;
        for (String id : key.equals("general") ? List.of("local", "global") : List.of("admin")) {
            var channel = config.channels().get(id);
            if (channel == null || !channel.enabled() || !channel.textChannel() || !channel.allowsWorld(world)) continue;
            send |= allowed.test(channel.sendPermission());
            receive |= allowed.test(channel.readPermission());
        }
        return new CallSessionService.ChannelPermissions(send && allowed.test("dmmessenger.voice.send"),
                receive && allowed.test("dmmessenger.voice.receive"));
    }
}
