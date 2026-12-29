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
        handleTabChat(sender, tabId, message, ignored -> true);
    }

    /** Native viewers only narrow the selected channel and its recorded recipients. */
    public void handleTabChat(UUID sender, String tabId, String message, Predicate<UUID> audience) {
        if (!InputRules.text(tabId, InputRules.MAX_TARGET, false) || !validMessage(message)) return;
        if ("admin".equals(tabId)) {
            handleAdminCommand(sender, message, p -> platform.allowed(sender, p),
                    error -> platform.notice(sender, error), audience);
        } else if (tabId.startsWith("group:")) {
            try {
                sendGroupMessage(sender, Long.parseLong(tabId.substring(6)), message, audience);
            } catch (NumberFormatException ignored) { /* An invalid group must never become public chat. */ }
        } else if ("general".equals(tabId)) handleChatMessage(sender, message, audience);
        else {
            var tab = config.get().tabs().stream().filter(value -> value.id().equals(tabId)).findFirst().orElse(null);
            if (tab == null || !platform.allowed(sender, tab.permission())) return;
            sendChannel(sender, config.get().channels().get(tab.defaultChannel()), message, audience);
        }
    }

    public void handleChatMessage(UUID sender, String message) {
        handleChatMessage(sender, message, ignored -> true);
    }

    /** Native event viewers can narrow delivery, never grant channel access. */
    public void handleChatMessage(UUID sender, String message, Predicate<UUID> audience) {
        ChannelDefinition global = config.get().channels().get("global");
        if (!validMessage(message)) return;
        ChannelDefinition prefixed = config.get().channels().values().stream()
                .filter(channel -> channel.enabled() && "global".equals(channel.routing()))
                .filter(channel -> message.startsWith(channel.globalSymbol()))
                .max(java.util.Comparator.comparingInt(channel -> channel.globalSymbol().length())).orElse(null);
        if (prefixed != null) {
            sendChannel(sender, prefixed, message.substring(prefixed.globalSymbol().length()).stripLeading(), audience);
        } else {
            sendChannel(sender, global != null && global.enabled() && globalDefault.test(sender)
                    ? global : config.get().channels().get("local"), message, audience);
        }
    }

    public void handleGeneralChatMessage(UUID senderId, String rawMessage, boolean selectedGlobal) {
        handleGeneralChatMessage(senderId, rawMessage, selectedGlobal, ignored -> true);
    }

    public void handleGeneralChatMessage(UUID senderId, String rawMessage, boolean selectedGlobal, Predicate<UUID> audience) {
        ConfigSnapshot snapshot = config.get();
        ChannelDefinition global = snapshot.channels().get("global");
        GeneralChatMessage routed = GeneralChatMessage.resolve(rawMessage, selectedGlobal,
                global != null && global.enabled() ? global.globalSymbol() : null);
        ChannelDefinition channel = routed.global() ? global : snapshot.channels().get("local");
        sendChannel(senderId, channel, routed.text(), audience);
    }

    private boolean canSend(UUID senderId, ChannelDefinition channel) {
        PlayerSnapshot sender = platform.player(senderId);
        if (sender == null) return false;
        ConfigSnapshot snapshot = config.get();
        if (channel == null || !channel.enabled() || !channel.textChannel() || !channel.allowsWorld(sender.world())) {
            platform.notice(senderId, snapshot.message("chat.unavailable"));
            return false;
        }
        if (!platform.allowed(senderId, channel.sendPermission())) {
            platform.notice(senderId, snapshot.message("command.no_permission"));
            return false;
        }
        return true;
    }

    private void sendChannel(UUID senderId, ChannelDefinition channel, String raw, Predicate<UUID> audience) {
        if (!canSend(senderId, channel) || !accept(senderId, raw) || muted(senderId)) return;
        PlayerSnapshot sender = platform.player(senderId);
        ConfigSnapshot snapshot = config.get();
        String body = EmojiCatalog.replaceAliases(raw);
        if (!formatAllowed(senderId, body) || !unique(senderId, body)) return;
        boolean local = "local_xz".equals(channel.routing()) || "local".equals(channel.id());
        boolean admin = "admin".equals(channel.id());
        String tab = admin ? "admin" : snapshot.tabs().stream()
                .filter(value -> !"admin".equals(value.id()) && value.channels().contains(channel.id()))
                .map(dmmessenger.config.TabDefinition::id).sorted().findFirst().orElse("general");
        T formatted = platform.format(sender, channel.id(), channel.format(), body, null);
        List<UUID> recipients = new ArrayList<>();
        for (PlayerSnapshot candidate : platform.players()) {
            boolean self = candidate.uuid().equals(senderId);
            if (!audience.test(candidate.uuid()) || !channel.allowsWorld(candidate.world())) continue;
            if ((local || ("global".equals(channel.routing()) && !channel.allDimensions()))
                    && !candidate.world().equals(sender.world())) continue;
            if ((!self || admin) && !platform.allowed(candidate.uuid(), channel.readPermission())) continue;
            if (local && !inLocalRange(sender.x(), sender.z(), candidate.x(), candidate.z(), channel.radius())) continue;
            if ("modded_only".equals(channel.exposure()) && !platform.hasModClient(candidate.uuid())) continue;
            recipients.add(candidate.uuid());
        }
        for (UUID recipient : recipients) platform.deliver(recipient, tab, formatted);
        if (local && channel.notifyNoReceivers() && recipients.stream().noneMatch(id -> !id.equals(senderId))) {
            platform.deliver(senderId, tab, platform.literal(snapshot.message("local.no_receivers")));
        }
        platform.log(channel.id(), sender.name(), body);
        emit(tab, channel.id(), sender, body, recipients);
    }

    private void sendGroupMessage(UUID senderId, long groupId, String message, Predicate<UUID> audience) {
        if (!accept(senderId, message) || muted(senderId)) return;
        PlayerSnapshot original = platform.player(senderId);
        if (original == null) return;
        String body = EmojiCatalog.replaceAliases(message);
        java.util.Set<UUID> connectedAtSubmit = platform.players().stream().map(PlayerSnapshot::uuid)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        groups.getGroupDetails(groupId).whenComplete((details, error) -> platform.execute(() -> {
            PlayerSnapshot sender = platform.player(senderId);
            if (error != null || details == null || sender == null || sender.sessionId() != original.sessionId()) return;
            if (muted(senderId) || !platform.allowed(senderId, "dmmessenger.groups.use")) return;
            if (!formatAllowed(senderId, body)) return;
            if (details.members().stream().noneMatch(member -> member.playerUuid().equals(senderId))) {
                platform.deliver(senderId, "general", platform.literal(
                        "§c[DM] Вы больше не состоите в группе «" + details.name() + "»."));
                return;
            }
            if (!unique(senderId, body)) return;
            String tabId = "group:" + groupId;
            T formatted = platform.format(sender, tabId, config.get().groupChatFormat(), body, details);
            // Offline members retain group history; connected members removed by a native filter do not.
            List<UUID> recipients = details.members().stream().map(GroupRepository.GroupMember::playerUuid)
                    .filter(id -> (!connectedAtSubmit.contains(id) && platform.player(id) == null) || audience.test(id)).toList();
            for (UUID member : recipients) {
                if (platform.player(member) != null) platform.deliver(member, tabId, formatted);
            }
            platform.log("Group:" + details.name(), sender.name(), body);
            emit(tabId, "group", sender, body, recipients);
        }));
    }

    public int handleAdminCommand(UUID senderId, String message, Predicate<String> sourcePermission,
                                  Consumer<String> sourceError) {
        return handleAdminCommand(senderId, message, sourcePermission, sourceError, ignored -> true);
    }

    private int handleAdminCommand(UUID senderId, String message, Predicate<String> sourcePermission,
                                   Consumer<String> sourceError, Predicate<UUID> audience) {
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
        if (senderId != null && (muted(senderId) || !admin.allowsWorld(sender.world()))) return 0;
        String body = EmojiCatalog.replaceAliases(message);
        if (senderId != null && (!formatAllowed(senderId, body) || !unique(senderId, body))) return 0;
        T formatted = platform.format(sender, admin.id(), admin.format(), body, null);
        List<UUID> recipients = new ArrayList<>();
        for (PlayerSnapshot player : platform.players()) {
            if (!audience.test(player.uuid()) || !platform.allowed(player.uuid(), admin.readPermission())) continue;
            if (!admin.allowsWorld(player.world())) continue;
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
            if (!channel.allowsWorld(player.world())) continue;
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

    private boolean unique(UUID sender, String message) {
        if (guard.allowText(sender, message)) return true;
        if (guard.shouldNotify(sender)) platform.notice(sender, config.get().message("chat.repeat"));
        return false;
    }

    private void emit(String tab, String type, PlayerSnapshot sender, String body, List<UUID> recipients) {
        if (listener != null) listener.onChannelMessage(tab, type,
                sender == null ? new UUID(0, 0) : sender.uuid(),
                sender == null ? "Console" : sender.name(), body, List.copyOf(recipients));
    }
}
