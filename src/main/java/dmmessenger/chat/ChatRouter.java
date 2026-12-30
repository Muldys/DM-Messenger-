package dmmessenger.chat;

import dmmessenger.platform.ServerPlatform;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import dmmessenger.DMMessenger;
import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.format.ChatFormatter;
import dmmessenger.groups.GroupRepository;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.MuteDurationParser;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.permissions.PermissionService;
import dmmessenger.security.RequestGuard;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Minecraft rendering and transport adapter for the pure chat service. */
public final class ChatRouter {
    private final MinecraftServer server;
    private final ServerPlatform platform;
    private final Supplier<ConfigSnapshot> config;
    private final PermissionService permissions;
    private final Predicate<UUID> hasModClient;
    private final Function<UUID, String> customNicknameLookup;
    private final ChatFormatter formatter = new ChatFormatter();
    private final ChatService<Component> service;
    private Predicate<ServerPlayer> access = player -> true;
    private java.util.function.ToIntFunction<ServerPlayer> session = ServerPlayer::getId;
    private Function<UUID, dmmessenger.creators.CreatorProfile> creatorLookup = ignored -> null;

    public void setCreatorLookup(Function<UUID, dmmessenger.creators.CreatorProfile> lookup) {
        creatorLookup = java.util.Objects.requireNonNull(lookup, "lookup");
    }

    public void setAccess(Predicate<ServerPlayer> access) { this.access = java.util.Objects.requireNonNull(access); }
    public void setSession(java.util.function.ToIntFunction<ServerPlayer> session) {
        this.session = java.util.Objects.requireNonNull(session);
    }

