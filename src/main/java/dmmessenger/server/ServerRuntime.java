package dmmessenger.server;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.luckperms.api.LuckPermsProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import dmmessenger.DMMessenger;
import dmmessenger.chat.ChatRouter;
import dmmessenger.chat.EmojiCatalog;
import dmmessenger.config.ConfigLoader;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.config.TabDefinition;
import dmmessenger.database.SqliteStore;
import dmmessenger.groups.GroupStore;
import dmmessenger.messenger.MessengerStore;
import dmmessenger.messenger.VoiceStorage;
import dmmessenger.messenger.VoiceMessageCodec;
import dmmessenger.moderation.MuteDurationParser;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.GroupDetailsPayload;
import dmmessenger.network.GroupsSnapshotPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import dmmessenger.network.OpenGroupsGuiPayload;
import dmmessenger.network.OpenMessengerPayload;
import dmmessenger.network.TabMessagePayload;
import dmmessenger.network.TabsSyncPayload;
import dmmessenger.network.VoiceDataPayload;
import dmmessenger.network.VoiceRequestPayload;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.permissions.PermissionService;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import static dmmessenger.security.RequestGuard.Action.*;
import dmmessenger.reports.ReportsGui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class ServerRuntime implements AutoCloseable {
    private final MinecraftServer server;
    private final Path configDirectory;
    private final ConfigLoader loader;
    private final AtomicReference<ConfigSnapshot> config;
    private final SqliteStore database;
    private final GroupStore groups;
    private final MessengerStore messenger;
    private final PermissionService permissions;
    private final ChatRouter chat;
    private final Map<UUID, Integer> clientSessions = new HashMap<>();
    private final Map<UUID, SqliteStore.ActiveMute> activeMutes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> customNicknames = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> lastPmPeer = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Boolean> pmEnabledMap = new java.util.concurrent.ConcurrentHashMap<>();
    private final RequestGuard requestGuard;
    private final Map<Path, VoiceStorage> voiceStorages = new java.util.concurrent.ConcurrentHashMap<>();
    private final dmmessenger.security.InFlightGate voiceDownloads = new dmmessenger.security.InFlightGate();
    private final java.util.Set<UUID> globalDefaultPlayers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long restartAtMillis;
    private volatile long lastRestartAnnouncedSec = -1L;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ThreadPoolExecutor files = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), task -> new Thread(task, "dmmessenger-config"));

    private ServerRuntime(MinecraftServer server, Path configDirectory, ConfigLoader loader, ConfigSnapshot snapshot, SqliteStore database) {
        this.server = server;
        this.configDirectory = configDirectory;
        this.loader = loader;
        this.config = new AtomicReference<>(snapshot);
        this.requestGuard = new RequestGuard(snapshot.security());
        this.database = database;
        this.groups = new GroupStore(database);
        this.groups.configurePasswords(snapshot.security().passwords());
        this.messenger = new MessengerStore(database);
        this.permissions = new PermissionService(LuckPermsProvider.get(), config::get);
        this.chat = new ChatRouter(server, config::get, permissions, this::hasClient,
                this::activeMute, customNicknames::get, globalDefaultPlayers::contains, groups);
        this.chat.setChannelListener(this::onChannelMessage);
        this.chat.setRequestGuard(this.requestGuard);
    }

    public static ServerRuntime start(MinecraftServer server, Path directory) {
        // Resolve the provider before constructing background resources.
        LuckPermsProvider.get();
        ConfigLoader loader = new ConfigLoader(directory);
        ConfigSnapshot snapshot = CompletableFuture.supplyAsync(loader::load).join();
        var options = snapshot.database();
        SqliteStore database = new SqliteStore(directory.resolve(options.file()),
                options.busyTimeoutMillis(), options.queueCapacity());
        try {
            // Startup only: the server is not accepting gameplay yet.
            database.initialize().join();
            ServerRuntime runtime = new ServerRuntime(server, directory, loader, snapshot, database);
            runtime.activeMutes.putAll(database.loadActiveMutes().join());
            runtime.customNicknames.putAll(database.loadCustomNicknames().join());
            runtime.pmEnabledMap.putAll(runtime.messenger.loadPmSettings().join());
            DMMessenger.LOGGER.info("{} SQLite {}, схема V008; {} каналов, {} вкладок, {} активных мутов",
                    snapshot.message("system.ready"), database.engineVersion(),
                    snapshot.channels().size(), snapshot.tabs().size(), runtime.activeMutes.size());
            return runtime;
        } catch (Throwable error) {
            try { database.close(); } catch (Throwable close) { error.addSuppressed(close); }
            throw error;
        }
    }

    public PermissionService permissions() { return permissions; }
    public ChatRouter chat() { return chat; }
    public boolean hasClient(UUID player) { return clientSessions.containsKey(player); }
    public void registerClient(UUID player, int capabilities) { clientSessions.put(player, capabilities); }
    public void unregisterClient(UUID player) { clientSessions.remove(player); }

    public boolean acceptHandshake(UUID player) { return !closed.get() && requestGuard.allow(player, HELLO); }

    private boolean allowRequest(ServerPlayerEntity player, RequestGuard.Action action) {
        if (requestGuard.allow(player.getUuid(), action)) return true;
        notifyThrottled(player);
        return false;
    }

    private void notifyThrottled(ServerPlayerEntity player) {
        if (requestGuard.shouldNotify(player.getUuid())) player.sendMessage(Text.translatableWithFallback(
                "dmmessenger.security.throttled", "[DM] Слишком много запросов. Повторите позже."), false);
    }

    public void syncTabs(ServerPlayerEntity player) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, TabsSyncPayload.ID)) return;
        List<TabsSyncPayload.TabEntry> baseTabs = new ArrayList<>();
        for (TabDefinition tab : config.get().tabs()) {
            if (permissions.allowed(player, tab.permission())) {
                baseTabs.add(new TabsSyncPayload.TabEntry(
                        tab.id(), tab.displayName(), tab.defaultChannel(), tab.unreadCounter()));
            }
        }
        groups.listPlayerGroups(player.getUuid()).whenComplete((playerGroups, error) -> server.execute(() -> {
            if (closed.get() || player.isDisconnected() || !hasClient(player.getUuid())) return;
            List<TabsSyncPayload.TabEntry> allTabs = new ArrayList<>(baseTabs);
            if (error == null && playerGroups != null) {
                for (GroupStore.GroupInfo g : playerGroups) {
                    allTabs.add(new TabsSyncPayload.TabEntry("group:" + g.id(), g.name(), "group:" + g.id(), true, g.chatColor()));
                }
            }
            ServerPlayNetworking.send(player, new TabsSyncPayload(allTabs));
        }));
    }

    public int openGroupsGui(ServerCommandSource source) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, OpenGroupsGuiPayload.ID)) {
            source.sendError(Text.literal("§c[DM] Интерфейс групп требует клиентский мод DM Messenger."));
            return 0;
        }
        ServerPlayNetworking.send(player, new OpenGroupsGuiPayload((int) (System.currentTimeMillis() & 0x7FFFFFFF)));
        sendGroupsSnapshot(player, "", "", false);
        return 1;
    }

    public void handleGroupAction(ServerPlayerEntity player, GroupActionPayload payload) {
        if (closed.get() || !permissions.allowed(player, "dmmessenger.groups.use")) return;
        if (!InputRules.text(payload.action(), InputRules.MAX_ACTION, false)
                || !InputRules.text(payload.arg1(), 512, true)
                || !InputRules.text(payload.arg2(), InputRules.MAX_PASSWORD, true)) return;
        RequestGuard.Action budget = switch (payload.action()) {
            case "LIST_MY", "SEARCH", "GET_DETAILS" -> READ;
            case "CREATE" -> GROUP_CREATE;
            case "JOIN", "SET_PASSWORD" -> PASSWORD_TRY;
            case "ADMIN_JOIN", "LEAVE", "RENAME", "SET_COLOR", "SET_MODERATOR", "SET_VOICE", "KICK", "TRANSFER", "DELETE", "ADMIN_DELETE" -> GROUP_WRITE;
            default -> null;
        };
        if (budget == null || !allowRequest(player, budget)) return;
        if (("SET_PASSWORD".equals(payload.action()) || "JOIN".equals(payload.action()))
                && payload.arg1().length() > config.get().security().passwords().maxLength()) return;
        if ("SEARCH".equals(payload.action()) && payload.arg1().length() > config.get().security().limits().maxSearchLength()) return;
        if (("CREATE".equals(payload.action()) || "RENAME".equals(payload.action()))
                && payload.arg1().length() > config.get().security().limits().maxGroupNameRawLength()) return;
        String action = payload.action();
        long groupId = payload.groupId();
        String arg1 = payload.arg1() != null ? payload.arg1() : "";
        String arg2 = payload.arg2() != null ? payload.arg2() : "";

        switch (action) {
            case "LIST_MY" -> sendGroupsSnapshot(player, "", "", false);
            case "SEARCH" -> sendGroupsSnapshot(player, arg1, "", false);
            case "CREATE" -> groups.createGroup(player.getUuid(), player.getName().getString(), arg1, arg2)
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", false));
            case "JOIN" -> groups.joinGroup(groupId, player.getUuid(), player.getName().getString(), arg1)
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", false));
            case "ADMIN_JOIN" -> {
                if (!permissions.allowed(player, "dmmessenger.group.admin.delete")) {
                    sendGroupsSnapshot(player, "", "Нет прав (dmmessenger.group.admin.delete).", true);
                    return;
                }
                groups.adminJoinGroup(groupId, player.getUuid(), player.getName().getString())
                        .whenComplete((res, err) -> {
                            if (err == null && res != null && res.ok()) {
                                DMMessenger.LOGGER.info("[Admin] {} joined group {}", player.getName().getString(), groupId);
                            }
                            finishGroupMutation(player, res, err, "", false);
                        });
            }
            case "LEAVE" -> groups.leaveGroup(groupId, player.getUuid())
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", false));
            case "GET_DETAILS" -> groups.getGroupDetails(groupId).whenComplete((details, err) -> server.execute(() -> {
                if (closed.get() || player.isDisconnected() || err != null || details == null) return;
                if (details.members().stream().noneMatch(m -> m.playerUuid().equals(player.getUuid()))) return;
                sendGroupDetails(player, details);
            }));
            case "RENAME" -> groups.renameGroup(groupId, player.getUuid(), arg1)
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            case "SET_PASSWORD" -> groups.setPassword(groupId, player.getUuid(), arg1)
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            case "SET_COLOR" -> groups.setChatColor(groupId, player.getUuid(), arg1)
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            case "SET_MODERATOR" -> {
                UUID targetUuid = parseUuidSafe(arg1);
                if (targetUuid == null || (!"true".equals(arg2) && !"false".equals(arg2))) return;
                groups.setModerator(groupId, player.getUuid(), targetUuid, Boolean.parseBoolean(arg2))
                        .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            }
            case "SET_VOICE" -> {
                if (!"true".equals(arg1) && !"false".equals(arg1)) return;
                groups.setVoiceEnabled(groupId, player.getUuid(), Boolean.parseBoolean(arg1))
                        .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            }
            case "KICK" -> {
                UUID targetUuid = parseUuidSafe(arg1);
                if (targetUuid == null) return;
                groups.kickMember(groupId, player.getUuid(), targetUuid)
                        .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            }
            case "TRANSFER" -> {
                UUID targetUuid = parseUuidSafe(arg1);
                if (targetUuid == null) return;
                groups.transferOwnership(groupId, player.getUuid(), targetUuid)
                        .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", true));
            }
            case "DELETE" -> groups.deleteGroup(groupId, player.getUuid())
                    .whenComplete((res, err) -> finishGroupMutation(player, res, err, "", false));
            case "ADMIN_DELETE" -> {
                if (!permissions.allowed(player, "dmmessenger.group.admin.delete")) {
                    sendGroupsSnapshot(player, "", "Нет прав (dmmessenger.group.admin.delete).", true);
                    return;
                }
                groups.adminDeleteGroup(groupId).whenComplete((res, err) -> {
                    if (err == null && res != null && res.ok() && res.details() != null) {
                        DMMessenger.LOGGER.info("[Admin] {} deleted group {} ({})",
                                player.getName().getString(), groupId, res.details().name());
                    }
                    finishGroupMutation(player, res, err, arg1, false);
                });
            }
            default -> { }
        }
    }

    private void finishGroupMutation(
            ServerPlayerEntity actor, GroupStore.ActionResult res, Throwable err,
            String searchQuery, boolean sendDetails) {
        server.execute(() -> {
            if (closed.get() || actor.isDisconnected()) return;
            if (err != null || res == null) {
                DMMessenger.LOGGER.error("Ошибка операции с группой для {}", actor.getName().getString(), err);
                sendGroupsSnapshot(actor, searchQuery, "Ошибка при выполнении операции с группой.", true);
                return;
            }
            if (res.ok()) {
                for (UUID uuid : res.affectedPlayers()) {
                    ServerPlayerEntity affected = server.getPlayerManager().getPlayer(uuid);
                    if (affected != null) {
                        syncTabs(affected);
                        sendMessengerDialogs(affected, "");
                        if (sendDetails && res.details() != null && !uuid.equals(actor.getUuid())
                                && res.details().members().stream().anyMatch(m -> m.playerUuid().equals(uuid))) {
                            sendGroupDetails(affected, res.details());
                        }
                    }
                }
                if (sendDetails && res.details() != null) {
                    sendGroupDetails(actor, res.details());
                }
            }
            sendGroupsSnapshot(actor, searchQuery, res.message(), !res.ok());
        });
    }

    private void sendGroupsSnapshot(
            ServerPlayerEntity player, String searchQuery, String statusMessage, boolean isError) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, GroupsSnapshotPayload.ID)) return;
        var myFuture = groups.listPlayerGroups(player.getUuid());
        var searchFuture = groups.searchGroups(player.getUuid(), searchQuery, 40);
        CompletableFuture.allOf(myFuture, searchFuture).whenComplete((v, err) -> server.execute(() -> {
            if (closed.get() || player.isDisconnected()) return;
            if (err != null) return;
            List<GroupsSnapshotPayload.GroupEntry> my = myFuture.join().stream()
                    .map(ServerRuntime::toGroupEntry).toList();
            List<GroupsSnapshotPayload.GroupEntry> found = searchFuture.join().stream()
                    .map(ServerRuntime::toGroupEntry).toList();
            boolean canAdminDelete = permissions.allowed(player, "dmmessenger.group.admin.delete");
            ServerPlayNetworking.send(player, new GroupsSnapshotPayload(
                    config.get().maxGroupsPerPlayer(), my, found,
                    statusMessage != null ? statusMessage : "", isError, canAdminDelete));
        }));
    }

    private void sendGroupDetails(ServerPlayerEntity player, GroupStore.GroupDetails details) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, GroupDetailsPayload.ID)) return;
        List<GroupDetailsPayload.MemberEntry> members = details.members().stream()
                .map(m -> new GroupDetailsPayload.MemberEntry(m.playerUuid().toString(), m.playerName(), m.moderator()))
                .toList();
        ServerPlayNetworking.send(player, new GroupDetailsPayload(
                details.id(), details.name(), details.ownerUuid().toString(),
                details.ownerName(), details.hasPassword(), details.voiceEnabled(), details.chatColor(), members));
    }

    private static GroupsSnapshotPayload.GroupEntry toGroupEntry(GroupStore.GroupInfo g) {
        return new GroupsSnapshotPayload.GroupEntry(
                g.id(), g.name(), g.ownerUuid().toString(), g.ownerName(),
                g.hasPassword(), g.memberCount(), g.isMember(), g.chatColor());
    }

    private static UUID parseUuidSafe(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public int status(ServerCommandSource source) {
        String text = config.get().message("command.status")
                .replace("{sqlite}", database.engineVersion())
                .replace("{channels}", Integer.toString(config.get().channels().size()))
                .replace("{clients}", Integer.toString(clientSessions.size()));
        source.sendFeedback(() -> Text.literal(text), false);
        return 1;
    }

    public int setChatMode(ServerCommandSource source, String modeOrNull) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        boolean targetGlobal;
        if (modeOrNull == null || modeOrNull.isBlank()) {
            targetGlobal = !globalDefaultPlayers.contains(player.getUuid());
        } else {
            String lower = modeOrNull.trim().toLowerCase(java.util.Locale.ROOT);
            if ("global".equals(lower) || "g".equals(lower)) {
                targetGlobal = true;
            } else if ("local".equals(lower) || "l".equals(lower)) {
                targetGlobal = false;
            } else {
                source.sendError(Text.literal("§c[DM] Используйте: /chatmode <local|global>"));
                return 0;
            }
        }
        if (targetGlobal) {
            if (!permissions.allowed(player, "dmmessenger.global.send")) {
                source.sendError(Text.literal(config.get().message("command.no_permission")));
                return 0;
            }
            globalDefaultPlayers.add(player.getUuid());
            source.sendFeedback(() -> Text.literal("§6[DM] §fОсновной чат переключён на §bГлобальный§f."), false);
        } else {
            globalDefaultPlayers.remove(player.getUuid());
            source.sendFeedback(() -> Text.literal("§6[DM] §fОсновной чат переключён на §aЛокальный§f."), false);
        }
        return 1;
    }

    public int setCustomNickname(ServerCommandSource source, String rawNickname) {
        if (closed.get() || rawNickname == null || rawNickname.isBlank()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        String trimmed = rawNickname.trim();
        if ("reset".equalsIgnoreCase(trimmed)) {
            customNicknames.remove(player.getUuid());
            database.setCustomNickname(player.getUuid(), player.getName().getString(), null)
                    .whenComplete((v, err) -> server.execute(() -> {
                        if (closed.get()) return;
                        if (err != null) {
                            source.sendError(Text.literal("§c[DM] Не удалось сбросить ник в БД."));
                        } else {
                            source.sendFeedback(() -> Text.literal("§6[DM] §fВаш ник сброшен на стандартный: §e"
                                    + player.getName().getString()), false);
                        }
                    }));
            return 1;
        }
        customNicknames.put(player.getUuid(), trimmed);
        database.setCustomNickname(player.getUuid(), player.getName().getString(), trimmed)
                .whenComplete((v, err) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (err != null) {
                        source.sendError(Text.literal("§c[DM] Не удалось сохранить ник в БД."));
                    } else {
                        String shown = trimmed.startsWith("#") ? trimmed : "#" + trimmed;
                        Text preview = dmmessenger.format.ChatFormatter.parseLegacy(shown, true, true, true, true);
                        source.sendFeedback(() -> Text.literal("§6[DM] §fВаш новый отображаемый ник: ")
                                .append(preview), false);
                    }
                }));
        return 1;
    }

    public int scheduleRestart(ServerCommandSource source, String timeArg) {
        if (closed.get() || timeArg == null || timeArg.isBlank()) return 0;
        String arg = timeArg.trim();
        if ("cancel".equalsIgnoreCase(arg)) {
            if (this.restartAtMillis <= 0L) {
                source.sendFeedback(() -> Text.literal("§6[DM] §7Активный таймер рестарта не установлен."), false);
                return 0;
            }
            this.restartAtMillis = 0L;
            this.lastRestartAnnouncedSec = -1L;
            broadcastSystem("§a[DM] Запланированный рестарт сервера отменён.");
            return 1;
        }

        Long durationMillis = MuteDurationParser.parseDurationMillis(arg);
        if (durationMillis == null) {
            try {
                long seconds = Long.parseLong(arg);
                if (seconds > 0 && seconds <= 86_400L) {
                    durationMillis = seconds * 1000L;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (durationMillis == null || durationMillis < 1000L) {
            source.sendError(Text.literal("§c[DM] Укажите время (например: 30s, 5m, 1h или число секунд) либо cancel."));
            return 0;
        }

        this.restartAtMillis = System.currentTimeMillis() + durationMillis;
        this.lastRestartAnnouncedSec = -1L;
        String formatted = MuteDurationParser.formatDuration(durationMillis);
        DMMessenger.LOGGER.info("[Restart] Scheduled in {} by {}", formatted, source.getName());
        broadcastSystem("§e[DM] Внимание! Сервер перезапустится через §f" + formatted + "§e.");
        return 1;
    }

    public void tick() {
        long target = this.restartAtMillis;
        if (target <= 0L || closed.get()) return;
        long remaining = target - System.currentTimeMillis();
        if (remaining <= 0L) {
            this.restartAtMillis = 0L;
            broadcastSystem("§c[DM] Перезапуск сервера...");
            DMMessenger.LOGGER.info("[Restart] Stopping server now");
            server.stop(false);
            return;
        }
        long sec = (remaining + 999L) / 1000L;
        if (sec != this.lastRestartAnnouncedSec
                && (sec == 300 || sec == 180 || sec == 60 || sec == 30 || sec == 10 || (sec >= 1 && sec <= 5))) {
            this.lastRestartAnnouncedSec = sec;
            broadcastSystem("§e[DM] Рестарт сервера через §f" + MuteDurationParser.formatDuration(sec * 1000L) + "§e.");
        }
    }

    private void broadcastSystem(String message) {
        Text text = Text.literal(message);
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            p.sendMessage(text, false);
        }
    }

    public int createReport(ServerCommandSource source, String body) {
        if (closed.get() || body == null || body.isBlank()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        String dim = player.getServerWorld().getRegistryKey().getValue().toString();
        database.createReport(player.getUuid(), player.getName().getString(), body.trim(),
                dim, player.getX(), player.getY(), player.getZ())
                .whenComplete((id, error) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (error != null) {
                        DMMessenger.LOGGER.error("Не удалось создать репорт", error);
                        source.sendError(Text.literal("DM Messenger: не удалось сохранить репорт."));
                    } else {
                        source.sendFeedback(() -> Text.literal("§6[DM] §fРепорт #" + id + " создан §7(статус: §eОткрыт§7)."), false);
                        chat.notifyAdminSystem(config.get().message("report.admin_notification"));
                    }
                }));
        return 1;
    }

    public int listReports(ServerCommandSource source) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        boolean canViewAll = player == null || permissions.allowed(player, "dmmessenger.report.view.all");
        UUID filter = canViewAll ? null : player.getUuid();
        if (player != null) {
            boolean canManageStatus = permissions.allowed(player, "dmmessenger.report.status");
            boolean canTeleport = permissions.allowed(player, "dmmessenger.report.teleport");
            ReportsGui.open(player, database, filter, canManageStatus, canTeleport);
            return 1;
        }
        database.listReports(filter, 10).whenComplete((reports, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Не удалось получить список репортов", error);
                source.sendError(Text.literal("DM Messenger: ошибка чтения репортов."));
                return;
            }
            if (reports.isEmpty()) {
                source.sendFeedback(() -> Text.literal("Репортов пока нет."), false);
                return;
            }
            source.sendFeedback(() -> Text.literal("=== Репорты (последние " + reports.size() + ") ==="), false);
            for (var r : reports) {
                source.sendFeedback(() -> Text.literal(
                        "#" + r.id() + " [" + r.status() + "] " + r.authorName() + ": " + r.body()), false);
            }
        }));
        return 1;
    }

    public int openMyReports(ServerCommandSource source) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        ReportsGui.open(player, database, player.getUuid(), false, false);
        return 1;
    }

    public void onPlayerJoin(ServerPlayerEntity player) {
        if (closed.get() || !config.get().messenger().noticeOnJoin()) return;
        messenger.countTotalUnread(player.getUuid()).whenComplete((count, err) -> server.execute(() -> {
            if (closed.get() || player.isDisconnected() || err != null || count == null || count <= 0) return;
            player.sendMessage(Text.literal("§6[DM] §fУ вас §e" + count
                    + " §fнепрочитанных ЛС. Откройте §b/messenger§f."), false);
        }));
    }

    public int openMessenger(ServerCommandSource source, String initialPeerNameOrNull) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        if (!config.get().messenger().enabled()) {
            source.sendError(Text.literal("§c[DM] Мессенджер отключён в настройках."));
            return 0;
        }
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, OpenMessengerPayload.ID)) {
            source.sendError(Text.literal("§c[DM] Интерфейс мессенджера требует клиентский мод DM Messenger."));
            return 0;
        }
        String peerUuid = "";
        String peerName = "";
        if (initialPeerNameOrNull != null && !initialPeerNameOrNull.isBlank()) {
            var resolved = resolvePlayerIdentity(initialPeerNameOrNull.trim());
            if (resolved != null && !resolved.id().equals(player.getUuid())) {
                peerUuid = resolved.id().toString();
                peerName = resolved.name();
            }
        }
        ServerPlayNetworking.send(player, new OpenMessengerPayload(peerUuid, peerName));
        sendMessengerDialogs(player, "");
        if (!peerUuid.isEmpty()) {
            UUID targetUuid = UUID.fromString(peerUuid);
            sendMessengerHistory(player, targetUuid, peerName, 0L);
            markDialogReadAndNotify(player, targetUuid);
        }
        return 1;
    }

    public int togglePrivateMessages(ServerCommandSource source) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) return 0;
        boolean currentlyEnabled = pmEnabledMap.getOrDefault(player.getUuid(), true);
        boolean next = !currentlyEnabled;
        pmEnabledMap.put(player.getUuid(), next);
        messenger.setPmEnabled(player.getUuid(), player.getName().getString(), next)
                .whenComplete((v, err) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (err != null) {
                        source.sendError(Text.literal("§c[DM] Ошибка сохранения настройки ЛС."));
                    } else if (next) {
                        source.sendFeedback(() -> Text.literal("§6[DM] §fЛичные сообщения §aвключены§f."), false);
                    } else {
                        source.sendFeedback(() -> Text.literal("§6[DM] §fЛичные сообщения §cвыключены§f."), false);
                    }
                }));
        return 1;
    }

    public int replyPrivateMessage(ServerCommandSource source, String message) {
        if (closed.get() || message == null || message.isBlank()) return 0;
        ServerPlayerEntity sender = source.getPlayer();
        if (sender == null) return 0;
        String peer = lastPmPeer.get(sender.getUuid());
        if (peer == null || peer.isBlank()) {
            source.sendError(Text.literal("§c[DM] Некому отвечать — у вас ещё не было диалогов."));
            return 0;
        }
        return sendPrivateMessage(source, peer, message);
    }

    public int sendPrivateMessage(ServerCommandSource source, String targetName, String message) {
        if (closed.get() || message == null || message.isBlank()) return 0;
        ServerPlayerEntity sender = source.getPlayer();
        if (sender == null) {
            source.sendError(Text.literal("Команда доступна только игроку."));
            return 0;
        }
        var resolved = resolvePlayerIdentity(targetName);
        if (resolved == null) {
            source.sendError(Text.literal("§c[DM] Игрок " + targetName + " не найден."));
            return 0;
        }
        return deliverPrivateAndPersist(sender, resolved.id(), resolved.name(), message, false);
    }

    private int deliverPrivateAndPersist(
            ServerPlayerEntity sender, UUID targetUuid, String targetName, String message, boolean fromGui) {
        if (!InputRules.text(message, Math.min(config.get().messenger().maxMessageLength(),
                        config.get().security().limits().maxTextLength()), false)
                || !allowRequest(sender, CHAT)) return 0;
        var privateChannel = config.get().channels().get("private");
        if (privateChannel != null && !privateChannel.enabled()) {
            sender.sendMessage(Text.literal("§c[DM] Личные сообщения отключены."), false);
            return 0;
        }
        SqliteStore.ActiveMute mute = activeMute(sender.getUuid());
        if (mute != null && !permissions.allowed(sender, "dmmessenger.mute.bypass")) {
            chat.sendMuteNotice(sender, mute);
            return 0;
        }
        if (targetUuid.equals(sender.getUuid())) {
            sender.sendMessage(Text.literal("§c[DM] Нельзя отправить личное сообщение самому себе."), false);
            return 0;
        }
        int maxLen = config.get().messenger().maxMessageLength();
        String trimmed = EmojiCatalog.replaceAliases(message).trim();
        if (trimmed.isEmpty()) return 0;
        if (trimmed.length() > maxLen) {
            trimmed = trimmed.substring(0, maxLen);
        }
        String finalMsg = trimmed;

        if (!pmEnabledMap.getOrDefault(targetUuid, true)
                && !permissions.allowed(sender, "dmmessenger.private.bypass.toggle")) {
            sender.sendMessage(Text.literal("§c" + config.get().message("private.disabled")), false);
            return 0;
        }

        database.isIgnored(targetUuid, sender.getUuid()).whenComplete((ignored, error) -> server.execute(() -> {
            if (closed.get() || sender.isDisconnected()) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Ошибка проверки чёрного списка", error);
                sender.sendMessage(Text.literal("§c[DM] Не удалось отправить сообщение."), false);
                return;
            }
            if (Boolean.TRUE.equals(ignored) && !permissions.allowed(sender, "dmmessenger.private.bypass.ignore")) {
                sender.sendMessage(Text.literal("§cВы в чёрном списке у игрока " + targetName), false);
                return;
            }

            ServerPlayerEntity onlineTarget = server.getPlayerManager().getPlayer(targetUuid);
            String exactTargetName = onlineTarget != null ? onlineTarget.getName().getString() : targetName;
            String senderName = sender.getName().getString();

            lastPmPeer.put(sender.getUuid(), exactTargetName);
            lastPmPeer.put(targetUuid, senderName);

            messenger.saveMessage(sender.getUuid(), senderName, targetUuid, exactTargetName, finalMsg, null, false)
                    .whenComplete((saved, saveErr) -> server.execute(() -> {
                        if (closed.get() || sender.isDisconnected()) return;
                        if (saveErr != null) {
                            DMMessenger.LOGGER.error("Ошибка сохранения ЛС в SQLite", saveErr);
                            sender.sendMessage(Text.literal("§c[DM] Ошибка сохранения сообщения."), false);
                            return;
                        }
                        if (onlineTarget != null) {
                            chat.deliverPrivateMessage(sender, onlineTarget, finalMsg);
                        } else {
                            chat.deliverOfflinePrivateMessage(sender, exactTargetName, finalMsg);
                        }
                        pushMessengerEvent(sender, targetUuid, exactTargetName, saved, true);
                        if (onlineTarget != null) {
                            pushMessengerEvent(onlineTarget, sender.getUuid(), senderName, saved, false);
                        }
                        if (fromGui) {
                            sendMessengerDialogs(sender, "");
                        }
                    }));
        }));
        return 1;
    }

    public void handleMessengerAction(ServerPlayerEntity player, MessengerActionPayload payload) {
        if (closed.get() || !config.get().messenger().enabled()
                || !permissions.allowed(player, "dmmessenger.private.send")) {
            return;
        }
        if (!InputRules.text(payload.action(), InputRules.MAX_ACTION, false)
                || !InputRules.text(payload.targetUuid(), InputRules.MAX_TARGET, true)
                || !InputRules.text(payload.text(), InputRules.MAX_TEXT, true)
                || payload.beforeId() < 0) return;
        RequestGuard.Action budget = switch (payload.action()) {
            case "LOAD_DIALOGS", "LOAD_HISTORY", "MARK_READ", "OPEN_BY_NAME", "SEND_TEXT" -> READ;
            case "DELETE_MSG_ME", "DELETE_MSG_ALL", "CLEAR_HISTORY", "DELETE_DIALOG" -> GROUP_WRITE;
            default -> null;
        };
        if (budget == null || !allowRequest(player, budget)) return;
        if ("LOAD_DIALOGS".equals(payload.action())
                && payload.text().length() > config.get().security().limits().maxSearchLength()) return;
        String action = payload.action();
        String target = payload.targetUuid() != null ? payload.targetUuid() : "";
        String text = payload.text() != null ? payload.text() : "";

        switch (action) {
            case "LOAD_DIALOGS" -> sendMessengerDialogs(player, text);
            case "LOAD_HISTORY" -> {
                if (MessengerStore.isChannelDialog(target)) {
                    sendChannelHistory(player, target, payload.beforeId());
                    messenger.markChannelRead(player.getUuid(), target);
                } else {
                    UUID peerUuid = parseUuidSafe(target);
                    if (peerUuid == null) return;
                    String peerName = resolveNameByUuid(peerUuid);
                    sendMessengerHistory(player, peerUuid, peerName, payload.beforeId());
                    markDialogReadAndNotify(player, peerUuid);
                }
            }
            case "MARK_READ" -> {
                if (MessengerStore.isChannelDialog(target)) {
                    messenger.markChannelRead(player.getUuid(), target);
                } else {
                    UUID peerUuid = parseUuidSafe(target);
                    if (peerUuid != null) markDialogReadAndNotify(player, peerUuid);
                }
            }
            case "SEND_TEXT" -> {
                if ("general:local".equals(target) || "general:global".equals(target)) {
                    chat.handleGeneralChatMessage(player, text, "general:global".equals(target));
                } else if (MessengerStore.isChannelDialog(target)) {
                    if ("general".equals(target)) {
                        chat.handleChatMessage(player, text);
                    } else if ("admin".equals(target)) {
                        chat.handleTabChat(player, "admin", text);
                    } else if (target.startsWith("group:")) {
                        chat.handleTabChat(player, target, text);
                    }
                } else {
                    UUID peerUuid = parseUuidSafe(target);
                    if (peerUuid == null) return;
                    deliverPrivateAndPersist(player, peerUuid, resolveNameByUuid(peerUuid), text, true);
                }
            }
            case "OPEN_BY_NAME" -> openMessenger(player.getCommandSource(), text);
            case "DELETE_MSG_ME" -> {
                if (target.isEmpty() || payload.beforeId() <= 0) return;
                messenger.hideMessageForMe(player.getUuid(), target, payload.beforeId());
            }
            case "DELETE_MSG_ALL" -> {
                if (MessengerStore.isChannelDialog(target) || payload.beforeId() <= 0) return;
                messenger.deletePrivateMessageForAll(player.getUuid(), payload.beforeId())
                        .whenComplete((peerUuid, err) -> server.execute(() -> {
                            if (closed.get() || err != null || peerUuid == null) return;
                            ServerPlayerEntity peer = server.getPlayerManager().getPlayer(peerUuid);
                            if (peer != null && hasClient(peer.getUuid())
                                    && ServerPlayNetworking.canSend(peer, MessengerEventPayload.ID)) {
                                ServerPlayNetworking.send(peer, new MessengerEventPayload(
                                        player.getUuid().toString(), player.getName().getString(), "", true,
                                        new MessengerHistoryPayload.MessageEntry(
                                                -2L, false, String.valueOf(payload.beforeId()), 0, 0, 0, true)));
                            }
                        }));
            }
            case "CLEAR_HISTORY" -> {
                if (target.isEmpty()) return;
                messenger.clearOrDeleteDialog(player.getUuid(), target, false);
            }
            case "DELETE_DIALOG" -> {
                if (target.isEmpty()) return;
                messenger.clearOrDeleteDialog(player.getUuid(), target, true);
            }
            default -> { }
        }
    }

    private void onChannelMessage(
            String dialogId, String subType, UUID senderUuid, String senderName, String body, List<UUID> recipients) {
        if (closed.get()) return;
        String cType = "general".equals(dialogId) ? "general" : ("admin".equals(dialogId) ? "admin" : "group");
        String cKey = dialogId.startsWith("group:") ? dialogId.substring("group:".length()) : dialogId;
        List<UUID> localViewers = "local".equals(subType) ? recipients : null;
        messenger.saveChannelMessage(cType, cKey, subType, senderUuid, senderName, body, localViewers)
                .whenComplete((saved, err) -> server.execute(() -> {
                    if (closed.get() || err != null || saved == null) return;
                    String prefix = "local".equals(subType) ? "[Л] " : ("global".equals(subType) ? "[Г] " : "");
                    String formattedBody = prefix + senderName + ": " + body;
                    for (UUID rUuid : recipients) {
                        ServerPlayerEntity target = server.getPlayerManager().getPlayer(rUuid);
                        if (target == null || !hasClient(rUuid)
                                || !ServerPlayNetworking.canSend(target, MessengerEventPayload.ID)) {
                            continue;
                        }
                        boolean outgoing = rUuid.equals(senderUuid);
                        ServerPlayNetworking.send(target, new MessengerEventPayload(
                                dialogId, dialogTitle(dialogId), "", true,
                                new MessengerHistoryPayload.MessageEntry(
                                        saved.id(), outgoing, formattedBody, 0L, 0, saved.createdAt(), outgoing)));
                    }
                }));
    }

    private String dialogTitle(String dialogId) {
        if ("general".equals(dialogId)) return "Общий чат";
        if ("admin".equals(dialogId)) return "Модерация";
        return "Группа";
    }

    private void sendChannelHistory(ServerPlayerEntity player, String dialogId, long beforeId) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, MessengerHistoryPayload.ID)) return;
        if (dialogId.startsWith("group:")) {
            long groupId;
            try { groupId = Long.parseLong(dialogId.substring(6)); }
            catch (NumberFormatException e) { return; }
            groups.getGroupDetails(groupId).whenComplete((details, error) -> server.execute(() -> {
                if (closed.get() || player.isDisconnected() || error != null || details == null) return;
                if (details.members().stream().anyMatch(m -> m.playerUuid().equals(player.getUuid()))) {
                    sendAuthorizedChannelHistory(player, dialogId, beforeId);
                }
            }));
            return;
        }
        if ("admin".equals(dialogId)) {
            var adminDef = config.get().channels().get("admin");
            if (adminDef == null || !permissions.allowed(player, adminDef.readPermission())) return;
        }
        sendAuthorizedChannelHistory(player, dialogId, beforeId);
    }

    private void sendAuthorizedChannelHistory(ServerPlayerEntity player, String dialogId, long beforeId) {
        int pageSize = 30;
        messenger.loadChannelHistory(player.getUuid(), dialogId, beforeId, pageSize + 1)
                .whenComplete((list, err) -> server.execute(() -> {
                    if (closed.get() || player.isDisconnected() || err != null || list == null) return;
                    boolean hasMore = list.size() > pageSize;
                    List<MessengerStore.ChannelMessage> page = hasMore ? list.subList(1, list.size()) : list;
                    List<MessengerHistoryPayload.MessageEntry> entries = page.stream()
                            .map(m -> {
                                String prefix = "local".equals(m.subType()) ? "[Л] "
                                        : ("global".equals(m.subType()) ? "[Г] " : "");
                                String body = prefix + m.senderName() + ": " + m.body();
                                boolean out = m.senderUuid().equals(player.getUuid());
                                return new MessengerHistoryPayload.MessageEntry(
                                        m.id(), out, body, m.voiceId() != null ? m.voiceId() : -1L,
                                        m.voiceDurationMs(), m.createdAt(), true);
                            })
                            .toList();
                    ServerPlayNetworking.send(player, new MessengerHistoryPayload(
                            dialogId, dialogTitle(dialogId), "", true, hasMore, entries));
                }));
    }

    private void sendMessengerDialogs(ServerPlayerEntity player, String query) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, MessengerDialogsPayload.ID)) return;
        String q = query == null ? "" : query.trim();
        var dialogsFuture = messenger.loadDialogs(player.getUuid(), 50);
        var myGroupsFuture = groups.listPlayerGroups(player.getUuid());
        var generalFuture = messenger.loadChannelDialogSummary(player.getUuid(), "general");
        var adminDef = config.get().channels().get("admin");
        boolean canAdmin = adminDef != null && permissions.allowed(player, adminDef.readPermission());
        var adminFuture = canAdmin
                ? messenger.loadChannelDialogSummary(player.getUuid(), "admin")
                : CompletableFuture.completedFuture((MessengerStore.ChannelDialogSummary) null);
        var searchFuture = q.isEmpty()
                ? CompletableFuture.completedFuture(List.<MessengerStore.KnownPlayer>of())
                : messenger.searchKnownPlayers(q, player.getUuid(), 20);

        CompletableFuture.allOf(dialogsFuture, myGroupsFuture, generalFuture, adminFuture, searchFuture)
                .whenComplete((v, err) -> server.execute(() -> {
            if (closed.get() || player.isDisconnected() || err != null) return;
            List<MessengerDialogsPayload.DialogEntry> dialogEntries = new ArrayList<>();
            var gen = generalFuture.join();
            if (gen != null && !gen.hidden()) {
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        "general", "Общий чат", "", true,
                        gen.lastPreview(), gen.lastMessageAt(), gen.unreadCount()));
            }
            var adm = adminFuture.join();
            if (adm != null && !adm.hidden()) {
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        "admin", "Модерация", "", true,
                        adm.lastPreview(), adm.lastMessageAt(), adm.unreadCount()));
            }
            for (var g : myGroupsFuture.join()) {
                String gId = "group:" + g.id();
                var gs = messenger.loadChannelDialogSummary(player.getUuid(), gId).join();
                if (gs != null && !gs.hidden()) {
                    dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                            gId, g.name(), "", true,
                            gs.lastPreview(), gs.lastMessageAt(), gs.unreadCount()));
                }
            }
            for (var d : dialogsFuture.join()) {
                ServerPlayerEntity onlinePeer = server.getPlayerManager().getPlayer(d.peerUuid());
                String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        d.peerUuid().toString(), d.peerName(), prefix, onlinePeer != null,
                        d.lastPreview(), d.lastMessageAt(), d.unreadCount()));
            }
            List<MessengerDialogsPayload.PlayerSearchEntry> searchEntries = new ArrayList<>();
            if (!q.isEmpty()) {
                java.util.Set<UUID> seen = new java.util.HashSet<>();
                String lowerQ = q.toLowerCase(java.util.Locale.ROOT);
                for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                    if (p.getUuid().equals(player.getUuid())) continue;
                    if (p.getName().getString().toLowerCase(java.util.Locale.ROOT).contains(lowerQ)) {
                        seen.add(p.getUuid());
                        searchEntries.add(new MessengerDialogsPayload.PlayerSearchEntry(
                                p.getUuidAsString(), p.getName().getString(), permissions.prefix(p), true));
                    }
                }
                for (var kp : searchFuture.join()) {
                    if (seen.add(kp.uuid())) {
                        ServerPlayerEntity online = server.getPlayerManager().getPlayer(kp.uuid());
                        searchEntries.add(new MessengerDialogsPayload.PlayerSearchEntry(
                                kp.uuid().toString(), kp.name(),
                                online != null ? permissions.prefix(online) : "", online != null));
                    }
                }
            }
            ServerPlayNetworking.send(player, new MessengerDialogsPayload(dialogEntries, searchEntries));
        }));
    }

    private void sendMessengerHistory(ServerPlayerEntity player, UUID peerUuid, String peerName, long beforeId) {
        if (!hasClient(player.getUuid()) || !ServerPlayNetworking.canSend(player, MessengerHistoryPayload.ID)) return;
        int pageSize = config.get().messenger().historyPageSize();
        messenger.loadHistory(player.getUuid(), peerUuid, beforeId, pageSize + 1)
                .whenComplete((rows, err) -> server.execute(() -> {
                    if (closed.get() || player.isDisconnected() || err != null) return;
                    boolean hasMore = rows.size() > pageSize;
                    List<MessengerStore.SavedMessage> slice = hasMore ? rows.subList(1, rows.size()) : rows;
                    List<MessengerHistoryPayload.MessageEntry> entries = slice.stream()
                            .map(m -> new MessengerHistoryPayload.MessageEntry(
                                    m.id(),
                                    m.senderUuid().equals(player.getUuid()),
                                    m.body(),
                                    m.voiceId() != null ? m.voiceId() : -1L,
                                    m.voiceDurationMs(),
                                    m.createdAt(),
                                    m.readAt() != null))
                            .toList();
                    ServerPlayerEntity onlinePeer = server.getPlayerManager().getPlayer(peerUuid);
                    String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
                    String actualName = onlinePeer != null ? onlinePeer.getName().getString() : peerName;
                    ServerPlayNetworking.send(player, new MessengerHistoryPayload(
                            peerUuid.toString(), actualName, prefix, onlinePeer != null, hasMore, entries));
                }));
    }

    private void markDialogReadAndNotify(ServerPlayerEntity reader, UUID peerUuid) {
        messenger.markDialogRead(reader.getUuid(), peerUuid).whenComplete((updated, err) -> server.execute(() -> {
            if (closed.get() || err != null || updated == null || updated <= 0) return;
            ServerPlayerEntity peer = server.getPlayerManager().getPlayer(peerUuid);
            if (peer != null && hasClient(peerUuid) && ServerPlayNetworking.canSend(peer, MessengerEventPayload.ID)) {
                ServerPlayNetworking.send(peer, new MessengerEventPayload(
                        reader.getUuidAsString(), reader.getName().getString(),
                        permissions.prefix(reader), true,
                        new MessengerHistoryPayload.MessageEntry(-1L, true, "", -1L, 0, 0L, true)));
            }
        }));
    }

    private void pushMessengerEvent(
            ServerPlayerEntity receiver, UUID peerUuid, String peerName,
            MessengerStore.SavedMessage saved, boolean outgoing) {
        if (!hasClient(receiver.getUuid()) || !ServerPlayNetworking.canSend(receiver, MessengerEventPayload.ID)) return;
        ServerPlayerEntity onlinePeer = server.getPlayerManager().getPlayer(peerUuid);
        String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
        ServerPlayNetworking.send(receiver, new MessengerEventPayload(
                peerUuid.toString(), peerName, prefix, onlinePeer != null,
                new MessengerHistoryPayload.MessageEntry(
                        saved.id(), outgoing, saved.body(),
                        saved.voiceId() != null ? saved.voiceId() : -1L,
                        saved.voiceDurationMs(), saved.createdAt(), saved.readAt() != null)));
    }

    public void handleVoiceSend(ServerPlayerEntity sender, VoiceSendPayload payload) {
        var opts = config.get().messenger();
        if (closed.get() || !hasClient(sender.getUuid()) || !opts.enabled() || !opts.voiceEnabled()) {
            return;
        }
        if (!InputRules.text(payload.targetUuid(), InputRules.MAX_TARGET, false)
                || payload.audioData() == null || payload.audioData().length > config.get().security().limits().maxVoiceBytes()
                || payload.durationMs() <= 0 || payload.durationMs() > opts.maxVoiceSeconds() * 1000
                || !requestGuard.allow(sender.getUuid(), VOICE_UPLOAD)
                || !requestGuard.allow(sender.getUuid(), UPLOAD_BYTES, payload.audioData().length)) return;
        if (!requestGuard.reserveVoice(sender.getUuid(), opts.voiceCooldownSeconds())) {
            notifyThrottled(sender);
            return;
        }
        SqliteStore.ActiveMute mute = activeMute(sender.getUuid());
        if (mute != null && !permissions.allowed(sender, "dmmessenger.mute.bypass")) {
            chat.sendMuteNotice(sender, mute);
            return;
        }
        if (!validVoiceData(payload.audioData(), payload.durationMs(), opts.maxVoiceSeconds())) return;
        String target = payload.targetUuid();
        if ("general".equals(target) || "general:local".equals(target)
                || "general:global".equals(target) || "admin".equals(target)
                || (target != null && target.startsWith("group:"))) {
            handleChannelVoiceSend(sender, payload, target);
            return;
        }
        if (!permissions.allowed(sender, "dmmessenger.private.send")) return;
        UUID targetUuid = parseUuidSafe(payload.targetUuid());
        if (targetUuid == null || targetUuid.equals(sender.getUuid())) return;
        byte[] data = payload.audioData();
        int durationMs = payload.durationMs();
        if (!pmEnabledMap.getOrDefault(targetUuid, true)
                && !permissions.allowed(sender, "dmmessenger.private.bypass.toggle")) {
            sender.sendMessage(Text.literal("§c" + config.get().message("private.disabled")), false);
            return;
        }
        String targetName = resolveNameByUuid(targetUuid);
        String uploadSenderName = sender.getName().getString();
        database.isIgnored(targetUuid, sender.getUuid()).whenComplete((ignored, err) -> server.execute(() -> {
            if (closed.get() || sender.isDisconnected() || err != null) return;
            if (Boolean.TRUE.equals(ignored) && !permissions.allowed(sender, "dmmessenger.private.bypass.ignore")) {
                sender.sendMessage(Text.literal("§cВы в чёрном списке у игрока " + targetName), false);
                return;
            }
            submitFile(() -> {
                try {
                    VoiceStorage storage = voiceStorage(opts.voiceStorageDir());
                    return storage.save(sender.getUuid(), data, opts.maxVoiceStorageMb());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).thenCompose(fileName -> messenger.saveVoiceNote(sender.getUuid(), fileName, durationMs, data.length)
                    .thenCompose(voiceId -> {
                        String secText = String.format("Голосовое (%d:%02d)", (durationMs / 1000) / 60, (durationMs / 1000) % 60);
                        return messenger.saveMessage(sender.getUuid(), uploadSenderName, targetUuid, targetName,
                                secText, voiceId, durationMs, false);
                    }))
                    .whenComplete((saved, saveErr) -> server.execute(() -> {
                        if (closed.get() || sender.isDisconnected()) return;
                        if (saveErr != null || saved == null) {
                            DMMessenger.LOGGER.error("Ошибка сохранения голосового сообщения", saveErr);
                            sender.sendMessage(Text.literal("§c[DM] Не удалось сохранить голосовое сообщение."), false);
                            return;
                        }
                        ServerPlayerEntity onlineTarget = server.getPlayerManager().getPlayer(targetUuid);
                        String exactTarget = onlineTarget != null ? onlineTarget.getName().getString() : targetName;
                        String senderName = sender.getName().getString();
                        lastPmPeer.put(sender.getUuid(), exactTarget);
                        lastPmPeer.put(targetUuid, senderName);
                        if (onlineTarget != null) {
                            chat.deliverPrivateMessage(sender, onlineTarget, saved.body());
                        } else {
                            chat.deliverOfflinePrivateMessage(sender, exactTarget, saved.body());
                        }
                        pushMessengerEvent(sender, targetUuid, exactTarget, saved, true);
                        if (onlineTarget != null) {
                            pushMessengerEvent(onlineTarget, sender.getUuid(), senderName, saved, false);
                        }
                        sendMessengerDialogs(sender, "");
                    }));
        }));
    }

    private static boolean validVoiceData(byte[] data, int durationMs, int maxSeconds) {
        return data != null && data.length <= VoiceSendPayload.MAX_BYTES
                && VoiceMessageCodec.isValid(data, maxSeconds * 1000)
                && durationMs == VoiceMessageCodec.durationMs(data);
    }

    private VoiceStorage voiceStorage(String directory) {
        Path root = configDirectory.resolve(directory).toAbsolutePath().normalize();
        VoiceStorage storage = voiceStorages.computeIfAbsent(root, unused -> new VoiceStorage(configDirectory, directory));
        storage.configureMaxBytes(config.get().security().limits().maxVoiceBytes());
        return storage;
    }

    private <T> CompletableFuture<T> submitFile(java.util.function.Supplier<T> work) {
        try {
            synchronized (files) {
                if (files.getQueue().size() >= config.get().security().fileQueueCapacity())
                    return CompletableFuture.failedFuture(new java.util.concurrent.RejectedExecutionException("File queue is full"));
                return CompletableFuture.supplyAsync(work, files);
            }
        }
        catch (java.util.concurrent.RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(busy);
        }
    }

    private void handleChannelVoiceSend(ServerPlayerEntity sender, VoiceSendPayload payload, String target) {
        var opts = config.get().messenger();
        byte[] data = payload.audioData();
        int durationMs = payload.durationMs();

        if (target.startsWith("group:")) {
            if (!opts.groupsChatsVoice()) {
                sender.sendMessage(Text.translatableWithFallback("dmmessenger.voice.disabled_groups",
                        "[DM] Голосовые сообщения в групповых чатах отключены."), false);
                return;
            }
            long groupId;
            try { groupId = Long.parseLong(target.substring(6)); }
            catch (NumberFormatException e) { return; }
            groups.getGroupDetails(groupId).whenComplete((details, error) -> server.execute(() -> {
                if (closed.get() || sender.isDisconnected() || error != null || details == null) return;
                if (!details.members().stream().anyMatch(m -> m.playerUuid().equals(sender.getUuid()))) return;
                if (!details.voiceEnabled()) {
                    sender.sendMessage(Text.translatableWithFallback("dmmessenger.voice.disabled_group",
                            "[DM] В этой группе голосовые сообщения отключены."), false);
                    return;
                }
                List<ServerPlayerEntity> recipients = new ArrayList<>();
                for (var member : details.members()) {
                    ServerPlayerEntity online = server.getPlayerManager().getPlayer(member.playerUuid());
                    if (online != null && hasClient(online.getUuid())) recipients.add(online);
                }
                persistChannelVoice(sender, "group:" + groupId, "group", String.valueOf(groupId),
                        "group", recipients, data, durationMs);
            }));
            return;
        }

        String subType;
        String dialogId;
        if ("admin".equals(target)) {
            subType = "admin";
            dialogId = "admin";
        } else {
            subType = "general:global".equals(target) ? "global"
                    : ("general:local".equals(target) ? "local"
                    : (globalDefaultPlayers.contains(sender.getUuid()) ? "global" : "local"));
            dialogId = "general";
        }
        if (("local".equals(subType) && !opts.localChatVoice())
                || ("global".equals(subType) && !opts.globalChatVoice())
                || ("admin".equals(subType) && !opts.adminChatVoice())) {
            sender.sendMessage(Text.translatableWithFallback("dmmessenger.voice.disabled_chat",
                    "[DM] В этом чате голосовые сообщения отключены."), false);
            return;
        }
        var channel = config.get().channels().get(subType);
        if (channel == null || !channel.enabled() || !permissions.allowed(sender, channel.sendPermission())) {
            sender.sendMessage(Text.literal("[DM] You cannot send voice messages in this chat."), false);
            return;
        }
        List<ServerPlayerEntity> recipients = new ArrayList<>();
        for (ServerPlayerEntity candidate : server.getPlayerManager().getPlayerList()) {
            if (!hasClient(candidate.getUuid())) continue;
            if (!candidate.getUuid().equals(sender.getUuid())
                    && !permissions.allowed(candidate, channel.readPermission())) continue;
            if ("local".equals(subType)) {
                if (!candidate.getServerWorld().getRegistryKey().equals(sender.getServerWorld().getRegistryKey())) continue;
                if (!ChatRouter.inLocalRange(sender.getX(), sender.getZ(), candidate.getX(), candidate.getZ(), channel.radius())) continue;
            } else if ("global".equals(subType) && !channel.allDimensions()
                    && !candidate.getServerWorld().getRegistryKey().equals(sender.getServerWorld().getRegistryKey())) {
                continue;
            }
            recipients.add(candidate);
        }
        persistChannelVoice(sender, dialogId, dialogId, dialogId, subType, recipients, data, durationMs);
    }

    private void persistChannelVoice(ServerPlayerEntity sender, String dialogId, String channelType,
            String channelKey, String subType, List<ServerPlayerEntity> recipients, byte[] data, int durationMs) {
        var opts = config.get().messenger();
        List<UUID> viewers = recipients.stream().map(ServerPlayerEntity::getUuid).toList();
        submitFile(() -> {
            try {
                return voiceStorage(opts.voiceStorageDir())
                        .save(sender.getUuid(), data, opts.maxVoiceStorageMb());
            } catch (Exception e) { throw new RuntimeException(e); }
        }).thenCompose(fileName -> messenger.saveVoiceNote(sender.getUuid(), fileName, durationMs, data.length)
                .thenCompose(voiceId -> messenger.saveChannelMessage(channelType, channelKey, subType,
                        sender.getUuid(), sender.getName().getString(), "Voice message", voiceId,
                        durationMs, viewers))).whenComplete((saved, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null || saved == null) {
                DMMessenger.LOGGER.error("Failed to save channel voice message", error);
                if (!sender.isDisconnected()) sender.sendMessage(Text.literal("[DM] Voice message could not be saved."), false);
                return;
            }
            String seconds = String.format("%d:%02d", durationMs / 60000, (durationMs / 1000) % 60);
            Text voice = Text.translatableWithFallback("dmmessenger.voice.play", "[▶ Голосовое %s]", seconds).styled(style -> style
                            .withColor(0x75B7FF)
                            .withClickEvent(new net.minecraft.text.ClickEvent(
                                    net.minecraft.text.ClickEvent.Action.SUGGEST_COMMAND,
                                    "__dm_voice:" + saved.voiceId())));
            Text line = "group".equals(channelType)
                    ? Text.literal(sender.getName().getString() + ": ").append(voice)
                    : chat.formatVoiceMessage(sender, subType, voice);
            String body = line.getString();
            boolean hasListener = false;
            for (ServerPlayerEntity recipient : recipients) {
                if (recipient.isDisconnected() || !hasClient(recipient.getUuid())) continue;
                if (!recipient.getUuid().equals(sender.getUuid())) hasListener = true;
                ServerPlayNetworking.send(recipient, new TabMessagePayload(
                        "group".equals(channelType) ? dialogId : ("admin".equals(channelType) ? "admin" : "general"), line));
                if (ServerPlayNetworking.canSend(recipient, MessengerEventPayload.ID)) {
                    ServerPlayNetworking.send(recipient, new MessengerEventPayload(
                            dialogId, dialogTitle(dialogId), "", true,
                            new MessengerHistoryPayload.MessageEntry(saved.id(),
                                    recipient.getUuid().equals(sender.getUuid()), body,
                                    saved.voiceId(), durationMs, saved.createdAt(), true)));
                }
            }
            if ("local".equals(subType) && !hasListener && !sender.isDisconnected() && hasClient(sender.getUuid())) {
                ServerPlayNetworking.send(sender, new TabMessagePayload("general", Text.translatableWithFallback(
                        "dmmessenger.local.no_receivers", config.get().message("local.no_receivers"))));
            }
        }));
    }

    public void handleVoiceRequest(ServerPlayerEntity player, VoiceRequestPayload payload) {
        if (closed.get() || !config.get().messenger().enabled()
                || !hasClient(player.getUuid())
                || !ServerPlayNetworking.canSend(player, VoiceDataPayload.ID)) {
            return;
        }
        if (payload.voiceId() <= 0 || !requestGuard.allow(player.getUuid(), VOICE_DOWNLOAD)) return;
        var lease = voiceDownloads.acquire(player.getUuid(), payload.voiceId(),
                config.get().security().concurrentDownloads(), config.get().security().globalConcurrentDownloads());
        if (lease == null) return;
        String storageDir = config.get().messenger().voiceStorageDir();
        messenger.getAuthorizedVoiceNote(payload.voiceId(), player.getUuid()).whenComplete((meta, err) -> server.execute(() -> {
            if (closed.get() || player.isDisconnected() || err != null || meta == null || !canReadVoice(player, meta)) {
                lease.close();
                return;
            }
            submitFile(() -> {
                try {
                    return voiceStorage(storageDir).load(meta.fileName());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).whenComplete((bytes, loadErr) -> server.execute(() -> {
                if (closed.get() || player.isDisconnected() || loadErr != null || bytes == null) {
                    lease.close();
                    return;
                }
                // Membership or permissions may have changed while the disk read was queued.
                messenger.getAuthorizedVoiceNote(payload.voiceId(), player.getUuid())
                        .whenComplete((current, authErr) -> server.execute(() -> {
                    try {
                        if (closed.get() || player.isDisconnected() || authErr != null || current == null
                                || !hasClient(player.getUuid()) || !canReadVoice(player, current)
                                || bytes.length > config.get().security().limits().maxVoiceBytes()
                                || !requestGuard.allow(player.getUuid(), DOWNLOAD_BYTES, bytes.length)) return;
                        ServerPlayNetworking.send(player, new VoiceDataPayload(current.id(), current.durationMs(), bytes));
                    } finally { lease.close(); }
                }));
            }));
        }));
    }

    private boolean canReadVoice(ServerPlayerEntity player, MessengerStore.VoiceMeta meta) {
        if (!"admin".equals(meta.channelType())) return true;
        var admin = config.get().channels().get("admin");
        return admin != null && admin.enabled() && permissions.allowed(player, admin.readPermission());
    }

    private String resolveNameByUuid(UUID uuid) {
        ServerPlayerEntity online = server.getPlayerManager().getPlayer(uuid);
        if (online != null) return online.getName().getString();
        if (server.getUserCache() != null) {
            var cached = server.getUserCache().getByUuid(uuid);
            if (cached.isPresent()) return cached.get().getName();
        }
        return uuid.toString().substring(0, 8);
    }

    public int toggleIgnore(ServerCommandSource source, String targetName) {
        if (closed.get()) return 0;
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) return 0;
        ServerPlayerEntity target = server.getPlayerManager().getPlayer(targetName);
        if (target == null) {
            source.sendError(Text.literal("Игрок " + targetName + " не найден в сети."));
            return 0;
        }
        if (target.getUuid().equals(player.getUuid())) {
            source.sendError(Text.literal("Нельзя игнорировать самого себя."));
            return 0;
        }
        database.toggleIgnore(player.getUuid(), target.getUuid()).whenComplete((added, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null) {
                source.sendError(Text.literal("Ошибка обновления чёрного списка."));
            } else if (Boolean.TRUE.equals(added)) {
                source.sendFeedback(() -> Text.literal("§6[DM] §fИгрок §e" + target.getName().getString() + " §fдобавлен в чёрный список."), false);
            } else {
                source.sendFeedback(() -> Text.literal("§6[DM] §fИгрок §e" + target.getName().getString() + " §fудалён из чёрного списка."), false);
            }
        }));
        return 1;
    }

    public SqliteStore.ActiveMute activeMute(UUID player) {
        SqliteStore.ActiveMute mute = activeMutes.get(player);
        if (mute != null && mute.isExpired(System.currentTimeMillis())) {
            activeMutes.remove(player, mute);
            return null;
        }
        return mute;
    }

    public List<String> mutedPlayerNames() {
        long now = System.currentTimeMillis();
        List<String> names = new ArrayList<>();
        for (var entry : activeMutes.entrySet()) {
            if (entry.getValue().isExpired(now)) {
                activeMutes.remove(entry.getKey(), entry.getValue());
            } else {
                names.add(entry.getValue().targetName());
            }
        }
        return names;
    }

    public int mutePlayer(ServerCommandSource source, String targetName, String rawArgs) {
        if (closed.get()) return 0;
        var resolved = resolvePlayerIdentity(targetName);
        if (resolved == null) {
            source.sendError(Text.literal("§c[DM] Игрок " + targetName + " не найден (ни в сети, ни в кэше сервера)."));
            return 0;
        }
        UUID targetUuid = resolved.id();
        String exactName = resolved.name();

        MuteDurationParser.ParsedMuteArgs parsed = MuteDurationParser.parseArgs(rawArgs);
        ServerPlayerEntity actor = source.getPlayer();
        UUID actorUuid = actor != null ? actor.getUuid() : null;
        String actorName = actor != null ? actor.getName().getString() : "Console";

        long now = System.currentTimeMillis();
        Long expiresAt = parsed.durationMillis() != null ? now + Math.max(1000L, parsed.durationMillis()) : null;
        SqliteStore.ActiveMute pending = new SqliteStore.ActiveMute(
                targetUuid, exactName, actorName, parsed.reason(), now, expiresAt);
        activeMutes.put(targetUuid, pending);

        String durationText = parsed.durationMillis() != null
                ? MuteDurationParser.formatDuration(parsed.durationMillis())
                : "навсегда";
        String reasonPart = parsed.reason() != null ? " §7Причина: §f" + parsed.reason() : "";

        database.createMute(targetUuid, exactName, actorUuid, actorName, parsed.reason(), parsed.durationMillis())
                .whenComplete((saved, error) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (error != null) {
                        activeMutes.remove(targetUuid, pending);
                        DMMessenger.LOGGER.error("Не удалось сохранить мут для {}", exactName, error);
                        source.sendError(Text.literal("§c[DM] Не удалось сохранить мут в БД."));
                    } else {
                        activeMutes.put(targetUuid, saved);
                        DMMessenger.LOGGER.info("[Moderation] {} muted {} ({}) reason={}",
                                actorName, exactName, durationText, parsed.reason());
                        source.sendFeedback(() -> Text.literal(
                                "§6[DM] §fИгрок §e" + exactName + " §fзаглушен §7(" + durationText + ")." + reasonPart), false);
                        ServerPlayerEntity online = server.getPlayerManager().getPlayer(targetUuid);
                        if (online != null) {
                            online.sendMessage(Text.literal(
                                    "§c[DM] Вы были заглушены §7(" + durationText + ")." + reasonPart), false);
                            if (permissions.allowed(online, "dmmessenger.mute.bypass")) {
                                source.sendFeedback(() -> Text.literal(
                                        "§e[DM] Примечание: у игрока §f" + exactName
                                                + " §eесть право §fdmmessenger.mute.bypass§e — он сможет обходить мут."), false);
                            }
                        }
                    }
                }));
        return 1;
    }

    public int unmutePlayer(ServerCommandSource source, String targetName) {
        if (closed.get()) return 0;
        UUID foundUuid = null;
        String exactName = targetName;

        for (var entry : activeMutes.entrySet()) {
            if (entry.getValue().targetName().equalsIgnoreCase(targetName)) {
                foundUuid = entry.getKey();
                exactName = entry.getValue().targetName();
                break;
            }
        }
        if (foundUuid == null) {
            var resolved = resolvePlayerIdentity(targetName);
            if (resolved == null) {
                source.sendError(Text.literal("§c[DM] Игрок " + targetName + " не найден."));
                return 0;
            }
            foundUuid = resolved.id();
            exactName = resolved.name();
        }

        UUID targetUuid = foundUuid;
        String finalName = exactName;
        ServerPlayerEntity actor = source.getPlayer();
        UUID actorUuid = actor != null ? actor.getUuid() : null;
        String actorName = actor != null ? actor.getName().getString() : "Console";
        activeMutes.remove(targetUuid);

        database.revokeMutes(targetUuid, actorUuid).whenComplete((revokedCount, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Не удалось снять мут с {}", finalName, error);
                source.sendError(Text.literal("§c[DM] Ошибка при снятии мута в БД."));
            } else if (revokedCount == null || revokedCount == 0) {
                source.sendFeedback(() -> Text.literal("§6[DM] §7У игрока §f" + finalName + " §7нет активного мута."), false);
            } else {
                DMMessenger.LOGGER.info("[Moderation] {} unmuted {}", actorName, finalName);
                source.sendFeedback(() -> Text.literal("§6[DM] §fС игрока §e" + finalName + " §fснят мут."), false);
                ServerPlayerEntity online = server.getPlayerManager().getPlayer(targetUuid);
                if (online != null) {
                    online.sendMessage(Text.literal("§a[DM] Ваш мут был снят."), false);
                }
            }
        }));
        return 1;
    }

    private record PlayerIdentity(UUID id, String name) { }

    private PlayerIdentity resolvePlayerIdentity(String name) {
        ServerPlayerEntity online = server.getPlayerManager().getPlayer(name);
        if (online != null) {
            return new PlayerIdentity(online.getUuid(), online.getName().getString());
        }
        if (server.getUserCache() != null) {
            var cached = server.getUserCache().findByName(name);
            if (cached.isPresent()) {
                return new PlayerIdentity(cached.get().getId(), cached.get().getName());
            }
        }
        return null;
    }

    public int reload(ServerCommandSource source) {
        return reloadFrom(source, loader::load);
    }

    public int setConfigLanguage(ServerCommandSource source, String language) {
        return reloadFrom(source, () -> loader.changeCommentLanguage(language));
    }

    private int reloadFrom(ServerCommandSource source, java.util.function.Supplier<ConfigSnapshot> operation) {
        if (closed.get()) return 0;
        if (!permissions.allowed(source, "dmmessenger.reload")) {
            source.sendError(Text.literal(config.get().message("command.no_permission")));
            return 0;
        }
        try {
            submitFile(operation).whenComplete((candidate, error) -> {
                if (closed.get()) return;
                server.execute(() -> {
                    if (closed.get()) return;
                    if (!permissions.allowed(source, "dmmessenger.reload")) {
                        source.sendError(Text.literal(config.get().message("command.no_permission")));
                    } else if (error != null) {
                        DMMessenger.LOGGER.error("Конфигурация отклонена; прежние настройки сохранены", error);
                        source.sendError(Text.literal(config.get().message("command.reload.failed")));
                    } else if (!candidate.database().equals(config.get().database())) {
                        source.sendError(Text.literal(config.get().message("command.reload.restart")));
                    } else {
                        // No caller can observe a partially applied collection of YAML files.
                        config.set(candidate);
                        requestGuard.configure(candidate.security());
                        groups.configurePasswords(candidate.security().passwords());
                        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                            syncTabs(p);
                        }
                        source.sendFeedback(() -> Text.literal(candidate.message("command.reload.ok")), false);
                    }
                });
            });
            return 1;
        } catch (RuntimeException error) {
            source.sendError(Text.literal(config.get().message("command.reload.failed")));
            DMMessenger.LOGGER.error("Не удалось поставить reload в очередь", error);
            return 0;
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        files.shutdown();
        try {
            while (!files.awaitTermination(30, TimeUnit.SECONDS))
                DMMessenger.LOGGER.warn("Ожидание завершения чтения конфигурации DM Messenger");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Остановка конфигурации прервана", error);
        } finally {
            groups.close();
            database.close();
            clientSessions.clear();
        }
        DMMessenger.LOGGER.info("DM Messenger остановлен: очередь SQLite завершена, соединение закрыто");
    }
}
