package dmmessenger.chat;

import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.groups.GroupRepository;
import dmmessenger.moderation.ModerationRepository.ActiveMute;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Chat scenarios and recipient policy independent of the game platform. */
public final class ChatService<T> {
    @FunctionalInterface
    public interface ChannelMessageListener {
        void onChannelMessage(String dialogId, String subType, UUID senderUuid,
                              String senderName, String body, List<UUID> recipients);
    }

    private final Supplier<ConfigSnapshot> config;
    private final ChatPlatform<T> platform;
    private final Function<UUID, ActiveMute> mutes;
    private final Predicate<UUID> globalDefault;
    private final GroupRepository groups;
    private RequestGuard guard;
    private ChannelMessageListener listener;

    public ChatService(Supplier<ConfigSnapshot> config, ChatPlatform<T> platform,
                       Function<UUID, ActiveMute> mutes, Predicate<UUID> globalDefault,
                       GroupRepository groups) {
        this.config = config;
        this.platform = platform;
        this.mutes = mutes;
        this.globalDefault = globalDefault;
        this.groups = groups;
        this.guard = new RequestGuard(config.get().security());
    }

    public void setRequestGuard(RequestGuard guard) { this.guard = guard; }
    public void setChannelListener(ChannelMessageListener listener) { this.listener = listener; }

    public static boolean inLocalRange(double x1, double z1, double x2, double z2, double radius) {
        return Math.abs(x1 - x2) <= radius && Math.abs(z1 - z2) <= radius;
    }

    public void handleTabChat(UUID sender, String tabId, String message) {
        if (!InputRules.text(tabId, InputRules.MAX_TARGET, false) || !validMessage(message)) return;
        if ("admin".equals(tabId)) {
            handleAdminCommand(sender, message, p -> platform.allowed(sender, p),
                    error -> platform.notice(sender, error));
        } else if (tabId.startsWith("group:")) {
            try {
                sendGroupMessage(sender, Long.parseLong(tabId.substring(6)), message);
            } catch (NumberFormatException ignored) {
                handleChatMessage(sender, message);
            }
        } else handleChatMessage(sender, message);
    }

    public void handleChatMessage(UUID sender, String message) {
        ChannelDefinition global = config.get().channels().get("global");
        handleGeneralChatMessage(sender, message,
                global != null && global.enabled() && globalDefault.test(sender));
    }

    public void handleGeneralChatMessage(UUID senderId, String rawMessage, boolean selectedGlobal) {
        if (!accept(senderId, rawMessage) || muted(senderId)) return;
        PlayerSnapshot sender = platform.player(senderId);
        if (sender == null) return;
        ConfigSnapshot snapshot = config.get();
        ChannelDefinition global = snapshot.channels().get("global");
        GeneralChatMessage routed = GeneralChatMessage.resolve(rawMessage, selectedGlobal,
                global != null && global.enabled() ? global.globalSymbol() : null);
        if (routed.text().isBlank()) return;
        String body = EmojiCatalog.replaceAliases(routed.text());
        ChannelDefinition channel = routed.global() ? global : snapshot.channels().get("local");
        if (channel == null || !channel.enabled()) return;
        if (!platform.allowed(senderId, channel.sendPermission())) {
            platform.notice(senderId, snapshot.message("command.no_permission"));
            return;
        }
        if (!formatAllowed(senderId, body)) return;
        T formatted = platform.format(sender, channel.id(), channel.format(), body, null);
        List<UUID> recipients = new ArrayList<>();
        if (!routed.global()) recipients.add(senderId);
        for (PlayerSnapshot candidate : platform.players()) {
            boolean self = candidate.uuid().equals(senderId);
            if (!routed.global() && self) continue;
            if ((!routed.global() || !channel.allDimensions()) && !candidate.world().equals(sender.world())) continue;
            if (!self && !platform.allowed(candidate.uuid(), channel.readPermission())) continue;
            if (!routed.global() && !inLocalRange(sender.x(), sender.z(), candidate.x(), candidate.z(), channel.radius())) continue;
            recipients.add(candidate.uuid());
        }
        for (UUID recipient : recipients) platform.deliver(recipient, "general", formatted);
        if (!routed.global() && recipients.size() == 1) {
            platform.deliver(senderId, "general", platform.literal(snapshot.message("local.no_receivers")));
        }
        platform.log(routed.global() ? "Global" : "Local", sender.name(), body);
        emit("general", routed.global() ? "global" : "local", sender, body, recipients);
    }

