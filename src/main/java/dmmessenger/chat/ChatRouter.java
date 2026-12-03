package dmmessenger.chat;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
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

/** Fabric rendering and transport adapter for the pure chat service. */
public final class ChatRouter {
    private final MinecraftServer server;
    private final Supplier<ConfigSnapshot> config;
    private final PermissionService permissions;
    private final Predicate<UUID> hasModClient;
    private final Function<UUID, String> customNicknameLookup;
    private final ChatFormatter formatter = new ChatFormatter();
    private final ChatService<Text> service;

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
                      GroupRepository groupStore) {
        this.server = server;
        this.config = config;
        this.permissions = permissions;
        this.hasModClient = hasModClient;
        this.customNicknameLookup = customNicknameLookup;
        service = new ChatService<>(config, new FabricChatPlatform(), activeMuteLookup, isGlobalDefault, groupStore);
    }
    public static boolean inLocalRange(double x1, double z1, double x2, double z2, double radius) {
        return ChatService.inLocalRange(x1, z1, x2, z2, radius);
    }
    public void handleTabChat(ServerPlayerEntity sender, String tabId, String message) {
        if ("admin".equals(tabId)) handleAdminCommand(sender.getCommandSource(), message);
        else service.handleTabChat(sender.getUuid(), tabId, message);
    }
    public void handleChatMessage(ServerPlayerEntity sender, String message) {
        service.handleChatMessage(sender.getUuid(), message);
    }
    public void handleGeneralChatMessage(ServerPlayerEntity sender, String message, boolean selectedGlobal) {
        service.handleGeneralChatMessage(sender.getUuid(), message, selectedGlobal);
    }
    public int handleAdminCommand(ServerCommandSource source, String message) {
        ServerPlayerEntity sender = source.getPlayer();
        return service.handleAdminCommand(sender == null ? null : sender.getUuid(), message,
                permission -> permissions.allowed(source, permission), error -> source.sendError(Text.literal(error)));
    }
    public void notifyAdminSystem(String message) { service.notifyAdminSystem(message); }
    private PlayerSnapshot snapshot(ServerPlayerEntity player) {
        return new PlayerSnapshot(player.getUuid(), player.getName().getString(),
                player.getServerWorld().getRegistryKey().getValue().toString(), player.getX(), player.getZ(), player.getId());
    }
    private final class FabricChatPlatform implements ChatPlatform<Text> {
        private ServerPlayerEntity online(UUID uuid) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
            return player == null || player.isDisconnected() ? null : player;
        }
        @Override public PlayerSnapshot player(UUID uuid) {
            ServerPlayerEntity player = online(uuid);
            return player == null ? null : snapshot(player);
        }
        @Override public List<PlayerSnapshot> players() {
            return server.getPlayerManager().getPlayerList().stream()
                    .filter(player -> !player.isDisconnected()).map(ChatRouter.this::snapshot).toList();
        }
        @Override public boolean allowed(UUID uuid, String permission) {
            ServerPlayerEntity player = online(uuid);
            return player != null && permissions.allowed(player, permission);
        }
        @Override public boolean hasModClient(UUID uuid) { return hasModClient.test(uuid); }
        @Override public void execute(Runnable action) { server.execute(action); }
        @Override public Text format(PlayerSnapshot sender, String channelId, String template,
                                     String body, GroupRepository.GroupDetails group) {
            if (sender == null) return formatter.format(template, new ChatFormatter.Context(
                    "Console", "00000000-0000-0000-0000-000000000000", "", "",
                    "server", channelId, "", body, true, true, true));
            ServerPlayerEntity player = online(sender.uuid());
            if (player == null || player.getId() != sender.sessionId()) return Text.empty();
            Text groupName = group == null ? null
                    : dmmessenger.groups.GroupAppearance.renderName(group.name(), group.chatColor());
            return formatChannelMessage(player, channelId, template, body, groupName);
        }
        @Override public Text literal(String message) { return Text.literal(message); }
        @Override public Text systemMessage(String message) {
            return message.startsWith("[DM]")
                    ? Text.literal("[DM]").setStyle(net.minecraft.text.Style.EMPTY.withColor(0xF5B942))
                        .append(Text.literal(message.substring(5)).setStyle(net.minecraft.text.Style.EMPTY.withColor(0xECEFF4)))
                    : Text.literal(message);
        }
        @Override public void deliver(UUID recipient, String tab, Text message) {
            ServerPlayerEntity player = online(recipient);
            if (player != null) ChatRouter.this.deliver(player, tab, message);
        }
        @Override public void notice(UUID recipient, String message) {
            ServerPlayerEntity player = online(recipient);
            if (player != null) player.sendMessage(Text.literal(message), false);
        }
        @Override public void throttled(UUID recipient) {
            ServerPlayerEntity player = online(recipient);
            if (player != null) player.sendMessage(Text.translatableWithFallback(
                    "dmmessenger.security.throttled", "[DM] \u0421\u043b\u0438\u0448\u043a\u043e\u043c \u043c\u043d\u043e\u0433\u043e \u0437\u0430\u043f\u0440\u043e\u0441\u043e\u0432. \u041f\u043e\u0432\u0442\u043e\u0440\u0438\u0442\u0435 \u043f\u043e\u0437\u0436\u0435."), false);
        }
        @Override public void muted(UUID recipient, ModerationRepository.ActiveMute mute) {
            ServerPlayerEntity player = online(recipient);
            if (player != null) sendMuteNotice(player, mute);
        }
        @Override public void log(String channel, String sender, String body) {
            DMMessenger.LOGGER.info("[{}] {}: {}", channel, sender, body);
        }
    }

    public void sendMuteNotice(ServerPlayerEntity sender, ModerationRepository.ActiveMute mute) {
        String remaining = MuteDurationParser.formatRemaining(mute.expiresAt(), System.currentTimeMillis());
        String reasonPart = mute.reason() != null ? " §7Причина: §f" + mute.reason() : "";
        deliver(sender, "general", Text.literal(
                "§c[DM] Вы заглушены §7(осталось: §f" + remaining + "§7)." + reasonPart));
    }

    public void deliverPrivateMessage(ServerPlayerEntity sender, ServerPlayerEntity receiver, String message) {
        String senderName = sender.getName().getString();
        String receiverName = receiver.getName().getString();
        Text body = ChatFormatter.parseLegacy(message, true, true, true, true);

        Text toSender = buildPrivateLine(true, displayName(receiver), receiverName, body);
        Text toReceiver = buildPrivateLine(false, displayName(sender), senderName, body);

        deliver(sender, "general", toSender);
        deliver(receiver, "general", toReceiver);
        DMMessenger.LOGGER.info("[PM] {} -> {}: {}", senderName, receiverName, message);
    }

    public void deliverOfflinePrivateMessage(ServerPlayerEntity sender, String receiverName, String message) {
        Text body = ChatFormatter.parseLegacy(message, true, true, true, true);
        Text toSender = Text.empty()
                .append(buildPrivateLine(true, receiverName, receiverName, body))
                .append(Text.literal(" §7(офлайн)"));
        deliver(sender, "general", toSender);
        DMMessenger.LOGGER.info("[PM-Offline] {} -> {}: {}", sender.getName().getString(), receiverName, message);
    }

    public static Text buildPrivateLine(boolean outgoing, String otherName, Text body) {
        return buildPrivateLine(outgoing, otherName, otherName, body);
    }

    public static Text buildPrivateLine(boolean outgoing, String otherDisplay, String otherRealName, Text body) {
        var gray = net.minecraft.text.Style.EMPTY.withColor(0x9AA0B0);
        var selfStyle = net.minecraft.text.Style.EMPTY.withColor(0xE887FF);
        var clickStyle = net.minecraft.text.Style.EMPTY.withColor(0xFFFFFF)
                .withClickEvent(new net.minecraft.text.ClickEvent(
                        net.minecraft.text.ClickEvent.Action.SUGGEST_COMMAND, "/msg " + otherRealName + " "));
        var otherText = Text.empty().setStyle(clickStyle)
                .append(ChatFormatter.parseLegacy(otherDisplay, true, true, true, true));
        var bodyStyle = net.minecraft.text.Style.EMPTY.withColor(0xF5F7FA);

        var root = Text.literal("[").setStyle(gray);
        if (outgoing) {
            root.append(Text.literal("я").setStyle(selfStyle))
                    .append(Text.literal(" > ").setStyle(gray))
                    .append(otherText);
        } else {
            root.append(otherText)
                    .append(Text.literal(" > ").setStyle(gray))
                    .append(Text.literal("я").setStyle(selfStyle));
        }
        return root.append(Text.literal("] ").setStyle(gray))
                .append(Text.empty().setStyle(bodyStyle).append(body));
    }

    private String displayName(ServerPlayerEntity player) {
        String custom = customNicknameLookup.apply(player.getUuid());
        if (custom != null && !custom.isBlank()) {
            return custom.startsWith("#") ? custom : "#" + custom;
        }
        return player.getName().getString();
    }

    private void deliver(ServerPlayerEntity player, String tabId, Text formatted) {
        if (hasModClient.test(player.getUuid()) && ServerPlayNetworking.canSend(player, TabMessagePayload.ID)) {
            ServerPlayNetworking.send(player, new TabMessagePayload(tabId, formatted));
        } else {
            player.sendMessage(formatted, false);
        }
    }

    private Text formatPlayerMessage(ServerPlayerEntity sender, ChannelDefinition channel, String message) {
        return formatChannelMessage(sender, channel.id(), channel.format(), message);
    }

    public Text formatVoiceMessage(ServerPlayerEntity sender, String channelId, Text voice) {
        ChannelDefinition channel = config.get().channels().get(channelId);
        return formatChannelMessage(sender, channelId, channel == null ? "{player}: {message}" : channel.format(),
                "", null, voice);
    }

    private Text formatChannelMessage(ServerPlayerEntity sender, String channelId, String template, String message) {
        return formatChannelMessage(sender, channelId, template, message, null);
    }

    private Text formatChannelMessage(ServerPlayerEntity sender, String channelId, String template, String message, Text channelDisplay) {
        return formatChannelMessage(sender, channelId, template, message, channelDisplay, null);
    }

    private Text formatChannelMessage(ServerPlayerEntity sender, String channelId, String template, String message,
                                     Text channelDisplay, Text messageDisplay) {
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                displayName(sender),
                sender.getName().getString(),
                sender.getUuidAsString(),
                permissions.prefix(sender),
                permissions.suffix(sender),
                sender.getServerWorld().getRegistryKey().getValue().toString(),
                channelId,
                "",
                message,
                true, true, true, true
        );
        return formatter.format(template, ctx, channelDisplay, messageDisplay);
    }
}
