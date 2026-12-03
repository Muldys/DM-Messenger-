package dmmessenger.chat;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import dmmessenger.DMMessenger;
import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.database.SqliteStore;
import dmmessenger.format.ChatFormatter;
import dmmessenger.groups.GroupStore;
import dmmessenger.moderation.MuteDurationParser;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.permissions.PermissionService;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Routes chat messages across local, global, and admin channels.
 */
public final class ChatRouter {
    private final MinecraftServer server;
    private final Supplier<ConfigSnapshot> config;
    private final PermissionService permissions;
    private final Predicate<UUID> hasModClient;
    private final Function<UUID, SqliteStore.ActiveMute> activeMuteLookup;
    private final Function<UUID, String> customNicknameLookup;
    private final Predicate<UUID> isGlobalDefault;
    private final GroupStore groupStore;
    private final ChatFormatter formatter = new ChatFormatter();
    private ChannelMessageListener channelListener;
    private RequestGuard requestGuard;

    public void setRequestGuard(RequestGuard guard) { this.requestGuard = guard; }

    @FunctionalInterface
    public interface ChannelMessageListener {
        void onChannelMessage(String dialogId, String subType, UUID senderUuid, String senderName, String body, List<UUID> recipients);
    }

    public void setChannelListener(ChannelMessageListener channelListener) {
        this.channelListener = channelListener;
    }

    public ChatRouter(
            MinecraftServer server,
            Supplier<ConfigSnapshot> config,
            PermissionService permissions,
            Predicate<UUID> hasModClient,
            Function<UUID, SqliteStore.ActiveMute> activeMuteLookup,
            Function<UUID, String> customNicknameLookup,
            Predicate<UUID> isGlobalDefault,
            GroupStore groupStore
    ) {
        this.server = server;
        this.config = config;
        this.permissions = permissions;
        this.hasModClient = hasModClient;
        this.activeMuteLookup = activeMuteLookup;
        this.customNicknameLookup = customNicknameLookup;
        this.isGlobalDefault = isGlobalDefault;
        this.groupStore = groupStore;
        this.requestGuard = new RequestGuard(config.get().security());
    }

    public static boolean inLocalRange(double x1, double z1, double x2, double z2, double radius) {
        return Math.abs(x1 - x2) <= radius && Math.abs(z1 - z2) <= radius;
    }

    public void handleTabChat(ServerPlayerEntity sender, String tabId, String message) {
        if (!InputRules.text(tabId, InputRules.MAX_TARGET, false)
                || !InputRules.text(message, Math.min(config.get().messenger().maxMessageLength(), config.get().security().limits().maxTextLength()), false)) return;
        if ("admin".equals(tabId)) {
            handleAdminCommand(sender.getCommandSource(), message);
        } else if (tabId != null && tabId.startsWith("group:")) {
            try {
                long groupId = Long.parseLong(tabId.substring(6));
                sendGroupMessage(sender, groupId, message);
            } catch (NumberFormatException ignored) {
                handleChatMessage(sender, message);
            }
        } else {
            handleChatMessage(sender, message);
        }
    }

    private void sendGroupMessage(ServerPlayerEntity sender, long groupId, String message) {
        if (!acceptMessage(sender, message)) return;
        String body = EmojiCatalog.replaceAliases(message);
        SqliteStore.ActiveMute mute = activeMuteLookup.apply(sender.getUuid());
        if (mute != null && !permissions.allowed(sender, "dmmessenger.mute.bypass")) {
            sendMuteNotice(sender, mute);
            return;
        }
        groupStore.getGroupDetails(groupId).whenComplete((details, error) -> server.execute(() -> {
            if (error != null || details == null || sender.isDisconnected()) return;
            boolean isMember = details.members().stream()
                    .anyMatch(m -> m.playerUuid().equals(sender.getUuid()));
            if (!isMember) {
                deliver(sender, "general", Text.literal("§c[DM] Вы больше не состоите в группе «" + details.name() + "»."));
                return;
            }
            String template = config.get().groupChatFormat();
            Text groupName = dmmessenger.groups.GroupAppearance.renderName(details.name(), details.chatColor());
            Text formatted = formatChannelMessage(sender, "group:" + groupId, template, body, groupName);
            String tabId = "group:" + groupId;
            for (var member : details.members()) {
                ServerPlayerEntity target = server.getPlayerManager().getPlayer(member.playerUuid());
                if (target != null && hasModClient.test(target.getUuid())) {
                    deliver(target, tabId, formatted);
                }
            }
            DMMessenger.LOGGER.info("[Group:{}] {}: {}", details.name(), sender.getName().getString(), body);
            if (channelListener != null) {
                List<UUID> recips = details.members().stream().map(GroupStore.GroupMember::playerUuid).toList();
                channelListener.onChannelMessage(tabId, "group", sender.getUuid(), sender.getName().getString(), body, recips);
            }
        }));
    }