    @FunctionalInterface
    public interface ChannelMessageListener {
        void onChannelMessage(String dialogId, String subType, UUID senderUuid,
                              String senderName, String body, List<UUID> recipients);
    }
    public void setRequestGuard(RequestGuard guard) { service.setRequestGuard(guard); }
    public void setChannelListener(ChannelMessageListener listener) {
        service.setChannelListener(listener == null ? null : listener::onChannelMessage);
    }
    public ChatRouter(MinecraftServer server, Supplier<ConfigSnapshot> config,
                      PermissionService permissions, Predicate<UUID> hasModClient,
                      Function<UUID, ModerationRepository.ActiveMute> activeMuteLookup,
                      Function<UUID, String> customNicknameLookup, Predicate<UUID> isGlobalDefault,
                      GroupRepository groupStore, ServerPlatform platform) {
        this.server = server;
        this.platform = java.util.Objects.requireNonNull(platform, "platform");
        this.config = config;
        this.permissions = permissions;
        this.hasModClient = hasModClient;
        this.customNicknameLookup = customNicknameLookup;
        service = new ChatService<>(config, new MinecraftChatPlatform(), activeMuteLookup, isGlobalDefault, groupStore);
    }
    public static boolean inLocalRange(double x1, double z1, double x2, double z2, double radius) {
        return ChatService.inLocalRange(x1, z1, x2, z2, radius);
    }
    public void handleTabChat(ServerPlayer sender, String tabId, String message) {
        if ("admin".equals(tabId)) handleAdminCommand(sender.createCommandSourceStack(), message);
        else service.handleTabChat(sender.getUUID(), tabId, message);
    }
    public void handleChatMessage(ServerPlayer sender, String message) {
        service.handleChatMessage(sender.getUUID(), message);
    }
    public void handleGeneralChatMessage(ServerPlayer sender, String message, boolean selectedGlobal) {
        service.handleGeneralChatMessage(sender.getUUID(), message, selectedGlobal);
    }
    public int handleAdminCommand(CommandSourceStack source, String message) {
        ServerPlayer sender = source.getPlayer();
        return service.handleAdminCommand(sender == null ? null : sender.getUUID(), message,
                permission -> permissions.allowed(source, permission), error -> source.sendFailure(ChatFormatter.notice(error)));
    }
    public void notifyAdminSystem(String message) { service.notifyAdminSystem(message); }
    private PlayerSnapshot snapshot(ServerPlayer player) {
        return new PlayerSnapshot(player.getUUID(), player.getName().getString(),
                player.level().dimension().location().toString(), player.getX(), player.getZ(), session.applyAsInt(player));
    }
    private final class MinecraftChatPlatform implements ChatPlatform<Component> {
        private ServerPlayer online(UUID uuid) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            return player == null || player.hasDisconnected() || !access.test(player) ? null : player;
        }
        @Override public PlayerSnapshot player(UUID uuid) {
            ServerPlayer player = online(uuid);
            return player == null ? null : snapshot(player);
        }
        @Override public List<PlayerSnapshot> players() {
            return server.getPlayerList().getPlayers().stream()
                    .filter(player -> !player.hasDisconnected() && access.test(player)).map(ChatRouter.this::snapshot).toList();
        }
        @Override public boolean allowed(UUID uuid, String permission) {
            ServerPlayer player = online(uuid);
            return player != null && permissions.allowed(player, permission);
        }
        @Override public boolean hasModClient(UUID uuid) { return hasModClient.test(uuid); }
        @Override public void execute(Runnable action) { server.execute(action); }
        @Override public Component format(PlayerSnapshot sender, String channelId, String template,
                                     String body, GroupRepository.GroupDetails group) {
            if (sender == null) return formatter.format(template, new ChatFormatter.Context(
                    "Console", "00000000-0000-0000-0000-000000000000", "", "",
                    "server", channelId, "", body, true, true, true));
            ServerPlayer player = online(sender.uuid());
            if (player == null || session.applyAsInt(player) != sender.sessionId()) return Component.empty();
            Component groupName = group == null ? null
                    : dmmessenger.groups.GroupAppearance.renderName(group.name(), group.chatColor());
            return formatChannelMessage(player, channelId, template, body, groupName);
        }
        @Override public Component literal(String message) { return ChatFormatter.notice(message); }
        @Override public Component systemMessage(String message) {
            var notice = ChatFormatter.reportNotification(message);
            return message.startsWith("[DM]") ? notice.withStyle(style -> style.withColor(0xECEFF4)) : notice;
        }
        @Override public void deliver(UUID recipient, String tab, Component message) {
            ServerPlayer player = online(recipient);
            if (player != null) ChatRouter.this.deliver(player, tab, message);
        }
        @Override public void notice(UUID recipient, String message) {
            ServerPlayer player = online(recipient);
            if (player != null) player.sendSystemMessage(ChatFormatter.notice(message), false);
        }
        @Override public void throttled(UUID recipient) {
            ServerPlayer player = online(recipient);
            if (player != null) player.sendSystemMessage(ChatFormatter.translatableNotice(
                    "dmmessenger.security.throttled", "Слишком много запросов. Повторите позже."), false);
        }
        @Override public void muted(UUID recipient, ModerationRepository.ActiveMute mute) {
            ServerPlayer player = online(recipient);
            if (player != null) sendMuteNotice(player, mute);
        }
        @Override public void log(String channel, String sender, String body) {
            DMMessenger.LOGGER.info("[{}] {}: {}", channel, sender, body);
        }
    }

    public void sendMuteNotice(ServerPlayer sender, ModerationRepository.ActiveMute mute) {
        String remaining = MuteDurationParser.formatRemaining(mute.expiresAt(), System.currentTimeMillis());
        String reasonPart = mute.reason() != null ? " §7Причина: §f" + mute.reason() : "";
        deliver(sender, "general", ChatFormatter.notice(
                "§c[DM] Вы заглушены §7(осталось: §f" + remaining + "§7)." + reasonPart));
    }

    public void deliverPrivateMessage(ServerPlayer sender, ServerPlayer receiver, String message) {
        String senderName = sender.getName().getString();
        String receiverName = receiver.getName().getString();
        Component body = ChatFormatter.parseLegacy(message, true, true, true, true);

        Component toSender = buildPrivateLine(true, displayName(receiver), receiverName, body,
                creatorLookup.apply(receiver.getUUID()));
        Component toReceiver = buildPrivateLine(false, displayName(sender), senderName, body,
                creatorLookup.apply(sender.getUUID()));

        deliver(sender, "general", toSender);
        deliver(receiver, "general", toReceiver);
        DMMessenger.LOGGER.info("[PM] {} -> {}: {}", senderName, receiverName, message);
    }

    public void deliverOfflinePrivateMessage(ServerPlayer sender, String receiverName, String message) {
        Component body = ChatFormatter.parseLegacy(message, true, true, true, true);
        Component toSender = Component.empty()
                .append(buildPrivateLine(true, receiverName, receiverName, body))
                .append(Component.literal(" §7(офлайн)"));
        deliver(sender, "general", toSender);
        DMMessenger.LOGGER.info("[PM-Offline] {} -> {}: {}", sender.getName().getString(), receiverName, message);
    }

    public static Component buildPrivateLine(boolean outgoing, String otherName, Component body) {
        return buildPrivateLine(outgoing, otherName, otherName, body);
    }

    public static Component buildPrivateLine(boolean outgoing, String otherDisplay, String otherRealName, Component body) {
        return buildPrivateLine(outgoing, otherDisplay, otherRealName, body, null);
    }

    public static Component buildPrivateLine(boolean outgoing, String otherDisplay, String otherRealName, Component body,
                                            dmmessenger.creators.CreatorProfile profile) {
        var gray = net.minecraft.network.chat.Style.EMPTY.withColor(0x9AA0B0);
        var selfStyle = net.minecraft.network.chat.Style.EMPTY.withColor(0xE887FF);
        var clickStyle = net.minecraft.network.chat.Style.EMPTY.withColor(0xFFFFFF)
                .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.SUGGEST_COMMAND,  "/msg " + otherRealName + " "));
        var context = new ChatFormatter.Context(otherDisplay, otherRealName, "", "", "", "", "", "", "",
                true, true, true, true);
        var otherText = Component.empty().setStyle(clickStyle)
                .append(new ChatFormatter().format("{player}", context, null, null, profile));
        var bodyStyle = net.minecraft.network.chat.Style.EMPTY.withColor(0xF5F7FA);

        var root = Component.literal("[").setStyle(gray);
        if (outgoing) {
            root.append(Component.literal("я").setStyle(selfStyle))
                    .append(Component.literal(" > ").setStyle(gray))
                    .append(otherText);
        } else {
            root.append(otherText)
                    .append(Component.literal(" > ").setStyle(gray))
                    .append(Component.literal("я").setStyle(selfStyle));
        }
        return root.append(Component.literal("] ").setStyle(gray))
                .append(Component.empty().setStyle(bodyStyle).append(body));
    }

    private String displayName(ServerPlayer player) {
        return dmmessenger.format.FormattingPermissions.nickname(customNicknameLookup.apply(player.getUUID()),
                player.getName().getString(), node -> permissions.allowed(player, node), config.get().customNicknamePrefix());
    }

    private void deliver(ServerPlayer player, String tabId, Component formatted) {
        if (!access.test(player)) return;
        if (hasModClient.test(player.getUUID()) && platform.canSend(player, TabMessagePayload.ID)) {
            platform.send(player, new TabMessagePayload(tabId, formatted));
        } else {
            player.sendSystemMessage(formatted, false);
        }
    }

    private Component formatPlayerMessage(ServerPlayer sender, ChannelDefinition channel, String message) {
        return formatChannelMessage(sender, channel.id(), channel.format(), message);
    }

    public Component formatVoiceMessage(ServerPlayer sender, String channelId, Component voice) {
        ChannelDefinition channel = config.get().channels().get(channelId);
        return formatChannelMessage(sender, channelId, channel == null ? "{player}: {message}" : channel.format(),
                "", null, voice);
    }

    private Component formatChannelMessage(ServerPlayer sender, String channelId, String template, String message) {
        return formatChannelMessage(sender, channelId, template, message, null);
    }

    private Component formatChannelMessage(ServerPlayer sender, String channelId, String template, String message, Component channelDisplay) {
        return formatChannelMessage(sender, channelId, template, message, channelDisplay, null);
    }

    private Component formatChannelMessage(ServerPlayer sender, String channelId, String template, String message,
                                     Component channelDisplay, Component messageDisplay) {
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                displayName(sender),
                sender.getName().getString(),
                sender.getStringUUID(),
                permissions.prefix(sender),
                permissions.suffix(sender),
                sender.level().dimension().location().toString(),
                channelId,
                "",
                message,
                true, true, true, true
        );
        return formatter.format(template, ctx, channelDisplay, messageDisplay, creatorLookup.apply(sender.getUUID()));
    }
}
