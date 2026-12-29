package dmmessenger.server;

import dmmessenger.platform.ServerPlatform;
import net.luckperms.api.LuckPermsProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import dmmessenger.DMMessenger;
import dmmessenger.chat.ChatRouter;
import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigLoader;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.config.DatabaseOptions;
import dmmessenger.config.MessengerOptions;
import dmmessenger.config.TabDefinition;
import dmmessenger.database.SqliteStore;
import dmmessenger.groups.GroupActionService;
import dmmessenger.groups.GroupRepository.GroupInfo;
import dmmessenger.format.ChatFormatter;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.groups.GroupStore;
import dmmessenger.messenger.MessengerRepository.ChannelDialogSummary;
import dmmessenger.messenger.MessengerRepository.ChannelMessage;
import dmmessenger.messenger.MessengerRepository.DialogSummary;
import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.messenger.MessengerStore;
import dmmessenger.messenger.PrivateMessagePlatform;
import dmmessenger.messenger.PrivateMessageService;
import dmmessenger.messenger.VoiceStorage;
import dmmessenger.messenger.VoiceMessageCodec;
import dmmessenger.messenger.VoiceRoutingPolicy;
import dmmessenger.messenger.VoiceRoutingPolicy.Route;
import dmmessenger.moderation.ModerationRepository.ReportSummary;
import dmmessenger.moderation.MuteDurationParser;
import dmmessenger.moderation.ReportInput;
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
import dmmessenger.security.InFlightGate.Lease;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import static dmmessenger.security.RequestGuard.Action.*;
import dmmessenger.reports.ReportsGui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class ServerRuntime implements AutoCloseable {
    private final MinecraftServer server;
    private final ServerPlatform platform;
    private final Path configDirectory;
    private final ConfigLoader loader;
    private final AtomicReference<ConfigSnapshot> config;
    private final SqliteStore database;
    private final GroupStore groups;
    private final MessengerStore messenger;
    private final PermissionService permissions;
    private final ChatRouter chat;
    private final PrivateMessageService privateMessages;
    private final Map<UUID, Integer> clientSessions = new HashMap<>();
    private final Map<UUID, SqliteStore.ActiveMute> activeMutes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> customNicknames = new java.util.concurrent.ConcurrentHashMap<>();
    private final RequestGuard requestGuard;
    private final Map<Path, VoiceStorage> voiceStorages = new java.util.concurrent.ConcurrentHashMap<>();
    private final dmmessenger.security.InFlightGate voiceDownloads = new dmmessenger.security.InFlightGate();
    private final java.util.Set<UUID> globalDefaultPlayers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long restartAtMillis;
    private volatile long lastRestartAnnouncedSec = -1L;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ThreadPoolExecutor files = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), task -> new Thread(task, "dmmessenger-config"));

    private ServerRuntime(MinecraftServer server, Path configDirectory, ConfigLoader loader, ConfigSnapshot snapshot, SqliteStore database, ServerPlatform platform) {
        this.server = server;
        this.platform = java.util.Objects.requireNonNull(platform, "platform");
        this.configDirectory = configDirectory;
        this.loader = loader;
        this.config = new AtomicReference<>(snapshot);
        this.requestGuard = new RequestGuard(snapshot.security());
        this.database = database;
        this.groups = new GroupStore(database);
        this.groups.configurePasswords(snapshot.security().passwords());
        this.messenger = new MessengerStore(database);
        this.permissions = new PermissionService(LuckPermsProvider.get(), config::get, platform::permissionsReady);
        this.chat = new ChatRouter(server, config::get, permissions, this::hasClient,
                this::activeMute, customNicknames::get, globalDefaultPlayers::contains, groups, platform);
        this.chat.setChannelListener(this::onChannelMessage);
        this.chat.setRequestGuard(this.requestGuard);
        this.privateMessages = new PrivateMessageService(config::get, messenger, database, requestGuard,
                new MinecraftPrivateMessagePlatform());
    }

    public static ServerRuntime start(MinecraftServer server, Path directory, ServerPlatform platform) {
        java.util.Objects.requireNonNull(platform, "platform");
        // Resolve the provider before constructing background resources.
        LuckPermsProvider.get();
        ConfigLoader loader = new ConfigLoader(directory);
        ConfigSnapshot snapshot = CompletableFuture.supplyAsync(loader::load).join();
        var options = snapshot.database();
        SqliteStore database = new SqliteStore(directory.resolve(options.file()), options);
        ServerRuntime runtime = null;
        try {
            // Startup only: the server is not accepting gameplay yet.
            database.initialize().join();
            runtime = new ServerRuntime(server, directory, loader, snapshot, database, platform);
            runtime.activeMutes.putAll(database.loadActiveMutes().join());
            runtime.customNicknames.putAll(database.loadCustomNicknames().join());
            runtime.privateMessages.loadSettings(runtime.messenger.loadPmSettings().join());
            DMMessenger.LOGGER.info("{} {}, схема {}; {} каналов, {} вкладок, {} активных мутов",
                    snapshot.message("system.ready"), database.engineDescription(), database.schemaVersion(),
                    snapshot.channels().size(), snapshot.tabs().size(), runtime.activeMutes.size());
            return runtime;
        } catch (Throwable error) {
            try {
                if (runtime != null) runtime.close(); else database.close();
            } catch (Throwable close) { error.addSuppressed(close); }
            throw error;
        }
    }

    public PermissionService permissions() { return permissions; }
    public ChatRouter chat() { return chat; }
    public boolean hasClient(UUID player) { return clientSessions.containsKey(player); }
    public void registerClient(UUID player, int capabilities) { clientSessions.put(player, capabilities); }
    public void unregisterClient(UUID player) { clientSessions.remove(player); globalDefaultPlayers.remove(player); }

    public boolean acceptHandshake(UUID player) { return !closed.get() && requestGuard.allow(player, HELLO); }

    public RequestGuard requestGuard() { return requestGuard; }
    public dmmessenger.config.SecurityOptions securityOptions() { return config.get().security(); }

    private boolean allowRequest(ServerPlayer player, RequestGuard.Action action) {
        if (requestGuard.allow(player.getUUID(), action)) return true;
        notifyThrottled(player);
        return false;
    }

    private void notifyThrottled(ServerPlayer player) {
        if (requestGuard.shouldNotify(player.getUUID())) sendThrottled(player);
    }

    private void sendThrottled(ServerPlayer player) {
        player.sendSystemMessage(ChatFormatter.translatableNotice(
                "dmmessenger.security.throttled", "Слишком много запросов. Повторите позже."), false);
    }

    public void syncTabs(ServerPlayer player) {
        if (hasClient(player.getUUID()) && platform.canSend(player, dmmessenger.network.HudPolicyPayload.ID))
            platform.send(player, new dmmessenger.network.HudPolicyPayload(config.get().messenger().locatorHeads()));
        syncVoiceAvailability(player);
        if (!hasClient(player.getUUID()) || !platform.canSend(player, TabsSyncPayload.ID)) return;
        List<TabsSyncPayload.TabEntry> baseTabs = new ArrayList<>();
        for (TabDefinition tab : config.get().tabs()) {
            if (permissions.allowed(player, tab.permission())) {
                baseTabs.add(new TabsSyncPayload.TabEntry(
                        tab.id(), tab.displayName(), tab.defaultChannel(), tab.unreadCounter()));
            }
        }
        groups.listPlayerGroups(player.getUUID()).whenComplete((playerGroups, error) -> server.execute(() -> {
            if (closed.get() || player.hasDisconnected() || !hasClient(player.getUUID())) return;
            List<TabsSyncPayload.TabEntry> allTabs = new ArrayList<>(baseTabs);
            if (error == null && playerGroups != null) {
                for (GroupStore.GroupInfo g : playerGroups) {
                    allTabs.add(new TabsSyncPayload.TabEntry("group:" + g.id(), g.name(), "group:" + g.id(), true, g.chatColor()));
                }
            }
            platform.send(player, new TabsSyncPayload(allTabs));
        }));
    }

    public int openGroupsGui(CommandSourceStack source) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        if (!hasClient(player.getUUID()) || !platform.canSend(player, OpenGroupsGuiPayload.ID)) {
            source.sendFailure(ChatFormatter.notice("§c[DM] Интерфейс групп требует клиентский мод DM Messenger."));
            return 0;
        }
        platform.send(player, new OpenGroupsGuiPayload((int) (System.currentTimeMillis() & 0x7FFFFFFF)));
        sendGroupsSnapshot(player, "", "", false);
        return 1;
    }

    public void handleGroupAction(ServerPlayer player, GroupActionPayload payload) {
        if (closed.get() || player.hasDisconnected() || server.getPlayerList().getPlayer(player.getUUID()) != player
                || !permissions.allowed(player, "dmmessenger.groups.use")) return;
        String action = payload.action(), arg1 = payload.arg1(), arg2 = payload.arg2();
        long groupId = payload.groupId();
        if (!GroupActionService.valid(action, groupId, arg1, arg2, config.get().security())
                || !allowRequest(player, GroupActionService.budget(action))) return;
        if (GroupActionService.privileged(action)
                && !permissions.allowed(player, "dmmessenger.group.admin.delete")) {
            sendGroupsSnapshot(player, "", "Нет прав (dmmessenger.group.admin.delete).", true);
            return;
        }
        String missing = FormattingPermissions.missingGroupAction(action, arg1, node -> permissions.allowed(player, node));
        if (missing != null) {
            sendGroupsSnapshot(player, "", config.get().message("format.no_permission").replace("{permission}", missing), true);
            return;
        }
        switch (action) {
            case "LIST_MY" -> sendGroupsSnapshot(player, "", "", false);
            case "SEARCH" -> sendGroupsSnapshot(player, arg1, "", false);
            case "GET_DETAILS" -> groups.getGroupDetails(groupId).whenComplete((details, err) -> server.execute(() -> {
                if (closed.get() || player.hasDisconnected() || server.getPlayerList().getPlayer(player.getUUID()) != player
                        || !permissions.allowed(player, "dmmessenger.groups.use") || err != null || details == null) return;
                if (details.members().stream().noneMatch(m -> m.playerUuid().equals(player.getUUID()))) return;
                sendGroupDetails(player, details);
            }));
            default -> {
                String actorName = player.getName().getString();
                GroupActionService.mutate(groups, player.getUUID(), actorName, action, groupId, arg1, arg2)
                        .whenComplete((result, error) -> {
                            if (error == null && result != null && result.ok()
                                    && GroupActionService.privileged(action))
                                DMMessenger.LOGGER.info("[Admin] {} performed {} on group {}", actorName, action, groupId);
                            finishGroupMutation(player, result, error, "ADMIN_DELETE".equals(action) ? arg1 : "",
                                    GroupActionService.sendsDetails(action));
                        });
            }
        }
    }

    private void finishGroupMutation(
            ServerPlayer actor, GroupStore.ActionResult res, Throwable err,
            String searchQuery, boolean sendDetails) {
        server.execute(() -> {
            if (closed.get() || actor.hasDisconnected()) return;
            if (err != null || res == null) {
                DMMessenger.LOGGER.error("Ошибка операции с группой для {}", actor.getName().getString(), err);
                sendGroupsSnapshot(actor, searchQuery, "Ошибка при выполнении операции с группой.", true);
                return;
            }
            if (res.ok()) {
                for (UUID uuid : res.affectedPlayers()) {
                    ServerPlayer affected = server.getPlayerList().getPlayer(uuid);
                    if (affected != null) {
                        syncTabs(affected);
                        sendMessengerDialogs(affected, "");
                        if (sendDetails && res.details() != null && !uuid.equals(actor.getUUID())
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
            ServerPlayer player, String searchQuery, String statusMessage, boolean isError) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, GroupsSnapshotPayload.ID)) return;
        var myFuture = groups.listPlayerGroups(player.getUUID());
        var searchFuture = groups.searchGroups(player.getUUID(), searchQuery, 40);
        CompletableFuture.allOf(myFuture, searchFuture).whenComplete((v, err) -> server.execute(() -> {
            if (closed.get() || player.hasDisconnected()) return;
            if (err != null) return;
            List<GroupsSnapshotPayload.GroupEntry> my = myFuture.join().stream()
                    .map(ServerRuntime::toGroupEntry).toList();
            List<GroupsSnapshotPayload.GroupEntry> found = searchFuture.join().stream()
                    .map(ServerRuntime::toGroupEntry).toList();
            boolean canAdminDelete = permissions.allowed(player, "dmmessenger.group.admin.delete");
            platform.send(player, new GroupsSnapshotPayload(
                    config.get().maxGroupsPerPlayer(), my, found,
                    statusMessage != null ? statusMessage : "", isError, canAdminDelete));
        }));
    }

    private void sendGroupDetails(ServerPlayer player, GroupStore.GroupDetails details) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, GroupDetailsPayload.ID)) return;
        List<GroupDetailsPayload.MemberEntry> members = details.members().stream()
                .map(m -> new GroupDetailsPayload.MemberEntry(m.playerUuid().toString(), m.playerName(), m.moderator()))
                .toList();
        platform.send(player, new GroupDetailsPayload(
                details.id(), details.name(), details.ownerUuid().toString(),
                details.ownerName(), details.hasPassword(), details.voiceEnabled(), details.chatColor(), members, details.voiceMode().ordinal()));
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

    public int status(CommandSourceStack source) {
        String text = config.get().message("command.status")
                .replace("{database}", database.engineDescription())
                .replace("{schema}", database.schemaVersion())
                .replace("{sqlite}", database.engineVersion())
                .replace("{channels}", Integer.toString(config.get().channels().size()))
                .replace("{clients}", Integer.toString(clientSessions.size()));
        source.sendSuccess(() -> ChatFormatter.notice(text), false);
        return 1;
    }

    public int setChatMode(CommandSourceStack source, String modeOrNull) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        boolean targetGlobal;
        if (modeOrNull == null || modeOrNull.isBlank()) {
            targetGlobal = !globalDefaultPlayers.contains(player.getUUID());
        } else {
            String lower = modeOrNull.trim().toLowerCase(java.util.Locale.ROOT);
            if ("global".equals(lower) || "g".equals(lower)) {
                targetGlobal = true;
            } else if ("local".equals(lower) || "l".equals(lower)) {
                targetGlobal = false;
            } else {
                source.sendFailure(ChatFormatter.notice("§c[DM] Используйте: /chatmode <local|global>"));
                return 0;
            }
        }
        if (targetGlobal) {
            if (!permissions.allowed(player, "dmmessenger.global.send")) {
                source.sendFailure(ChatFormatter.notice(config.get().message("command.no_permission")));
                return 0;
            }
            globalDefaultPlayers.add(player.getUUID());
            source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fОсновной чат переключён на §bГлобальный§f."), false);
        } else {
            globalDefaultPlayers.remove(player.getUUID());
            source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fОсновной чат переключён на §aЛокальный§f."), false);
        }
        return 1;
    }

    public int setCustomNickname(CommandSourceStack source, String rawNickname) {
        if (closed.get() || rawNickname == null || rawNickname.isBlank()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        if (player.hasDisconnected() || !permissions.allowed(player, "dmmessenger.customnickname")) return 0;
        if (!InputRules.text(rawNickname, InputRules.MAX_TEXT, false)) return 0;
        String trimmed = rawNickname.trim();
        if ("reset".equalsIgnoreCase(trimmed)) {
            customNicknames.remove(player.getUUID());
            database.setCustomNickname(player.getUUID(), player.getName().getString(), null)
                    .whenComplete((v, err) -> server.execute(() -> {
                        if (closed.get()) return;
                        if (err != null) {
                            source.sendFailure(ChatFormatter.notice("§c[DM] Не удалось сбросить ник в БД."));
                        } else {
                            source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fВаш ник сброшен на стандартный: §e"
                                    + player.getName().getString()), false);
                        }
                    }));
            return 1;
        }
        String missing = FormattingPermissions.missing(trimmed, FormattingPermissions.Scope.NICKNAME,
                node -> permissions.allowed(player, node));
        if (missing != null) {
            source.sendFailure(ChatFormatter.notice(config.get().message("format.no_permission").replace("{permission}", missing)));
            return 0;
        }
        String plain = dmmessenger.format.TextFormatter.parseDecoratedName(trimmed).plainText();
        if (plain.isBlank() || plain.codePointCount(0, plain.length()) > 32) {
            source.sendFailure(ChatFormatter.notice("[DM] От 1 до 32 видимых символов в нике."));
            return 0;
        }
        customNicknames.put(player.getUUID(), trimmed);
        database.setCustomNickname(player.getUUID(), player.getName().getString(), trimmed)
                .whenComplete((v, err) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (err != null) {
                        source.sendFailure(ChatFormatter.notice("§c[DM] Не удалось сохранить ник в БД."));
                    } else {
                        String shown = trimmed.startsWith("#") ? trimmed : "#" + trimmed;
                        Component preview = dmmessenger.format.ChatFormatter.parseLegacy(shown, true, true, true, true);
                        source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fВаш новый отображаемый ник: ")
                                .append(preview), false);
                    }
                }));
        return 1;
    }

    public int scheduleRestart(CommandSourceStack source, String timeArg) {
        if (closed.get() || timeArg == null || timeArg.isBlank()) return 0;
        String arg = timeArg.trim();
        if ("cancel".equalsIgnoreCase(arg)) {
            if (this.restartAtMillis <= 0L) {
                source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §7Активный таймер рестарта не установлен."), false);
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
            source.sendFailure(ChatFormatter.notice("§c[DM] Укажите время (например: 30s, 5m, 1h или число секунд) либо cancel."));
            return 0;
        }

        this.restartAtMillis = System.currentTimeMillis() + durationMillis;
        this.lastRestartAnnouncedSec = -1L;
        String formatted = MuteDurationParser.formatDuration(durationMillis);
        DMMessenger.LOGGER.info("[Restart] Scheduled in {} by {}", formatted, source.getTextName());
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
            server.halt(false);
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
        Component text = ChatFormatter.notice(message);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(text, false);
        }
    }

    public int createReport(CommandSourceStack source, String text) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        if (!isCurrentReportAuthor(player)) return 0;
        ReportInput input = ReportInput.split(text);
        if (input.original().isEmpty()) {
            source.sendFailure(Component.literal("Введите текст обращения или ник игрока и причину."));
            return 0;
        }
        int maxTextLength = config.get().security().limits().maxTextLength();
        // The optional player name and separating space can add up to 17 characters.
        if (!InputRules.text(input.original(), maxTextLength + 17, false)) {
            source.sendFailure(Component.literal("Недопустимый текст обращения."));
            return 0;
        }
        if (!allowRequest(player, GROUP_WRITE)) return 0;
        String dim = player.level().dimension().identifier().toString();
        var position = player.position();
        if (!input.mayBePlayerName()) {
            return saveReport(source, player, input.resolve(null, null), dim, position);
        }
        KnownPlayer online = findOnlineReportTarget(input.firstToken());
        if (online != null) {
            return saveReport(source, player, input.resolve(online.uuid(), online.name()), dim, position);
        }
        messenger.findKnownPlayer(input.firstToken()).whenComplete((known, error) -> server.execute(() -> {
            if (!isCurrentReportAuthor(player)) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Не удалось определить игрока для репорта", error);
                source.sendFailure(Component.literal("DM Messenger: не удалось проверить ник игрока."));
                return;
            }
            KnownPlayer target = findOnlineReportTarget(input.firstToken());
            if (target == null && known != null) {
                ServerPlayer current = server.getPlayerList().getPlayer(known.uuid());
                if (current == null || current.hasDisconnected()) target = known;
            }
            ReportInput.Parsed report = target == null
                    ? input.resolve(null, null) : input.resolve(target.uuid(), target.name());
            saveReport(source, player, report, dim, position);
        }));
        return 1;
    }

    private KnownPlayer findOnlineReportTarget(String name) {
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        if (player == null || player.hasDisconnected()) return null;
        String canonicalName = player.getGameProfile().name();
        return canonicalName.equalsIgnoreCase(name) ? new KnownPlayer(player.getUUID(), canonicalName) : null;
    }

    private int saveReport(CommandSourceStack source, ServerPlayer player, ReportInput.Parsed report,
                           String dimension, Vec3 position) {
        if (!isCurrentReportAuthor(player)) return 0;
        if (report.body().isEmpty()) {
            source.sendFailure(Component.literal("Укажите причину обращения на игрока " + report.targetName() + "."));
            return 0;
        }
        if (!InputRules.text(report.body(), config.get().security().limits().maxTextLength(), false)) {
            source.sendFailure(Component.literal("Недопустимый текст обращения."));
            return 0;
        }
        database.createReport(player.getUUID(), player.getGameProfile().name(), report.body(),
                dimension, position.x, position.y, position.z, report.targetUuid(), report.targetName())
                .whenComplete((id, error) -> server.execute(() -> {
                    if (closed.get()) return;
                    if (error != null) {
                        DMMessenger.LOGGER.error("Не удалось создать репорт", error);
                        if (isCurrentReportAuthor(player)) {
                            source.sendFailure(Component.literal("DM Messenger: не удалось сохранить репорт."));
                        }
                    } else {
                        if (isCurrentReportAuthor(player)) {
                            source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fРепорт #" + id + " создан §7(статус: §eОткрыт§7)."), false);
                        }
                        chat.notifyAdminSystem(config.get().message("report.admin_notification"));
                    }
                }));
        return 1;
    }

    private boolean isCurrentReportAuthor(ServerPlayer player) {
        return !closed.get() && !player.hasDisconnected()
                && server.getPlayerList().getPlayer(player.getUUID()) == player
                && permissions.allowed(player, "dmmessenger.report.create");
    }

    public int listReports(CommandSourceStack source) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        boolean canViewAll = player == null || permissions.allowed(player, "dmmessenger.report.view.all");
        UUID filter = canViewAll ? null : player.getUUID();
        if (player != null) {
            ReportsGui.open(player, database, permissions, filter, false, () -> !closed.get(),
                    action -> allowRequest(player, action), this::loadReportPlayerPosition);
            return 1;
        }
        database.listReports(filter, 10).whenComplete((reports, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Не удалось получить список репортов", error);
                source.sendFailure(Component.literal("DM Messenger: ошибка чтения репортов."));
                return;
            }
            if (reports.isEmpty()) {
                source.sendSuccess(() -> Component.literal("Репортов пока нет."), false);
                return;
            }
            source.sendSuccess(() -> Component.literal("=== Репорты (последние " + reports.size() + ") ==="), false);
            for (var r : reports) {
                source.sendSuccess(() -> Component.literal(
                        "#" + r.id() + " [" + r.status() + "] " + r.authorName() + ": " + r.body()), false);
            }
        }));
        return 1;
    }

    public int openMyReports(CommandSourceStack source) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        ReportsGui.open(player, database, permissions, player.getUUID(), true, () -> !closed.get(),
                action -> allowRequest(player, action), this::loadReportPlayerPosition);
        return 1;
    }

    private CompletableFuture<ReportsGui.SavedPosition> loadReportPlayerPosition(UUID playerId) {
        Path dataFile = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(playerId + ".dat");
        return submitFile(() -> {
            try {
                // PlayerSaveHandler's public loader applies the data to a live entity.
                var data = NbtIo.readCompressed(dataFile, NbtAccounter.create(32L * 1024 * 1024));
                if (data.getString("Dimension").isEmpty()) return null;
                String dimensionId = data.getStringOr("Dimension", "");
                Identifier dimension = dimensionId.isBlank() ? null : Identifier.tryParse(dimensionId);
                var position = data.getListOrEmpty("Pos");
                if (dimension == null || position.size() != 3) return null;
                double x = position.getDoubleOr(0, Double.NaN);
                double y = position.getDoubleOr(1, Double.NaN);
                double z = position.getDoubleOr(2, Double.NaN);
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return null;
                return new ReportsGui.SavedPosition(dimension, x, y, z);
            } catch (NoSuchFileException missing) {
                return null;
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
    }

    public void onPlayerJoin(ServerPlayer player) {
        if (closed.get()) return;
        messenger.rememberPlayer(player.getUUID(), player.getName().getString()).exceptionally(error -> {
            DMMessenger.LOGGER.warn("Cannot remember connected player", error); return null;
        });
        if (!config.get().messenger().noticeOnJoin()) return;
        messenger.countTotalUnread(player.getUUID()).whenComplete((count, err) -> server.execute(() -> {
            if (closed.get() || player.hasDisconnected() || err != null || count == null || count <= 0) return;
            player.sendSystemMessage(ChatFormatter.notice("§6[DM] §fУ вас §e" + count
                    + " §fнепрочитанных ЛС. Откройте §b/messenger§f."), false);
        }));
    }

    public int openMessenger(CommandSourceStack source, String initialPeerNameOrNull) {
        if (closed.get()) return 0;
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        if (!config.get().messenger().enabled()) {
            source.sendFailure(ChatFormatter.notice("§c[DM] Мессенджер отключён в настройках."));
            return 0;
        }
        if (!hasClient(player.getUUID()) || !platform.canSend(player, OpenMessengerPayload.ID)) {
            source.sendFailure(ChatFormatter.notice("§c[DM] Интерфейс мессенджера требует клиентский мод DM Messenger."));
            return 0;
        }
        String peerUuid = "";
        String peerName = "";
        if (initialPeerNameOrNull != null && !initialPeerNameOrNull.isBlank()) {
            var resolved = resolvePlayerIdentity(initialPeerNameOrNull.trim());
            if (resolved != null && !resolved.id().equals(player.getUUID())) {
                peerUuid = resolved.id().toString();
                peerName = resolved.name();
            }
        }
        platform.send(player, new OpenMessengerPayload(peerUuid, peerName));
        sendMessengerDialogs(player, "");
        if (!peerUuid.isEmpty()) {
            UUID targetUuid = UUID.fromString(peerUuid);
            sendMessengerHistory(player, targetUuid, peerName, 0L);
            markDialogReadAndNotify(player, targetUuid);
        }
        return 1;
    }

    public int togglePrivateMessages(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return player == null ? 0 : privateMessages.toggleMessages(player.getUUID());
    }

    public int replyPrivateMessage(CommandSourceStack source, String message) {
        ServerPlayer sender = source.getPlayer();
        return sender == null ? 0 : privateMessages.reply(sender.getUUID(), message);
    }

    public int sendPrivateMessage(CommandSourceStack source, String targetName, String message) {
        ServerPlayer sender = source.getPlayer();
        if (sender == null) {
            source.sendFailure(Component.literal("Команда доступна только игроку."));
            return 0;
        }
        return privateMessages.send(sender.getUUID(), targetName, message);
    }

    private final class MinecraftPrivateMessagePlatform implements PrivateMessagePlatform {
        @Override public Session player(UUID uuid) {
            return snapshot(server.getPlayerList().getPlayer(uuid));
        }

        @Override public Session onlinePlayer(String name) {
            return snapshot(server.getPlayerList().getPlayerByName(name));
        }

        private Session snapshot(ServerPlayer player) {
            return player == null || player.hasDisconnected() ? null
                    : new Session(player.getUUID(), player.getGameProfile().name(), player.getId());
        }

        @Override public MessengerStore.KnownPlayer cachedPlayer(UUID uuid) {
            if (server.services().nameToIdCache() == null) return null;
            return server.services().nameToIdCache().get(uuid)
                    .map(profile -> new MessengerStore.KnownPlayer(profile.id(), profile.name())).orElse(null);
        }

        @Override public MessengerStore.KnownPlayer cachedPlayer(String name) {
            var profile = resolvePlayerIdentity(name);
            return profile == null ? null : new MessengerStore.KnownPlayer(profile.id(), profile.name());
        }

        @Override public boolean active() { return !closed.get(); }

        @Override public boolean allowed(UUID uuid, String permission) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            return player != null && permissions.allowed(player, permission);
        }

        @Override public SqliteStore.ActiveMute activeMute(UUID uuid) { return ServerRuntime.this.activeMute(uuid); }

        @Override public void execute(Runnable action) { if (active()) server.execute(action); }

        @Override public void notice(UUID uuid, Notice notice, String targetName, Throwable error) {
            if (error != null) DMMessenger.LOGGER.error("Ошибка операции с личными сообщениями: {}", notice, error);
            var player = server.getPlayerList().getPlayer(uuid);
            if (player == null || player.hasDisconnected()) return;
            if (notice == Notice.THROTTLED) {
                sendThrottled(player);
                return;
            }
            String message = switch (notice) {
                case NO_PERMISSION -> config.get().message("command.no_permission");
                case FORMAT_NO_PERMISSION -> config.get().message("format.no_permission").replace("{permission}", targetName);
                case CHANNEL_DISABLED -> "§c[DM] Личные сообщения отключены.";
                case PLAYER_NOT_FOUND -> "§c[DM] Игрок " + targetName + " не найден.";
                case PLAYER_OFFLINE -> "§cИгрок " + targetName + " не найден в сети.";
                case SELF_MESSAGE -> "§c[DM] Нельзя отправить личное сообщение самому себе.";
                case SELF_IGNORE -> "§cНельзя игнорировать самого себя.";
                case TARGET_DISABLED -> "§c" + config.get().message("private.disabled");
                case IGNORED -> "§c" + config.get().message("private.ignored").replace("{player}", targetName);
                case NO_REPLY -> "§c[DM] Некому отвечать — у вас ещё не было диалогов.";
                case SEND_FAILED -> "§c[DM] Не удалось отправить сообщение.";
                case SAVE_FAILED -> "§c[DM] Ошибка сохранения сообщения.";
                case TOGGLE_ENABLED -> "§6[DM] §fЛичные сообщения §aвключены§f.";
                case TOGGLE_DISABLED -> "§6[DM] §fЛичные сообщения §cвыключены§f.";
                case TOGGLE_FAILED -> "§c[DM] Ошибка сохранения настройки ЛС.";
                case IGNORE_ADDED -> "§6[DM] §fИгрок §e" + targetName + " §fдобавлен в чёрный список.";
                case IGNORE_REMOVED -> "§6[DM] §fИгрок §e" + targetName + " §fудалён из чёрного списка.";
                case IGNORE_FAILED -> "§cОшибка обновления чёрного списка.";
                case THROTTLED -> throw new IllegalStateException("Throttle notice already handled");
                case REPEATED_TEXT -> config.get().message("chat.repeat");
            };
            player.sendSystemMessage(ChatFormatter.notice(message), false);
        }

        @Override public void muted(UUID uuid, SqliteStore.ActiveMute mute) {
            var player = server.getPlayerList().getPlayer(uuid);
            if (player != null && !player.hasDisconnected()) chat.sendMuteNotice(player, mute);
        }

        @Override public void delivered(Session sender, Session receiver, MessengerStore.SavedMessage message, boolean fromGui) {
            ServerPlayer outgoing = server.getPlayerList().getPlayer(sender.uuid());
            ServerPlayer incoming = receiver == null ? null : server.getPlayerList().getPlayer(receiver.uuid());
            if (incoming != null) {
                chat.deliverPrivateMessage(outgoing, incoming, message.body());
                pushMessengerEvent(incoming, sender.uuid(), sender.name(), message, false);
            } else {
                chat.deliverOfflinePrivateMessage(outgoing, message.receiverName(), message.body());
            }
            pushMessengerEvent(outgoing, message.receiverUuid(), message.receiverName(), message, true);
            if (fromGui) sendMessengerDialogs(outgoing, "");
        }
    }

    public void handleMessengerAction(ServerPlayer player, MessengerActionPayload payload) {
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
                    messenger.markChannelRead(player.getUUID(), target, historyTypes(player, target));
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
                    messenger.markChannelRead(player.getUUID(), target, historyTypes(player, target));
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
                    privateMessages.send(player.getUUID(), peerUuid, resolveNameByUuid(peerUuid), text, true);
                }
            }
            case "OPEN_BY_NAME" -> openMessenger(player.createCommandSourceStack(), text);
            case "DELETE_MSG_ME" -> {
                if (target.isEmpty() || payload.beforeId() <= 0) return;
                messenger.hideMessageForMe(player.getUUID(), target, payload.beforeId(), historyTypes(player, target));
            }
            case "DELETE_MSG_ALL" -> {
                if (MessengerStore.isChannelDialog(target) || payload.beforeId() <= 0) return;
                messenger.deletePrivateMessageForAll(player.getUUID(), payload.beforeId())
                        .whenComplete((peerUuid, err) -> server.execute(() -> {
                            if (closed.get() || err != null || peerUuid == null) return;
                            ServerPlayer peer = server.getPlayerList().getPlayer(peerUuid);
                            if (peer != null && hasClient(peer.getUUID())
                                    && platform.canSend(peer, MessengerEventPayload.ID)) {
                                platform.send(peer, new MessengerEventPayload(
                                        player.getUUID().toString(), player.getName().getString(), "", true,
                                        new MessengerHistoryPayload.MessageEntry(
                                                -2L, false, String.valueOf(payload.beforeId()), 0, 0, 0, true)));
                            }
                        }));
            }
            case "CLEAR_HISTORY" -> {
                if (target.isEmpty()) return;
                messenger.clearOrDeleteDialog(player.getUUID(), target, false, historyTypes(player, target));
            }
            case "DELETE_DIALOG" -> {
                if (target.isEmpty()) return;
                messenger.clearOrDeleteDialog(player.getUUID(), target, true, historyTypes(player, target));
            }
            default -> { }
        }
    }

    private void onChannelMessage(
            String dialogId, String subType, UUID senderUuid, String senderName, String body, List<UUID> recipients) {
        if (closed.get()) return;
        if (!MessengerStore.isChannelDialog(dialogId)) dialogId = "general";
        final String savedDialogId = dialogId;
        String cType = "general".equals(dialogId) ? "general" : ("admin".equals(dialogId) ? "admin" : "group");
        String cKey = dialogId.startsWith("group:") ? dialogId.substring("group:".length()) : dialogId;
        List<UUID> localViewers = recipients;
        messenger.saveChannelMessage(cType, cKey, subType, senderUuid, senderName, body, localViewers)
                .whenComplete((saved, err) -> server.execute(() -> {
                    if (closed.get() || err != null || saved == null) return;
                    String prefix = "local".equals(subType) ? "[Л] " : ("global".equals(subType) ? "[Г] " : "");
                    String formattedBody = prefix + senderName + ": " + body;
                    for (UUID rUuid : recipients) {
                        ServerPlayer target = server.getPlayerList().getPlayer(rUuid);
                        if (target == null || !hasClient(rUuid)
                                || !platform.canSend(target, MessengerEventPayload.ID)) {
                            continue;
                        }
                        if (!"group".equals(subType) && !readableChannelTypes(target).contains(subType)) continue;
                        boolean outgoing = rUuid.equals(senderUuid);
                        platform.send(target, new MessengerEventPayload(
                            savedDialogId, dialogTitle(savedDialogId), "", true,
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

    private void sendChannelHistory(ServerPlayer player, String dialogId, long beforeId) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, MessengerHistoryPayload.ID)) return;
        if (dialogId.startsWith("group:")) {
            long groupId;
            try { groupId = Long.parseLong(dialogId.substring(6)); }
            catch (NumberFormatException e) { return; }
            groups.getGroupDetails(groupId).whenComplete((details, error) -> server.execute(() -> {
                if (closed.get() || player.hasDisconnected() || error != null || details == null) return;
                if (details.members().stream().anyMatch(m -> m.playerUuid().equals(player.getUUID()))) {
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

    private void sendAuthorizedChannelHistory(ServerPlayer player, String dialogId, long beforeId) {
        int pageSize = 30;
        java.util.Set<String> types = historyTypes(player, dialogId);
        messenger.loadChannelHistory(player.getUUID(), dialogId, beforeId, pageSize + 1, types)
                .whenComplete((list, err) -> server.execute(() -> {
                    if (closed.get() || player.hasDisconnected() || err != null || list == null) return;
                    if (types != null && !readableChannelTypes(player).containsAll(types)) return;
                    boolean hasMore = list.size() > pageSize;
                    List<MessengerStore.ChannelMessage> page = hasMore ? list.subList(1, list.size()) : list;
                    List<MessengerHistoryPayload.MessageEntry> entries = page.stream()
                            .map(m -> channelEntry(m, player.getUUID()))
                            .toList();
                    platform.send(player, new MessengerHistoryPayload(
                            dialogId, dialogTitle(dialogId), "", true, hasMore, entries));
                }));
    }

    private java.util.Set<String> readableChannelTypes(ServerPlayer player) {
        return dmmessenger.chat.ChannelAccess.readableTypes(config.get(), voiceSnapshot(player),
                hasClient(player.getUUID()), node -> permissions.allowed(player, node));
    }

    private java.util.Set<String> historyTypes(ServerPlayer player, String dialogId) {
        return dialogId.startsWith("group:") ? null : readableChannelTypes(player);
    }

    static MessengerHistoryPayload.MessageEntry channelEntry(MessengerStore.ChannelMessage message, UUID viewer) {
        long voiceId = message.voiceId() == null ? -1L : message.voiceId();
        String prefix = "local".equals(message.subType()) ? "[Л] "
                : ("global".equals(message.subType()) ? "[Г] " : "");
        String body = voiceId > 0 ? message.senderName() : prefix + message.senderName() + ": " + message.body();
        return new MessengerHistoryPayload.MessageEntry(message.id(), message.senderUuid().equals(viewer), body, voiceId,
                message.voiceDurationMs(), message.createdAt(), true);
    }

    private void sendMessengerDialogs(ServerPlayer player, String query) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, MessengerDialogsPayload.ID)) return;
        String q = query == null ? "" : query.trim();
        var dialogsFuture = messenger.loadDialogs(player.getUUID(), 50);
        var myGroupsFuture = groups.listPlayerGroups(player.getUUID());
        java.util.Set<String> readable = readableChannelTypes(player);
        var generalFuture = messenger.loadChannelDialogSummary(player.getUUID(), "general", readable);
        var adminDef = config.get().channels().get("admin");
        boolean canAdmin = adminDef != null && permissions.allowed(player, adminDef.readPermission());
        var adminFuture = canAdmin
                ? messenger.loadChannelDialogSummary(player.getUUID(), "admin", readable)
                : CompletableFuture.completedFuture((MessengerStore.ChannelDialogSummary) null);
        var searchFuture = q.isEmpty()
                ? CompletableFuture.completedFuture(List.<MessengerStore.KnownPlayer>of())
                : messenger.searchKnownPlayers(q, player.getUUID(), 20);
        var groupSummaries = myGroupsFuture.thenCompose(list -> {
            java.util.Map<String, CompletableFuture<MessengerStore.ChannelDialogSummary>> futures = new java.util.HashMap<>();
            for (var group : list) {
                String key = "group:" + group.id();
                futures.put(key, messenger.loadChannelDialogSummary(player.getUUID(), key));
            }
            return CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new)).thenApply(unused -> {
                java.util.Map<String, MessengerStore.ChannelDialogSummary> result = new java.util.HashMap<>();
                futures.forEach((key, future) -> result.put(key, future.join()));
                return result;
            });
        });
        CompletableFuture.allOf(dialogsFuture, myGroupsFuture, generalFuture, adminFuture, searchFuture, groupSummaries)
                .whenComplete((v, err) -> server.execute(() -> {
            if (closed.get() || player.hasDisconnected() || err != null) return;
            if (!readableChannelTypes(player).containsAll(readable)) return;
            List<MessengerDialogsPayload.DialogEntry> dialogEntries = new ArrayList<>();
            var gen = generalFuture.join();
            if (gen != null) {
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        "general", "Общий чат", "", true,
                        gen.lastPreview(), gen.lastMessageAt(), gen.unreadCount()));
            }
            var adm = adminFuture.join();
            var currentAdmin = config.get().channels().get("admin");
            if (adm != null && currentAdmin != null && currentAdmin.enabled()
                    && permissions.allowed(player, currentAdmin.readPermission())) {
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        "admin", "Модерация", "", true,
                        adm.lastPreview(), adm.lastMessageAt(), adm.unreadCount()));
            }
            for (var g : myGroupsFuture.join()) {
                String gId = "group:" + g.id();
                var gs = groupSummaries.join().get(gId);
                if (gs != null && !gs.hidden()) {
                    dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                            gId, g.name(), "", true,
                            gs.lastPreview(), gs.lastMessageAt(), gs.unreadCount()));
                }
            }
            for (var d : dialogsFuture.join()) {
                ServerPlayer onlinePeer = server.getPlayerList().getPlayer(d.peerUuid());
                String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
                dialogEntries.add(new MessengerDialogsPayload.DialogEntry(
                        d.peerUuid().toString(), d.peerName(), prefix, onlinePeer != null,
                        d.lastPreview(), d.lastMessageAt(), d.unreadCount()));
            }
            List<MessengerDialogsPayload.PlayerSearchEntry> searchEntries = new ArrayList<>();
            if (!q.isEmpty()) {
                java.util.Set<UUID> seen = new java.util.HashSet<>();
                String lowerQ = q.toLowerCase(java.util.Locale.ROOT);
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (p.getUUID().equals(player.getUUID())) continue;
                    if (p.getName().getString().toLowerCase(java.util.Locale.ROOT).contains(lowerQ)) {
                        seen.add(p.getUUID());
                        searchEntries.add(new MessengerDialogsPayload.PlayerSearchEntry(
                                p.getStringUUID(), p.getName().getString(), permissions.prefix(p), true));
                    }
                }
                for (var kp : searchFuture.join()) {
                    if (seen.add(kp.uuid())) {
                        ServerPlayer online = server.getPlayerList().getPlayer(kp.uuid());
                        searchEntries.add(new MessengerDialogsPayload.PlayerSearchEntry(
                                kp.uuid().toString(), kp.name(),
                                online != null ? permissions.prefix(online) : "", online != null));
                    }
                }
            }
            dialogEntries.sort((left, right) -> dmmessenger.messenger.DialogOrder.compare(left.peerUuid(), left.lastMessageAt(),
                    right.peerUuid(), right.lastMessageAt()));
            platform.send(player, new MessengerDialogsPayload(dialogEntries, searchEntries));
        }));
    }

    private void sendMessengerHistory(ServerPlayer player, UUID peerUuid, String peerName, long beforeId) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, MessengerHistoryPayload.ID)) return;
        int pageSize = config.get().messenger().historyPageSize();
        messenger.loadHistory(player.getUUID(), peerUuid, beforeId, pageSize + 1)
                .whenComplete((rows, err) -> server.execute(() -> {
                    if (closed.get() || player.hasDisconnected() || err != null) return;
                    boolean hasMore = rows.size() > pageSize;
                    List<MessengerStore.SavedMessage> slice = hasMore ? rows.subList(1, rows.size()) : rows;
                    List<MessengerHistoryPayload.MessageEntry> entries = slice.stream()
                            .map(m -> privateEntry(m, m.senderUuid().equals(player.getUUID())))
                            .toList();
                    ServerPlayer onlinePeer = server.getPlayerList().getPlayer(peerUuid);
                    String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
                    String actualName = onlinePeer != null ? onlinePeer.getName().getString() : peerName;
                    platform.send(player, new MessengerHistoryPayload(
                            peerUuid.toString(), actualName, prefix, onlinePeer != null, hasMore, entries));
                }));
    }

    private void markDialogReadAndNotify(ServerPlayer reader, UUID peerUuid) {
        messenger.markDialogRead(reader.getUUID(), peerUuid).whenComplete((updated, err) -> server.execute(() -> {
            if (closed.get() || err != null || updated == null || updated <= 0) return;
            ServerPlayer peer = server.getPlayerList().getPlayer(peerUuid);
            if (peer != null && hasClient(peerUuid) && platform.canSend(peer, MessengerEventPayload.ID)) {
                platform.send(peer, new MessengerEventPayload(
                        reader.getStringUUID(), reader.getName().getString(),
                        permissions.prefix(reader), true,
                        new MessengerHistoryPayload.MessageEntry(-1L, true, "", -1L, 0, 0L, true)));
            }
        }));
    }

    private void pushMessengerEvent(
            ServerPlayer receiver, UUID peerUuid, String peerName,
            MessengerStore.SavedMessage saved, boolean outgoing) {
        if (!hasClient(receiver.getUUID()) || !platform.canSend(receiver, MessengerEventPayload.ID)) return;
        ServerPlayer onlinePeer = server.getPlayerList().getPlayer(peerUuid);
        String prefix = onlinePeer != null ? permissions.prefix(onlinePeer) : "";
        platform.send(receiver, new MessengerEventPayload(
                peerUuid.toString(), peerName, prefix, onlinePeer != null,
                privateEntry(saved, outgoing)));
    }

    static MessengerHistoryPayload.MessageEntry privateEntry(MessengerStore.SavedMessage message, boolean outgoing) {
        long voiceId = message.voiceId() == null ? -1L : message.voiceId();
        String body = voiceId > 0 ? message.senderName() : message.body();
        return new MessengerHistoryPayload.MessageEntry(message.id(), outgoing, body, voiceId,
                message.voiceDurationMs(), message.createdAt(), message.readAt() != null);
    }

    public void handleVoiceSend(ServerPlayer sender, VoiceSendPayload payload) {
        var opts = config.get().messenger();
        if (!InputRules.text(payload.targetUuid(), InputRules.MAX_TARGET, false)
                || payload.audioData() == null || !canUploadVoice(sender, payload)
                || !requestGuard.allow(sender.getUUID(), VOICE_UPLOAD)
                || !requestGuard.allow(sender.getUUID(), UPLOAD_BYTES, payload.audioData().length)) return;
        if (!requestGuard.reserveVoice(sender.getUUID(), opts.voiceCooldownSeconds())) {
            notifyThrottled(sender);
            return;
        }
        SqliteStore.ActiveMute mute = activeMute(sender.getUUID());
        if (mute != null && !permissions.allowed(sender, "dmmessenger.mute.bypass")) {
            chat.sendMuteNotice(sender, mute);
            return;
        }
        submitFile(() -> validVoiceData(payload.audioData(), payload.durationMs(), opts.maxVoiceSeconds()))
                .whenComplete((valid, error) -> server.execute(() -> {
                    if (error != null || !Boolean.TRUE.equals(valid) || !canUploadVoice(sender, payload)) return;
                    String target = payload.targetUuid();
                    if (VoiceRoutingPolicy.isChannelTarget(target)) {
                        withVoiceRoute(sender, target, payload, route -> startChannelVoice(sender, route, payload));
                        return;
                    }
                    UUID peer = parseUuidSafe(target);
                    if (peer == null) return;
                    int durationMs = payload.durationMs();
                    String body = String.format("Голосовое (%d:%02d)", durationMs / 60000, durationMs / 1000 % 60);
                    privateMessages.sendVoice(sender.getUUID(), peer, peer.toString(), body, durationMs,
                            () -> canUploadVoice(sender, payload), () -> saveVoice(sender.getUUID(), payload));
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

    private void withVoiceRoute(ServerPlayer sender, String target, VoiceSendPayload payload,
                                java.util.function.Consumer<Route> result) {
        if (!canRouteVoice(sender, payload)) return;
        if (target.startsWith("group:")) {
            long groupId;
            try { groupId = Long.parseLong(target.substring(6)); }
            catch (NumberFormatException e) { return; }
            if (groupId <= 0) return;
            groups.getGroupDetails(groupId).whenComplete((details, error) -> server.execute(() -> {
                if (error != null || !canRouteVoice(sender, payload)) return;
                result.accept(VoiceRoutingPolicy.group(config.get(), details, voiceSnapshot(sender), voicePlayers(), this::hasClient));
            }));
            return;
        }
        result.accept(voiceRoute(target, voiceSnapshot(sender)));
    }

    private void startChannelVoice(ServerPlayer sender, Route route, VoiceSendPayload payload) {
        if (route.denial() == null) {
            persistChannelVoice(sender, route, payload);
            return;
        }
        Component notice = switch (route.denial()) {
            case CHAT_DISABLED -> ChatFormatter.translatableNotice("dmmessenger.voice.disabled_chat",
                    "В этом чате голосовые сообщения отключены.");
            case GROUPS_DISABLED -> ChatFormatter.translatableNotice("dmmessenger.voice.disabled_groups",
                    "Голосовые сообщения в групповых чатах отключены.");
            case GROUP_DISABLED -> ChatFormatter.translatableNotice("dmmessenger.voice.disabled_group",
                    "В этой группе голосовые сообщения отключены.");
            case NOT_ALLOWED -> ChatFormatter.notice("[DM] You cannot send voice messages in this chat.");
        };
        sender.sendSystemMessage(notice, false);
    }

    private Route voiceRoute(String target, PlayerSnapshot sender) {
        return VoiceRoutingPolicy.channel(config.get(), target, globalDefaultPlayers.contains(sender.uuid()),
                sender, voicePlayers(), this::hasClient, this::voicePermission);
    }

    private static PlayerSnapshot voiceSnapshot(ServerPlayer player) {
        return new PlayerSnapshot(player.getUUID(), player.getGameProfile().name(),
                player.level().dimension().identifier().toString(), player.getX(), player.getZ(), player.getId());
    }

    private List<PlayerSnapshot> voicePlayers() {
        return server.getPlayerList().getPlayers().stream().filter(player -> !player.hasDisconnected())
                .map(ServerRuntime::voiceSnapshot).toList();
    }

    private boolean voicePermission(UUID uuid, String permission) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        return player != null && !player.hasDisconnected() && permissions.allowed(player, permission);
    }

    private boolean currentVoicePlayer(ServerPlayer player) {
        return !closed.get() && !player.hasDisconnected() && hasClient(player.getUUID())
                && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    private boolean canUploadVoice(ServerPlayer sender, VoiceSendPayload payload) {
        return currentVoicePlayer(sender)
                && VoiceRoutingPolicy.acceptsUpload(config.get(), payload.audioData().length, payload.durationMs());
    }

    private boolean canRouteVoice(ServerPlayer sender, VoiceSendPayload payload) {
        return canUploadVoice(sender, payload) && (activeMute(sender.getUUID()) == null
                || permissions.allowed(sender, "dmmessenger.mute.bypass"));
    }

    private CompletableFuture<Long> saveVoice(UUID sender, VoiceSendPayload payload) {
        var opts = config.get().messenger();
        byte[] data = payload.audioData();
        return submitFile(() -> {
            try {
                return voiceStorage(opts.voiceStorageDir()).save(sender, data, opts.maxVoiceStorageMb());
            } catch (Exception failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }).thenCompose(fileName -> messenger.saveVoiceNote(sender, fileName, payload.durationMs(), data.length));
    }

    private void persistChannelVoice(ServerPlayer sender, Route initial, VoiceSendPayload payload) {
        UUID senderId = sender.getUUID();
        String senderName = sender.getGameProfile().name();
        String target = VoiceRoutingPolicy.target(initial);
        saveVoice(senderId, payload).whenComplete((voiceId, error) -> server.execute(() -> {
            if (error != null) {
                channelVoiceSaveFailed(sender, error);
                return;
            }
            withVoiceRoute(sender, target, payload, beforeSave -> {
                if (beforeSave.denial() != null) return;
                List<UUID> viewers = VoiceRoutingPolicy.retainedRecipients(initial, beforeSave).stream().map(PlayerSnapshot::uuid).toList();
                messenger.saveChannelVoice(initial.channelType(), initial.channelKey(), initial.subType(), senderId, senderName,
                        voiceId, payload.durationMs(), viewers).whenComplete((recording, saveError) -> server.execute(() -> {
                    if (saveError != null) channelVoiceSaveFailed(sender, saveError);
                    else if (recording != null) withVoiceRoute(sender, target, payload,
                            current -> deliverChannelVoice(sender, initial, current, recording));
                }));
            });
        }));
    }

    private void channelVoiceSaveFailed(ServerPlayer sender, Throwable error) {
        DMMessenger.LOGGER.error("Failed to save channel voice message", error);
        if (currentVoicePlayer(sender)) sender.sendSystemMessage(ChatFormatter.notice("[DM] Voice message could not be saved."), false);
    }

    private void deliverChannelVoice(ServerPlayer sender, Route original, Route current,
                                     MessengerStore.SavedChannelVoice recording) {
        if (current.denial() != null) return;
        var saved = recording.message();
        int durationMs = saved.voiceDurationMs();
        String seconds = String.format("%d:%02d", durationMs / 60000, (durationMs / 1000) % 60);
        Component voice = Component.translatableWithFallback("dmmessenger.voice.play", "[▶ Голосовое %s]", seconds).withStyle(style -> style
                .withColor(0x75B7FF)
                .withClickEvent(new net.minecraft.network.chat.ClickEvent.SuggestCommand( "__dm_voice:" + saved.voiceId())));
        Component line = "group".equals(current.channelType()) ? Component.literal(sender.getName().getString() + ": ").append(voice)
                : chat.formatVoiceMessage(sender, current.subType(), voice);
        String dialogId = current.dialogId();
        var recordedViewers = java.util.Set.copyOf(recording.viewers());
        boolean hasListener = false;
        for (PlayerSnapshot recipient : VoiceRoutingPolicy.retainedRecipients(original, current)) {
            if (!recordedViewers.contains(recipient.uuid())) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(recipient.uuid());
            if (player == null || !currentVoicePlayer(player) || player.getId() != recipient.sessionId()) continue;
            boolean outgoing = recipient.uuid().equals(sender.getUUID());
            if (!outgoing) hasListener = true;
            if (platform.canSend(player, TabMessagePayload.ID)) {
                platform.send(player, new TabMessagePayload(dialogId, line));
            }
            if (platform.canSend(player, MessengerEventPayload.ID)) {
                platform.send(player, new MessengerEventPayload(
                        dialogId, dialogTitle(dialogId), "", true,
                        channelEntry(saved, recipient.uuid())));
            }
        }
        if ("local".equals(current.subType()) && !hasListener && config.get().channels().get("local").notifyNoReceivers()
                && platform.canSend(sender, TabMessagePayload.ID)) {
            platform.send(sender, new TabMessagePayload("general", Component.translatableWithFallback(
                    "dmmessenger.local.no_receivers", config.get().message("local.no_receivers"))));
        }
    }

    public void handleVoiceRequest(ServerPlayer player, VoiceRequestPayload payload) {
        if (!canDownloadVoice(player) || payload.voiceId() <= 0 || !requestGuard.allow(player.getUUID(), VOICE_DOWNLOAD)) return;
        var lease = voiceDownloads.acquire(player.getUUID(), payload.voiceId(),
                config.get().security().concurrentDownloads(), config.get().security().globalConcurrentDownloads());
        if (lease == null) return;
        String storageDir = config.get().messenger().voiceStorageDir();
        messenger.getAuthorizedVoiceNote(payload.voiceId(), player.getUUID()).whenComplete((meta, err) -> server.execute(() -> {
            if (err != null || meta == null || !canDownloadVoice(player) || !canReadVoice(player, meta)) {
                lease.close();
                return;
            }
            submitFile(() -> {
                try {
                    return voiceStorage(storageDir).load(meta.fileName());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).whenComplete((bytes, loadErr) -> {
                if (closed.get() || loadErr != null || bytes == null) {
                    lease.close();
                    return;
                }
                // Membership or permissions may have changed while the disk read was queued.
                messenger.getAuthorizedVoiceNote(payload.voiceId(), player.getUUID())
                        .whenComplete((current, authErr) -> server.execute(() -> {
                    try {
                        if (authErr != null || !meta.equals(current) || !canDownloadVoice(player) || !canReadVoice(player, current)
                                || !storageDir.equals(config.get().messenger().voiceStorageDir())
                                || bytes.length > config.get().security().limits().maxVoiceBytes()
                                || !requestGuard.allow(player.getUUID(), DOWNLOAD_BYTES, bytes.length)) return;
                        platform.send(player, new VoiceDataPayload(current.id(), current.durationMs(), bytes));
                    } finally { lease.close(); }
                }));
            });
        }));
    }

    private boolean canDownloadVoice(ServerPlayer player) {
        return currentVoicePlayer(player) && VoiceRoutingPolicy.enabled(config.get())
                && platform.canSend(player, VoiceDataPayload.ID);
    }

    private boolean canReadVoice(ServerPlayer player, MessengerStore.VoiceMeta meta) {
        return VoiceRoutingPolicy.canRead(config.get(), meta.channelType(), player.getUUID(), this::voicePermission);
    }

    private String resolveNameByUuid(UUID uuid) {
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        if (online != null) return online.getName().getString();
        if (server.services().nameToIdCache() != null) {
            var cached = server.services().nameToIdCache().get(uuid);
            if (cached.isPresent()) return cached.get().name();
        }
        return uuid.toString().substring(0, 8);
    }

    public int toggleIgnore(CommandSourceStack source, String targetName) {
        ServerPlayer player = source.getPlayer();
        return player == null ? 0 : privateMessages.toggleIgnore(player.getUUID(), targetName);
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

    public int mutePlayer(CommandSourceStack source, String targetName, String rawArgs) {
        if (closed.get()) return 0;
        var resolved = resolvePlayerIdentity(targetName);
        if (resolved == null) {
            source.sendFailure(ChatFormatter.notice("§c[DM] Игрок " + targetName + " не найден (ни в сети, ни в кэше сервера)."));
            return 0;
        }
        UUID targetUuid = resolved.id();
        String exactName = resolved.name();

        MuteDurationParser.ParsedMuteArgs parsed = MuteDurationParser.parseArgs(rawArgs);
        ServerPlayer actor = source.getPlayer();
        UUID actorUuid = actor != null ? actor.getUUID() : null;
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
                        source.sendFailure(ChatFormatter.notice("§c[DM] Не удалось сохранить мут в БД."));
                    } else {
                        activeMutes.put(targetUuid, saved);
                        DMMessenger.LOGGER.info("[Moderation] {} muted {} ({}) reason={}",
                                actorName, exactName, durationText, parsed.reason());
                        source.sendSuccess(() -> ChatFormatter.notice(
                                "§6[DM] §fИгрок §e" + exactName + " §fзаглушен §7(" + durationText + ")." + reasonPart), false);
                        ServerPlayer online = server.getPlayerList().getPlayer(targetUuid);
                        if (online != null) {
                            online.sendSystemMessage(ChatFormatter.notice(
                                    "§c[DM] Вы были заглушены §7(" + durationText + ")." + reasonPart), false);
                            if (permissions.allowed(online, "dmmessenger.mute.bypass")) {
                                source.sendSuccess(() -> ChatFormatter.notice(
                                        "§e[DM] Примечание: у игрока §f" + exactName
                                                + " §eесть право §fdmmessenger.mute.bypass§e — он сможет обходить мут."), false);
                            }
                        }
                    }
                }));
        return 1;
    }

    public int unmutePlayer(CommandSourceStack source, String targetName) {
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
                source.sendFailure(ChatFormatter.notice("§c[DM] Игрок " + targetName + " не найден."));
                return 0;
            }
            foundUuid = resolved.id();
            exactName = resolved.name();
        }

        UUID targetUuid = foundUuid;
        String finalName = exactName;
        ServerPlayer actor = source.getPlayer();
        UUID actorUuid = actor != null ? actor.getUUID() : null;
        String actorName = actor != null ? actor.getName().getString() : "Console";
        activeMutes.remove(targetUuid);

        database.revokeMutes(targetUuid, actorUuid).whenComplete((revokedCount, error) -> server.execute(() -> {
            if (closed.get()) return;
            if (error != null) {
                DMMessenger.LOGGER.error("Не удалось снять мут с {}", finalName, error);
                source.sendFailure(ChatFormatter.notice("§c[DM] Ошибка при снятии мута в БД."));
            } else if (revokedCount == null || revokedCount == 0) {
                source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §7У игрока §f" + finalName + " §7нет активного мута."), false);
            } else {
                DMMessenger.LOGGER.info("[Moderation] {} unmuted {}", actorName, finalName);
                source.sendSuccess(() -> ChatFormatter.notice("§6[DM] §fС игрока §e" + finalName + " §fснят мут."), false);
                ServerPlayer online = server.getPlayerList().getPlayer(targetUuid);
                if (online != null) {
                    online.sendSystemMessage(ChatFormatter.notice("§a[DM] Ваш мут был снят."), false);
                }
            }
        }));
        return 1;
    }

    private record PlayerIdentity(UUID id, String name) { }

    private PlayerIdentity resolvePlayerIdentity(String name) {
        ServerPlayer online = server.getPlayerList().getPlayerByName(name);
        if (online != null) {
            return new PlayerIdentity(online.getUUID(), online.getName().getString());
        }
        if (server.services().nameToIdCache() != null) {
            var cached = server.services().nameToIdCache().get(name);
            if (cached.isPresent()) {
                return new PlayerIdentity(cached.get().id(), cached.get().name());
            }
        }
        return null;
    }

    public int reload(CommandSourceStack source) {
        return reloadFrom(source, loader::load);
    }

    private void syncVoiceAvailability(ServerPlayer player) {
        if (!hasClient(player.getUUID()) || !platform.canSend(player, dmmessenger.network.VoiceAvailabilityPayload.ID)) return;
        if ((clientSessions.getOrDefault(player.getUUID(), 0) & dmmessenger.protocol.ProtocolVersion.CAP_VOICE_AVAILABILITY) == 0) return;
        var voice = config.get().messenger();
        boolean enabled = voice.enabled() && voice.voiceEnabled();
        platform.send(player, new dmmessenger.network.VoiceAvailabilityPayload(
                new dmmessenger.protocol.Messages.VoiceAvailability(enabled && voice.localChatVoice(),
                        enabled && voice.globalChatVoice(), enabled && voice.adminChatVoice(), enabled && voice.groupsChatsVoice())));
    }

    public int setChatVoice(CommandSourceStack source, boolean moderation, boolean enabled) {
        String permission = moderation ? "dmmessenger.voicemessages.admin.toggle" : "dmmessenger.voicemessages.general.toggle";
        if (closed.get() || !permissions.allowed(source, permission)) {
            source.sendFailure(ChatFormatter.notice(config.get().message("command.no_permission")));
            return 0;
        }
        try {
            submitFile(() -> { loader.setChatVoice(moderation, enabled); return true; })
                    .whenComplete((saved, error) -> server.execute(() -> {
                        if (closed.get()) return;
                        if (error != null) {
                            DMMessenger.LOGGER.error("Cannot save voice chat settings", error);
                            source.sendFailure(ChatFormatter.notice(config.get().message("command.reload.failed")));
                            return;
                        }
                        config.updateAndGet(current -> current.withChatVoice(moderation, enabled));
                        for (ServerPlayer player : server.getPlayerList().getPlayers()) syncVoiceAvailability(player);
                        source.sendSuccess(() -> ChatFormatter.notice("[DM] /" + (moderation ? "adminvoicemes" : "genvoicemes")
                                + ": " + (enabled ? "on" : "off")), false);
                    }));
            return 1;
        } catch (RuntimeException error) {
            source.sendFailure(ChatFormatter.notice(config.get().message("command.reload.failed")));
            return 0;
        }
    }

    public int setConfigLanguage(CommandSourceStack source, String language) {
        return reloadFrom(source, () -> loader.changeCommentLanguage(language));
    }

    private int reloadFrom(CommandSourceStack source, java.util.function.Supplier<ConfigSnapshot> operation) {
        if (closed.get()) return 0;
        if (!permissions.allowed(source, "dmmessenger.reload")) {
            source.sendFailure(ChatFormatter.notice(config.get().message("command.no_permission")));
            return 0;
        }
        try {
            submitFile(operation).whenComplete((candidate, error) -> {
                if (closed.get()) return;
                server.execute(() -> {
                    if (closed.get()) return;
                    if (!permissions.allowed(source, "dmmessenger.reload")) {
                        source.sendFailure(ChatFormatter.notice(config.get().message("command.no_permission")));
                    } else if (error != null) {
                        DMMessenger.LOGGER.error("Конфигурация отклонена; прежние настройки сохранены", error);
                        source.sendFailure(ChatFormatter.notice(config.get().message("command.reload.failed")));
                    } else if (!candidate.database().equals(config.get().database())) {
                        source.sendFailure(ChatFormatter.notice(config.get().message("command.reload.restart")));
                    } else {
                        // No caller can observe a partially applied collection of YAML files.
                        config.set(candidate);
                        requestGuard.configure(candidate.security());
                        groups.configurePasswords(candidate.security().passwords());
                        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                            syncTabs(p);
                        }
                        source.sendSuccess(() -> ChatFormatter.notice(candidate.message("command.reload.ok")), false);
                    }
                });
            });
            return 1;
        } catch (RuntimeException error) {
            source.sendFailure(ChatFormatter.notice(config.get().message("command.reload.failed")));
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
        DMMessenger.LOGGER.info("DM Messenger остановлен: очередь БД завершена, соединение закрыто");
    }
}