    public void handleChatMessage(ServerPlayerEntity sender, String rawMessage) {
        ChannelDefinition global = config.get().channels().get("global");
        handleGeneralChatMessage(sender, rawMessage, global != null && global.enabled()
                && isGlobalDefault.test(sender.getUuid()));
    }

    public void handleGeneralChatMessage(ServerPlayerEntity sender, String rawMessage, boolean selectedGlobal) {
        if (!acceptMessage(sender, rawMessage)) return;
        SqliteStore.ActiveMute mute = activeMuteLookup.apply(sender.getUuid());
        if (mute != null && !permissions.allowed(sender, "dmmessenger.mute.bypass")) {
            sendMuteNotice(sender, mute);
            return;
        }
        ConfigSnapshot snap = config.get();
        ChannelDefinition global = snap.channels().get("global");

        GeneralChatMessage routed = GeneralChatMessage.resolve(rawMessage, selectedGlobal,
                global != null && global.enabled() ? global.globalSymbol() : null);
        if (routed.text().isBlank()) return;
        String body = EmojiCatalog.replaceAliases(routed.text());
        if (routed.global()) {
            if (global != null && global.enabled()) sendGlobal(sender, snap, global, body);
            return;
        }

        ChannelDefinition local = snap.channels().get("local");
        if (local != null && local.enabled()) {
            sendLocal(sender, snap, local, body);
        }
    }

