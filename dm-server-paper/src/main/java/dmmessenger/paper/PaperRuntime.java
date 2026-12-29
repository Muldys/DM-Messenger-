package dmmessenger.paper;

import dmmessenger.chat.ChatPlatform;
import dmmessenger.chat.ChatService;
import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.config.ConfigLoader;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.database.SqliteStore;
import dmmessenger.format.ChatTemplate;
import dmmessenger.format.TextFormatter;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.security.PacketIngressGuard;
import dmmessenger.groups.GroupNames;
import dmmessenger.groups.GroupRepository;
import dmmessenger.groups.GroupStore;
import dmmessenger.messenger.MessengerStore;
import dmmessenger.messenger.MessengerRepository;
import dmmessenger.messenger.PrivateMessagePlatform;
import dmmessenger.messenger.PrivateMessageService;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.MuteDurationParser;
import dmmessenger.paper.network.PaperTransport;
import dmmessenger.permissions.PermissionPolicy;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.CallMessages;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.util.Tristate;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Paper-specific players, permissions, scheduling and service composition. */
public final class PaperRuntime implements AutoCloseable, GroupActions.Context, ReportActions.Context {
    final JavaPlugin plugin;
    final Path directory;
    private final ConfigLoader loader;
    private final AtomicReference<ConfigSnapshot> configuration;
    private final SqliteStore database;
    private final GroupStore groups;
    final MessengerStore messenger;
    private final LuckPerms luckPerms;
    private final RequestGuard guard;
    private final ChatService<Component> chat;
    private final PaperPlaceholders placeholders;
    final PrivateMessageService privateMessages;
    final PaperMessenger messengerActions;
    final PaperVoice voice;
    final GroupActions groupActions;
    final ReportActions reports;
    final PaperReportsMenu reportsMenu;
    private final PaperTransport transport;
    private PaperLiveVoice liveVoice;
    private final Map<UUID, Long> sessions = new HashMap<>();
    private final Map<UUID, ModerationRepository.ActiveMute> mutes = new HashMap<>();
    private final Map<UUID, String> nicknames = new HashMap<>();
    private final Set<UUID> globalDefaults = new HashSet<>();
    private long nextSession;
    private volatile boolean closed;
    private final ThreadPoolExecutor files = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(256), task -> new Thread(task, "dmmessenger-paper-files"));

    PaperRuntime(JavaPlugin plugin) {
        this.plugin = plugin;
        placeholders = PaperPlaceholders.create(plugin);
        directory = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        luckPerms = LuckPermsProvider.get();
        loader = new ConfigLoader(directory);
        ConfigSnapshot snapshot = CompletableFuture.supplyAsync(loader::load).join();
        configuration = new AtomicReference<>(snapshot);
        guard = new RequestGuard(snapshot.security());
        database = new SqliteStore(directory.resolve(snapshot.database().file()),
                snapshot.database(),
                path -> org.sqlite.JDBC.createConnection("jdbc:sqlite:" + path, new java.util.Properties()));
        try {
            database.initialize().join();
            groups = new GroupStore(database);
            groups.configurePasswords(snapshot.security().passwords());
            messenger = new MessengerStore(database);
            mutes.putAll(database.loadActiveMutes().join());
            nicknames.putAll(database.loadCustomNicknames().join());
            privateMessages = new PrivateMessageService(this::config, messenger, database, guard, new PrivatePlatform());
            privateMessages.loadSettings(messenger.loadPmSettings().join());
            chat = new ChatService<>(this::config, new Platform(), this::activeMute, globalDefaults::contains, groups);
            chat.setRequestGuard(guard);
            messengerActions = new PaperMessenger(this);
            chat.setChannelListener(messengerActions::channelMessage);
            voice = new PaperVoice(this);
            groupActions = new GroupActions(this);
            reports = new ReportActions(this);
            reportsMenu = new PaperReportsMenu(this, reports, new PaperReportsInventory(plugin));
            transport = new PaperTransport(plugin, this::ready, this::message,
                    player -> guard.allow(player.getUniqueId(), RequestGuard.Action.HELLO),
                    (player, bytes) -> bytes <= config().security().limits().maxVoiceBytes()
                            && guard.allow(player.getUniqueId(), RequestGuard.Action.UPLOAD_BYTES, bytes),
                    new PacketIngressGuard(guard, () -> config().security()), () -> config().security());
            transport.configureCallSupport(() -> liveVoice != null && liveVoice.callsAvailable());
        } catch (Throwable error) {
            files.shutdownNow();
            try { database.close(); } catch (Throwable close) { error.addSuppressed(close); }
            throw error;
        }
    }

    public ConfigSnapshot config() { return configuration.get(); }
    void startLiveVoice() { liveVoice = new PaperLiveVoice(this); }
    String databaseDescription() { return database.engineDescription() + "; schema " + database.schemaVersion(); }
    public GroupStore groups() { return groups; }
    public ModerationRepository moderation() { return database; }
    public RequestGuard guard() { return guard; }
    public ChatService<Component> chat() { return chat; }
    Set<String> readableTypes(Player player) {
        return dmmessenger.chat.ChannelAccess.readableTypes(config(), snapshot(player),
                player != null && hasClient(player.getUniqueId()), node -> allowed(player, node));
    }
    public boolean active() { return !closed; }
    public boolean globalDefault(UUID id) { return globalDefaults.contains(id); }
    public void globalDefault(UUID id, boolean enabled) {
        if (enabled) globalDefaults.add(id); else globalDefaults.remove(id);
    }

    public boolean current(Player player) {
        return !closed && player != null && player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    public void execute(Runnable action) {
        if (closed) return;
        if (Bukkit.isPrimaryThread()) action.run();
        else if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (!closed) action.run(); });
    }

    public boolean allowed(Player player, String node) {
        if (node == null || node.isBlank()) return true;
        var result = luckPerms.getPlayerAdapter(Player.class).getPermissionData(player).checkPermission(node);
        return PermissionPolicy.allowed(node, result == Tristate.UNDEFINED ? null : result == Tristate.TRUE,
                config().permissionDefaults());
    }

    boolean allowed(CommandSender source, String node) {
        return source instanceof Player player ? allowed(player, node)
                : source instanceof org.bukkit.command.ConsoleCommandSender
                    || source instanceof org.bukkit.command.RemoteConsoleCommandSender;
    }

    String prefix(Player player) {
        if (player == null) return "";
        String value = luckPerms.getPlayerAdapter(Player.class).getMetaData(player).getPrefix();
        return value == null ? "" : value;
    }

    private String suffix(Player player) {
        String value = luckPerms.getPlayerAdapter(Player.class).getMetaData(player).getSuffix();
        return value == null ? "" : value;
    }

    PlayerSnapshot snapshot(Player player) {
        if (!current(player)) return null;
        var location = player.getLocation();
        return new PlayerSnapshot(player.getUniqueId(), player.getName(), player.getWorld().getKey().asString(),
                location.getX(), location.getZ(), sessions.getOrDefault(player.getUniqueId(), 0L).intValue());
    }

    public void join(Player player) {
        sessions.put(player.getUniqueId(), ++nextSession);
        messenger.rememberPlayer(player.getUniqueId(), player.getName()).exceptionally(error -> {
            logFailure("Cannot remember connected player", error); return null;
        });
        if (config().messenger().noticeOnJoin()) messenger.countTotalUnread(player.getUniqueId())
                .whenComplete((count, error) -> execute(() -> {
                    if (current(player) && error == null && count != null && count > 0)
                        notice(player, "[DM] Непрочитанных сообщений: " + count + ". /messenger");
                }));
    }

    public void quit(Player player) { reportsMenu.quit(player); sessions.remove(player.getUniqueId()); globalDefaults.remove(player.getUniqueId()); }

    @Override public void openReports(Player player, boolean ownOnly) { reportsMenu.open(player, ownOnly); }

    @Override public CompletableFuture<MessengerRepository.KnownPlayer> reportTarget(String exactName) {
        for (Player online : Bukkit.getOnlinePlayers()) if (current(online) && online.getName().equalsIgnoreCase(exactName))
            return CompletableFuture.completedFuture(new MessengerRepository.KnownPlayer(online.getUniqueId(), online.getName()));
        return messenger.findKnownPlayer(exactName);
    }
    public boolean hasClient(UUID id) {
        Player player = Bukkit.getPlayer(id);
        return current(player) && transport.hasClient(player);
    }

    boolean callCapability(UUID id) {
        Player player = Bukkit.getPlayer(id);
        return current(player) && transport.hasCapability(player, V5Protocol.CAP_CALLS);
    }

    <T> CompletableFuture<T> fileTask(Supplier<T> operation) {
        try { return CompletableFuture.supplyAsync(operation, files); }
        catch (java.util.concurrent.RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }

    @Override public void groupChanged(long groupId, GroupRepository.GroupDetails details) {
        if (liveVoice != null) liveVoice.groupChanged(groupId, details);
    }
    boolean voiceGroupCommand(Player player, String[] args) { return liveVoice != null && liveVoice.groupCommand(player, args); }

    void toggleIgnore(Player player, String target) {
        privateMessages.toggleIgnore(player.getUniqueId(), target);
    }

    private void ready(Player player) {
        if (!current(player)) return;
        syncTabs(player.getUniqueId());
        if (liveVoice != null) liveVoice.callReady(player);
        plugin.getLogger().info("DM Paper client ready: " + player.getName());
    }

    private void message(Player player, V5Protocol.Message<?> message) {
        if (!current(player) || !hasClient(player.getUniqueId())) return;
        switch (message.value()) {
            case Messages.GroupAction action -> groupActions.handle(player, action);
            case Messages.MessengerAction action -> messengerActions.handle(player, action);
            case Messages.TabChatSend action -> chat.handleTabChat(player.getUniqueId(), action.tabId(), action.message());
            case Messages.VoiceSend action -> voice.upload(player, action);
            case Messages.VoiceRequest action -> voice.download(player, action.voiceId());
            case CallMessages.CallAction action -> {
                if (liveVoice != null && callCapability(player.getUniqueId())) liveVoice.callAction(player, action);
            }
            default -> { }
        }
    }

    public void send(UUID id, Object model) {
        Player player = Bukkit.getPlayer(id);
        if (current(player)) transport.send(player, model);
    }

    void deliver(Player player, String tab, Component text) {
        if (!current(player)) return;
        if (!transport.sendTabMessage(player, tab, text)) player.sendMessage(text);
    }

    public void notice(Player player, String text) { if (current(player)) player.sendMessage(PaperText.notice(text)); }
    void notice(CommandSender source, String text) {
        if (!(source instanceof Player player) || current(player)) source.sendMessage(PaperText.notice(text));
    }

    public void syncTabs(UUID id) {
        syncVoiceAvailability(id);
        Player player = Bukkit.getPlayer(id);
        if (!hasClient(id)) return;
        transport.sendHudPolicy(player, config().messenger().locatorHeads());
        List<Messages.TabEntry> tabs = new ArrayList<>();
        for (var tab : config().tabs()) if (allowed(player, tab.permission()))
            tabs.add(new Messages.TabEntry(tab.id(), tab.displayName(), tab.defaultChannel(), tab.unreadCounter(), 0x55FFFF));
        groups.listPlayerGroups(id).whenComplete((list, error) -> execute(() -> {
            if (!current(player) || !hasClient(id) || error != null) return;
            for (var group : list) tabs.add(new Messages.TabEntry("group:" + group.id(), group.name(),
                    "group:" + group.id(), true, group.chatColor()));
            send(id, new Messages.TabsSync(tabs));
        }));
    }

    public void groupChat(Player player, long id, String body) { chat.handleTabChat(player.getUniqueId(), "group:" + id, body); }
    public void notifyReports(String text) { chat.notifyAdminSystem(text); }

    ModerationRepository.ActiveMute activeMute(UUID id) {
        var mute = mutes.get(id);
        if (mute != null && mute.isExpired(System.currentTimeMillis())) { mutes.remove(id, mute); return null; }
        return mute;
    }

    boolean muted(Player player) {
        var mute = activeMute(player.getUniqueId());
        if (mute == null || allowed(player, "dmmessenger.mute.bypass")) return false;
        muteNotice(player, mute);
        return true;
    }

    private void muteNotice(Player player, ModerationRepository.ActiveMute mute) {
        notice(player, "§c[DM] Вы заглушены (" + (mute.expiresAt() == null ? "навсегда"
                : MuteDurationParser.formatDuration(Math.max(0, mute.expiresAt() - System.currentTimeMillis())))
                + ")." + (mute.reason() == null ? "" : " Причина: " + mute.reason()));
    }

    Component format(Player player, String id, String template, String body, GroupRepository.GroupDetails group, Component display) {
        String real = player == null ? "Console" : player.getName();
        String displayName = player == null ? real : FormattingPermissions.nickname(nicknames.get(player.getUniqueId()),
                real, node -> allowed(player, node), config().customNicknamePrefix());
        var context = new ChatTemplate.Context(displayName, real,
                player == null ? "" : player.getUniqueId().toString(), prefix(player), player == null ? "" : suffix(player),
                player == null ? "" : player.getWorld().getKey().asString(), id, "", body, true, true, true, true);
        Component channel = group == null ? null : PaperText.render(TextFormatter.parseDecoratedName(group.name()))
                .colorIfAbsent(TextColor.color(group.chatColor()));
        return PaperText.format(placeholders.expand(player, template), context, channel, display);
    }

    CompletableFuture<MessengerRepository.KnownPlayer> identity(UUID id) {
        Player online = Bukkit.getPlayer(id);
        return current(online) ? CompletableFuture.completedFuture(new MessengerRepository.KnownPlayer(id, online.getName()))
                : messenger.findKnownPlayer(id);
    }

    <T> CompletableFuture<T> file(Supplier<T> operation) {
        synchronized (files) {
            if (closed || files.getQueue().size() >= config().security().fileQueueCapacity())
                return CompletableFuture.failedFuture(new java.util.concurrent.RejectedExecutionException("File queue is full"));
            try { return CompletableFuture.supplyAsync(operation, files); }
            catch (java.util.concurrent.RejectedExecutionException error) { return CompletableFuture.failedFuture(error); }
        }
    }

    void reload(CommandSender source, String language) {
        if (!allowed(source, "dmmessenger.reload")) { notice(source, config().message("command.no_permission")); return; }
        file(() -> language == null ? loader.load() : loader.changeCommentLanguage(language)).whenComplete((next, error) -> execute(() -> {
            if (!allowed(source, "dmmessenger.reload")) return;
            if (error != null) { logFailure("Configuration rejected", error); notice(source, config().message("command.reload.failed")); }
            else if (!next.database().equals(config().database())) notice(source, config().message("command.reload.restart"));
            else {
                configuration.set(next); guard.configure(next.security()); groups.configurePasswords(next.security().passwords());
                for (Player player : Bukkit.getOnlinePlayers()) syncTabs(player.getUniqueId());
                notice(source, next.message("command.reload.ok"));
            }
        }));
    }

    private void syncVoiceAvailability(UUID id) {
        var voice = config().messenger();
        boolean enabled = voice.enabled() && voice.voiceEnabled();
        send(id, new Messages.VoiceAvailability(enabled && voice.localChatVoice(), enabled && voice.globalChatVoice(),
                enabled && voice.adminChatVoice(), enabled && voice.groupsChatsVoice()));
    }

    void setChatVoice(CommandSender source, boolean moderation, boolean enabled) {
        String permission = moderation ? "dmmessenger.voicemessages.admin.toggle" : "dmmessenger.voicemessages.general.toggle";
        if (!allowed(source, permission)) { notice(source, config().message("command.no_permission")); return; }
        file(() -> { loader.setChatVoice(moderation, enabled); return true; }).whenComplete((saved, error) -> execute(() -> {
            if (error != null) {
                logFailure("Cannot save voice chat settings", error);
                notice(source, config().message("command.reload.failed"));
                return;
            }
            configuration.updateAndGet(current -> current.withChatVoice(moderation, enabled));
            for (Player player : Bukkit.getOnlinePlayers()) syncVoiceAvailability(player.getUniqueId());
            notice(source, "[DM] /" + (moderation ? "adminvoicemes" : "genvoicemes") + ": " + (enabled ? "on" : "off"));
        }));
    }

    void status(CommandSender source) {
        long clients = Bukkit.getOnlinePlayers().stream().filter(p -> hasClient(p.getUniqueId())).count();
        notice(source, config().message("command.status")
                .replace("{database}", database.engineDescription()).replace("{schema}", database.schemaVersion())
                .replace("{sqlite}", database.engineVersion())
                .replace("{channels}", String.valueOf(config().channels().size())).replace("{clients}", String.valueOf(clients)));
        if (liveVoice != null) notice(source, "DM live voice: " + liveVoice.status());
    }

    void nickname(Player player, String raw) {
        if (!allowed(player, "dmmessenger.customnickname")) { notice(player, config().message("command.no_permission")); return; }
        if (!InputRules.text(raw, InputRules.MAX_TEXT, false)) return;
        String value = raw.equalsIgnoreCase("reset") || raw.equalsIgnoreCase("off") ? null : raw;
        String missing = FormattingPermissions.missing(value, FormattingPermissions.Scope.NICKNAME,
                node -> allowed(player, node));
        if (missing != null) {
            notice(player, config().message("format.no_permission").replace("{permission}", missing));
            return;
        }
        String plain = value == null ? "" : TextFormatter.parseDecoratedName(value).plainText();
        if (value != null && (plain.isBlank() || plain.codePointCount(0, plain.length()) > 32)) {
            notice(player, "[DM] От 1 до 32 видимых символов в нике."); return;
        }
        database.setCustomNickname(player.getUniqueId(), player.getName(), value).whenComplete((ignored, error) -> execute(() -> {
            if (!current(player)) return;
            if (error != null) notice(player, "[DM] Не удалось сохранить имя.");
            else { if (value == null) nicknames.remove(player.getUniqueId()); else nicknames.put(player.getUniqueId(), value); notice(player, "[DM] Имя обновлено."); }
        }));
    }

    void moderation(CommandSender source, String targetName, String args, boolean remove) {
        String permission = remove ? "dmmessenger.unmute" : "dmmessenger.mute";
        if (!allowed(source, permission)) { notice(source, config().message("command.no_permission")); return; }
        if (!InputRules.text(targetName, InputRules.MAX_TARGET, false) || !InputRules.text(args, InputRules.MAX_TEXT, true)) return;
        if (source instanceof Player player && !guard.allow(player.getUniqueId(), RequestGuard.Action.GROUP_WRITE)) return;
        Player online = Bukkit.getPlayerExact(targetName);
        var cached = online != null ? online : Bukkit.getOfflinePlayerIfCached(targetName);
        if (cached == null) { notice(source, "[DM] Игрок не найден."); return; }
        UUID target = cached.getUniqueId();
        String exact = cached.getName() == null ? targetName : cached.getName();
        UUID actor = source instanceof Player player ? player.getUniqueId() : null;
        if (remove) {
            // Keep the mute enforced until the database confirms its removal.
            database.revokeMutes(target, actor).whenComplete((count, error) -> execute(() -> {
                if (error != null) { notice(source, "[DM] Не удалось снять мут."); return; }
                mutes.remove(target); notice(source, "[DM] Мут снят с " + exact + ".");
                if (current(online)) notice(online, "[DM] Ваш мут снят.");
                plugin.getLogger().info("[Moderation] " + source.getName() + " unmuted " + exact);
            }));
        } else {
            var parsed = MuteDurationParser.parseArgs(args);
            long now = System.currentTimeMillis();
            var pending = new ModerationRepository.ActiveMute(target, exact, source.getName(), parsed.reason(), now,
                    parsed.durationMillis() == null ? null : now + parsed.durationMillis());
            var previous = mutes.put(target, pending);
            database.createMute(target, exact, actor, source.getName(), parsed.reason(), parsed.durationMillis())
                    .whenComplete((saved, error) -> execute(() -> {
                        if (error != null) {
                            if (mutes.get(target) == pending) { if (previous == null) mutes.remove(target); else mutes.put(target, previous); }
                            notice(source, "[DM] Не удалось сохранить мут.");
                        } else {
                            if (mutes.get(target) == pending) mutes.put(target, saved);
                            notice(source, "[DM] Игрок " + exact + " заглушён.");
                            if (current(online)) muteNotice(online, saved);
                            plugin.getLogger().info("[Moderation] " + source.getName() + " muted " + exact);
                        }
                    }));
        }
    }

    void logFailure(String description, Throwable error) { plugin.getLogger().log(java.util.logging.Level.WARNING, description, error); }

    @Override public void close() {
        if (closed) return;
        if (liveVoice != null) { liveVoice.close(); liveVoice = null; }
        reportsMenu.close();
        closed = true;
        transport.close();
        files.shutdown();
        try { if (!files.awaitTermination(5, TimeUnit.SECONDS)) files.shutdownNow(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); files.shutdownNow(); }
        groups.close(); database.close(); sessions.clear();
    }

    private final class Platform implements ChatPlatform<Component> {
        public PlayerSnapshot player(UUID id) { return snapshot(Bukkit.getPlayer(id)); }
        public List<PlayerSnapshot> players() { return Bukkit.getOnlinePlayers().stream().map(PaperRuntime.this::snapshot).toList(); }
        public boolean allowed(UUID id, String permission) { Player player = Bukkit.getPlayer(id); return current(player) && PaperRuntime.this.allowed(player, permission); }
        public boolean hasModClient(UUID id) { return hasClient(id); }
        public void execute(Runnable action) { PaperRuntime.this.execute(action); }
        public Component format(PlayerSnapshot sender, String id, String template, String body, GroupRepository.GroupDetails group) {
            return PaperRuntime.this.format(sender == null ? null : Bukkit.getPlayer(sender.uuid()), id, template, body, group, null);
        }
        public Component literal(String text) { return PaperText.notice(text); }
        public Component systemMessage(String text) { return PaperText.reportNotification(text); }
        public void deliver(UUID id, String tab, Component text) { PaperRuntime.this.deliver(Bukkit.getPlayer(id), tab, text); }
        public void notice(UUID id, String text) { PaperRuntime.this.notice(Bukkit.getPlayer(id), text); }
        public void throttled(UUID id) { notice(id, "[DM] Слишком много запросов. Повторите позже."); }
        public void muted(UUID id, ModerationRepository.ActiveMute mute) { muteNotice(Bukkit.getPlayer(id), mute); }
        public void log(String channel, String sender, String body) { plugin.getLogger().info("[" + channel + "] " + sender + ": " + body); }
    }

    private final class PrivatePlatform implements PrivateMessagePlatform {
        public Session player(UUID id) {
            Player player = Bukkit.getPlayer(id);
            return current(player) ? new Session(id, player.getName(), sessions.getOrDefault(id, 0L)) : null;
        }
        public Session onlinePlayer(String name) { Player player = Bukkit.getPlayerExact(name); return player == null ? null : player(player.getUniqueId()); }
        public MessengerRepository.KnownPlayer cachedPlayer(String name) {
            var player = Bukkit.getOfflinePlayerIfCached(name);
            return player == null ? null : new MessengerRepository.KnownPlayer(player.getUniqueId(), player.getName());
        }
        public boolean active() { return !closed; }
        public boolean allowed(UUID id, String node) { Player player = Bukkit.getPlayer(id); return current(player) && PaperRuntime.this.allowed(player, node); }
        public ModerationRepository.ActiveMute activeMute(UUID id) { return PaperRuntime.this.activeMute(id); }
        public void execute(Runnable action) { PaperRuntime.this.execute(action); }
        public void ignoreChanged(UUID id, UUID target) {
            if (liveVoice != null) liveVoice.ignoreChanged(id, target);
        }
        public void notice(UUID id, Notice notice, String target, Throwable error) {
            String text = switch (notice) {
                case NO_PERMISSION -> config().message("command.no_permission");
                case FORMAT_NO_PERMISSION -> config().message("format.no_permission").replace("{permission}", target);
                case TARGET_DISABLED -> config().message("private.disabled");
                case IGNORED -> config().message("private.ignored").replace("{player}", target);
                case PLAYER_NOT_FOUND -> "[DM] Игрок не найден: " + target;
                case PLAYER_OFFLINE -> "[DM] Игрок не в сети: " + target;
                case SELF_MESSAGE, SELF_IGNORE -> "[DM] Нельзя выбрать самого себя.";
                case NO_REPLY -> "[DM] Некому ответить.";
                case THROTTLED -> "[DM] Слишком много запросов. Повторите позже.";
                case REPEATED_TEXT -> config().message("chat.repeat");
                case TOGGLE_ENABLED -> "[DM] Личные сообщения включены.";
                case TOGGLE_DISABLED -> "[DM] Личные сообщения выключены.";
                case IGNORE_ADDED -> "[DM] Игрок добавлен в игнор: " + target;
                case IGNORE_REMOVED -> "[DM] Игрок удалён из игнора: " + target;
                case CHANNEL_DISABLED -> "[DM] Личные сообщения отключены.";
                default -> "[DM] Не удалось выполнить действие.";
            };
            PaperRuntime.this.notice(Bukkit.getPlayer(id), text);
            if (error != null) logFailure("Private message operation failed", error);
        }
        public void muted(UUID id, ModerationRepository.ActiveMute mute) { muteNotice(Bukkit.getPlayer(id), mute); }
        public void delivered(Session sender, Session receiver, MessengerRepository.SavedMessage message, boolean fromGui) {
            Player from = Bukkit.getPlayer(sender.uuid());
            Player to = receiver == null ? null : Bukkit.getPlayer(receiver.uuid());
            Component outgoing = PaperText.privateLine(true, message.receiverName(), message.body());
            if (!current(to)) outgoing = outgoing.append(Component.text(" (офлайн)", TextColor.color(0x9AA0B0)));
            deliver(from, "general", outgoing);
            if (current(to)) deliver(to, "general", PaperText.privateLine(false, message.senderName(), message.body()));
            messengerActions.privateEvent(from, message.receiverUuid(), message.receiverName(), message, true);
            if (current(to)) messengerActions.privateEvent(to, sender.uuid(), sender.name(), message, false);
            messengerActions.dialogs(from, "");
        }
    }
}