    private void sendGroupMessage(UUID senderId, long groupId, String message) {
        if (!accept(senderId, message) || muted(senderId)) return;
        PlayerSnapshot original = platform.player(senderId);
        if (original == null) return;
        String body = EmojiCatalog.replaceAliases(message);
        groups.getGroupDetails(groupId).whenComplete((details, error) -> platform.execute(() -> {
            PlayerSnapshot sender = platform.player(senderId);
            if (error != null || details == null || sender == null || sender.sessionId() != original.sessionId()) return;
            if (muted(senderId)) return;
            if (!formatAllowed(senderId, body)) return;
            if (details.members().stream().noneMatch(member -> member.playerUuid().equals(senderId))) {
                platform.deliver(senderId, "general", platform.literal(
                        "§c[DM] Вы больше не состоите в группе «" + details.name() + "»."));
                return;
            }
            String tabId = "group:" + groupId;
            T formatted = platform.format(sender, tabId, config.get().groupChatFormat(), body, details);
            List<UUID> recipients = details.members().stream().map(GroupRepository.GroupMember::playerUuid).toList();
            for (UUID member : recipients) {
                if (platform.player(member) != null) platform.deliver(member, tabId, formatted);
            }
            platform.log("Group:" + details.name(), sender.name(), body);
            emit(tabId, "group", sender, body, recipients);
        }));
    }

    public int handleAdminCommand(UUID senderId, String message, Predicate<String> sourcePermission,
                                  Consumer<String> sourceError) {
        if (!validMessage(message) || (senderId != null && !accept(senderId, message))) return 0;
        ConfigSnapshot snapshot = config.get();
        ChannelDefinition admin = snapshot.channels().get("admin");
        if (admin == null || !admin.enabled()) return 0;
        if (!sourcePermission.test(admin.sendPermission())) {
            sourceError.accept(snapshot.message("command.no_permission"));
            return 0;
        }
        PlayerSnapshot sender = senderId == null ? null : platform.player(senderId);
        if (senderId != null && sender == null) return 0;
        String body = EmojiCatalog.replaceAliases(message);
        if (senderId != null && !formatAllowed(senderId, body)) return 0;
        T formatted = platform.format(sender, admin.id(), admin.format(), body, null);
        List<UUID> recipients = new ArrayList<>();
        for (PlayerSnapshot player : platform.players()) {
            if (!platform.allowed(player.uuid(), admin.readPermission())) continue;
            // History retains all authorized readers, including vanilla clients.
            recipients.add(player.uuid());
            if (!"modded_only".equals(admin.exposure()) || platform.hasModClient(player.uuid())) {
                platform.deliver(player.uuid(), "admin", formatted);
            }
        }
        platform.log("AdminChat", sender == null ? "Console" : sender.name(), body);
        emit("admin", "admin", sender, body, recipients);
        return 1;
    }

    public void notifyAdminSystem(String message) {
        if (message == null || message.isBlank()) return;
        ChannelDefinition channel = config.get().channels().get("admin_system");
        if (channel == null || !channel.enabled()) return;
        T text = platform.systemMessage(message);
        for (PlayerSnapshot player : platform.players()) {
            if (!platform.allowed(player.uuid(), channel.readPermission())) continue;
            if ("modded_only".equals(channel.exposure()) && !platform.hasModClient(player.uuid())) continue;
            platform.deliver(player.uuid(), "admin", text);
        }
    }

    private boolean validMessage(String message) {
        ConfigSnapshot snapshot = config.get();
        return InputRules.text(message, Math.min(snapshot.messenger().maxMessageLength(),
                snapshot.security().limits().maxTextLength()), false);
    }

    private boolean accept(UUID sender, String message) {
        if (!validMessage(message) || platform.player(sender) == null) return false;
        if (guard.allow(sender, RequestGuard.Action.CHAT)) return formatAllowed(sender, message);
        if (guard.shouldNotify(sender)) platform.throttled(sender);
        return false;
    }

    private boolean muted(UUID sender) {
        ActiveMute mute = mutes.apply(sender);
        if (mute == null || platform.allowed(sender, "dmmessenger.mute.bypass")) return false;
        platform.muted(sender, mute);
        return true;
    }

    private boolean formatAllowed(UUID sender, String message) {
        String missing = FormattingPermissions.missing(message, FormattingPermissions.Scope.MESSAGE,
                node -> platform.allowed(sender, node));
        if (missing == null) return true;
        platform.notice(sender, config.get().message("format.no_permission").replace("{permission}", missing));
        return false;
    }

    private void emit(String tab, String type, PlayerSnapshot sender, String body, List<UUID> recipients) {
        if (listener != null) listener.onChannelMessage(tab, type,
                sender == null ? new UUID(0, 0) : sender.uuid(),
                sender == null ? "Console" : sender.name(), body, List.copyOf(recipients));
    }
}