    public int handleAdminCommand(ServerCommandSource source, String message) {
        if (!InputRules.text(message, Math.min(config.get().messenger().maxMessageLength(), config.get().security().limits().maxTextLength()), false)) return 0;
        if (source.getPlayer() != null && !acceptMessage(source.getPlayer(), message)) return 0;
        message = EmojiCatalog.replaceAliases(message);
        ConfigSnapshot snap = config.get();
        ChannelDefinition admin = snap.channels().get("admin");
        if (admin == null || !admin.enabled()) return 0;

        if (!permissions.allowed(source, admin.sendPermission())) {
            source.sendError(Text.literal(snap.message("command.no_permission")));
            return 0;
        }

        ServerPlayerEntity sender = source.getPlayer();
        Text formatted;
        if (sender != null) {
            formatted = formatPlayerMessage(sender, admin, message);
        } else {
            ChatFormatter.Context ctx = new ChatFormatter.Context(
                    "Console", "00000000-0000-0000-0000-000000000000", "", "",
                    "server", admin.id(), "", message, true, true, true
            );
            formatted = formatter.format(admin.format(), ctx);
        }

        boolean moddedOnly = "modded_only".equals(admin.exposure());
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (!permissions.allowed(player, admin.readPermission())) continue;
            if (moddedOnly && !hasModClient.test(player.getUuid())) continue;
            deliver(player, "admin", formatted);
        }
        DMMessenger.LOGGER.info("[AdminChat] {}: {}", sender != null ? sender.getName().getString() : "Console", message);
        if (channelListener != null) {
            List<UUID> recips = new ArrayList<>();
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                if (permissions.allowed(p, admin.readPermission())) {
                    recips.add(p.getUuid());
                }
            }
            channelListener.onChannelMessage("admin", "admin",
                    sender != null ? sender.getUuid() : new UUID(0, 0),
                    sender != null ? sender.getName().getString() : "Console",
                    message, recips);
        }
        return 1;
    }

    public void notifyAdminSystem(String message) {
        if (message == null || message.isBlank()) return;
        ConfigSnapshot snap = config.get();
        ChannelDefinition adminSystem = snap.channels().get("admin_system");
        if (adminSystem == null || !adminSystem.enabled()) return;

        Text text = message.startsWith("[DM]")
                ? Text.literal("[DM]").setStyle(net.minecraft.text.Style.EMPTY.withColor(0xF5B942))
                        .append(Text.literal(message.substring(5)).setStyle(net.minecraft.text.Style.EMPTY.withColor(0xECEFF4)))
                : Text.literal(message);
        boolean moddedOnly = "modded_only".equals(adminSystem.exposure());
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (!permissions.allowed(player, adminSystem.readPermission())) continue;
            if (moddedOnly && !hasModClient.test(player.getUuid())) continue;
            deliver(player, "admin", text);
        }
    }

    private void sendLocal(ServerPlayerEntity sender, ConfigSnapshot snap, ChannelDefinition local, String message) {
        if (!permissions.allowed(sender, local.sendPermission())) {
            sender.sendMessage(Text.literal(snap.message("command.no_permission")), false);
            return;
        }

        Text formatted = formatPlayerMessage(sender, local, message);
        List<ServerPlayerEntity> receivers = new ArrayList<>();
        for (ServerPlayerEntity candidate : server.getPlayerManager().getPlayerList()) {
            if (candidate.getUuid().equals(sender.getUuid())) continue;
            if (!candidate.getServerWorld().getRegistryKey().equals(sender.getServerWorld().getRegistryKey())) continue;
            if (!permissions.allowed(candidate, local.readPermission())) continue;
            if (inLocalRange(sender.getX(), sender.getZ(), candidate.getX(), candidate.getZ(), local.radius())) {
                receivers.add(candidate);
            }
        }

        deliver(sender, "general", formatted);
        for (ServerPlayerEntity receiver : receivers) {
            deliver(receiver, "general", formatted);
        }
        if (receivers.isEmpty()) {
            deliver(sender, "general", Text.literal(snap.message("local.no_receivers")));
        }
        DMMessenger.LOGGER.info("[Local] {}: {}", sender.getName().getString(), message);
        if (channelListener != null) {
            List<UUID> recips = new ArrayList<>();
            recips.add(sender.getUuid());
            for (ServerPlayerEntity r : receivers) recips.add(r.getUuid());
            channelListener.onChannelMessage("general", "local", sender.getUuid(), sender.getName().getString(), message, recips);
        }
    }

    private void sendGlobal(ServerPlayerEntity sender, ConfigSnapshot snap, ChannelDefinition global, String message) {
        if (!permissions.allowed(sender, global.sendPermission())) {
            sender.sendMessage(Text.literal(snap.message("command.no_permission")), false);
            return;
        }

        Text formatted = formatPlayerMessage(sender, global, message);
        for (ServerPlayerEntity candidate : server.getPlayerManager().getPlayerList()) {
            if (!global.allDimensions()
                    && !candidate.getServerWorld().getRegistryKey().equals(sender.getServerWorld().getRegistryKey())) {
                continue;
            }
            if (!candidate.getUuid().equals(sender.getUuid())
                    && !permissions.allowed(candidate, global.readPermission())) {
                continue;
            }
            deliver(candidate, "general", formatted);
        }
        DMMessenger.LOGGER.info("[Global] {}: {}", sender.getName().getString(), message);
        if (channelListener != null) {
            List<UUID> recips = new ArrayList<>();
            for (ServerPlayerEntity candidate : server.getPlayerManager().getPlayerList()) {
                if (!global.allDimensions()
                        && !candidate.getServerWorld().getRegistryKey().equals(sender.getServerWorld().getRegistryKey())) {
                    continue;
                }
                if (!candidate.getUuid().equals(sender.getUuid())
                        && !permissions.allowed(candidate, global.readPermission())) {
                    continue;
                }
                recips.add(candidate.getUuid());
            }
            channelListener.onChannelMessage("general", "global", sender.getUuid(), sender.getName().getString(), message, recips);
        }
    }

    public void sendMuteNotice(ServerPlayerEntity sender, SqliteStore.ActiveMute mute) {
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

    private boolean acceptMessage(ServerPlayerEntity sender, String message) {
        if (!InputRules.text(message, Math.min(config.get().messenger().maxMessageLength(), config.get().security().limits().maxTextLength()), false)) return false;
        if (requestGuard.allow(sender.getUuid(), RequestGuard.Action.CHAT)) return true;
        if (requestGuard.shouldNotify(sender.getUuid())) sender.sendMessage(Text.translatableWithFallback(
                "dmmessenger.security.throttled", "[DM] Слишком много запросов. Повторите позже."), false);
        return false;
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
