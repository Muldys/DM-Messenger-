package dmmessenger.messenger;

import dmmessenger.chat.ChatService;
import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.groups.GroupRepository.GroupDetails;
import dmmessenger.groups.GroupRepository.GroupMember;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Shared audience and channel policy for voice messages. */
public final class VoiceRoutingPolicy {
    public enum Denial { CHAT_DISABLED, GROUPS_DISABLED, GROUP_DISABLED, NOT_ALLOWED }

    public record Route(String dialogId, String channelType, String channelKey, String subType,
                        List<PlayerSnapshot> recipients, Denial denial) {
        public Route { recipients = List.copyOf(recipients); }
    }

    private VoiceRoutingPolicy() { }

    public static boolean isChannelTarget(String target) {
        return target != null && ("general".equals(target) || "general:local".equals(target)
                || "general:global".equals(target) || "admin".equals(target) || target.startsWith("group:"));
    }

    public static Route channel(ConfigSnapshot config, String target, boolean globalDefault, PlayerSnapshot sender,
                                List<PlayerSnapshot> players, Predicate<UUID> hasClient,
                                BiPredicate<UUID, String> allowed) {
        String subType = switch (target) {
            case "admin" -> "admin";
            case "general:global" -> "global";
            case "general:local" -> "local";
            case "general" -> globalDefault ? "global" : "local";
            default -> null;
        };
        if (subType == null || sender == null || !hasClient.test(sender.uuid())) return denied(Denial.NOT_ALLOWED);
        var opts = config.messenger();
        boolean enabled = switch (subType) {
            case "admin" -> opts.adminChatVoice();
            case "global" -> opts.globalChatVoice();
            default -> opts.localChatVoice();
        };
        if (!opts.enabled() || !opts.voiceEnabled() || !enabled) return denied(Denial.CHAT_DISABLED);
        var channel = config.channels().get(subType);
        if (channel == null || !channel.enabled() || !channel.allowsWorld(sender.world())
                || !allowed.test(sender.uuid(), channel.sendPermission())) {
            return denied(Denial.NOT_ALLOWED);
        }
        boolean local = "local".equals(subType);
        boolean sameWorld = local || ("global".equals(subType) && !channel.allDimensions());
        List<PlayerSnapshot> recipients = players.stream()
                .filter(player -> channel.allowsWorld(player.world()))
                .filter(player -> hasClient.test(player.uuid()))
                .filter(player -> !sameWorld || sender.world().equals(player.world()))
                .filter(player -> !local || ChatService.inLocalRange(sender.x(), sender.z(),
                        player.x(), player.z(), channel.radius()))
                .filter(player -> (!"admin".equals(subType) && sender.uuid().equals(player.uuid()))
                        || allowed.test(player.uuid(), channel.readPermission()))
                .toList();
        String dialogId = "admin".equals(subType) ? "admin" : "general";
        return new Route(dialogId, dialogId, dialogId, subType, recipients, null);
    }

    public static Route group(ConfigSnapshot config, GroupDetails group, PlayerSnapshot sender,
                              List<PlayerSnapshot> players, Predicate<UUID> hasClient) {
        var opts = config.messenger();
        if (!opts.enabled() || !opts.voiceEnabled() || !opts.groupsChatsVoice()) return denied(Denial.GROUPS_DISABLED);
        if (group == null || sender == null || !hasClient.test(sender.uuid())) return denied(Denial.NOT_ALLOWED);
        var members = group.members().stream().map(GroupMember::playerUuid).collect(Collectors.toSet());
        if (!members.contains(sender.uuid())) return denied(Denial.NOT_ALLOWED);
        if (!group.voiceEnabled()) return denied(Denial.GROUP_DISABLED);
        String channelKey = Long.toString(group.id());
        return new Route("group:" + channelKey, "group", channelKey, "group", players.stream()
                .filter(player -> members.contains(player.uuid()) && hasClient.test(player.uuid())).toList(), null);
    }

    public static boolean canRead(ConfigSnapshot config, String channelType, UUID recipient,
                                  BiPredicate<UUID, String> allowed) {
        if (!enabled(config)) return false;
        if (!"admin".equals(channelType)) return true;
        var channel = config.channels().get("admin");
        return channel != null && channel.enabled() && allowed.test(recipient, channel.readPermission());
    }

    public static boolean enabled(ConfigSnapshot config) {
        return config.messenger().enabled() && config.messenger().voiceEnabled();
    }

    public static boolean acceptsUpload(ConfigSnapshot config, int bytes, int durationMs) {
        return enabled(config) && bytes > 0 && bytes <= config.security().limits().maxVoiceBytes()
                && durationMs > 0 && durationMs <= config.messenger().maxVoiceSeconds() * 1000;
    }

    public static String target(Route route) {
        return "general".equals(route.dialogId()) ? "general:" + route.subType() : route.dialogId();
    }

    public static List<PlayerSnapshot> retainedRecipients(Route original, Route current) {
        if (current == null || current.denial() != null || !target(original).equals(target(current))) return List.of();
        Map<UUID, Integer> sessions = original.recipients().stream()
                .collect(Collectors.toMap(PlayerSnapshot::uuid, PlayerSnapshot::sessionId));
        return current.recipients().stream()
                .filter(player -> Integer.valueOf(player.sessionId()).equals(sessions.get(player.uuid())))
                .toList();
    }

    private static Route denied(Denial denial) {
        return new Route(null, null, null, null, List.of(), denial);
    }
}
