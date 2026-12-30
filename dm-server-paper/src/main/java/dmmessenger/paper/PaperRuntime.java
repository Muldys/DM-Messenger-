package dmmessenger.paper;

import dmmessenger.chat.ChatPlatform;
import dmmessenger.chat.ChatService;
import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.config.ConfigLoader;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.database.SqliteStore;
import dmmessenger.creators.CreatorProfile;
import dmmessenger.creators.CreatorService;
import dmmessenger.creators.SqlCreatorStore;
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
import dmmessenger.protocol.CreatorProfileWire;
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
public final class PaperRuntime implements AutoCloseable, GroupActions.Context, ReportActions.Context, PaperCreators.Context {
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
    final PaperCreators creatorCommands;
    private final CreatorService creatorService;
    private final PaperTransport transport;
    private final dmmessenger.security.ConnectionAuthentication<Player> authentication;
    private java.util.function.BiConsumer<Player, Messages.TabChatSend> nativeChat;
    private PaperLiveVoice liveVoice;
    private final Map<Player, Long> chatSessions = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
    private final Map<UUID, ModerationRepository.ActiveMute> mutes = new HashMap<>();
    private final Map<UUID, String> nicknames = new HashMap<>();
    private final PaperPlayerList playerList = new PaperPlayerList();
    private final Set<UUID> globalDefaults = new HashSet<>();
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
        authentication = new dmmessenger.security.ConnectionAuthentication<>(() -> config().security().authentication(),
                (player, permission) -> player.isPermissionSet(permission) && player.hasPermission(permission));
        guard = new RequestGuard(snapshot.security());
        database = new SqliteStore(directory.resolve(snapshot.database().file()),
                snapshot.database(),
                path -> org.sqlite.JDBC.createConnection("jdbc:sqlite:" + path, new java.util.Properties()));
        try {
            database.initialize().join();
            creatorService = new CreatorService(new SqlCreatorStore(database));
            creatorService.load().join();
            creatorCommands = new PaperCreators(this);
            plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CreatorProfileWire.CHANNEL);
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
                    (player, bytes) -> current(player) && bytes <= config().security().limits().maxVoiceBytes()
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
    @Override public CreatorService creatorService() { return creatorService; }
    @Override public java.util.Collection<? extends Player> players() { return Bukkit.getOnlinePlayers(); }
    @Override public void notifyAdmin(Player admin, Component message) { if (current(admin)) admin.sendMessage(message); }
    @Override public void failure(String description, Throwable error) { logFailure(description, error); }
    Set<String> readableTypes(Player player) {
        return dmmessenger.chat.ChannelAccess.readableTypes(config(), snapshot(player),
                player != null && hasClient(player.getUniqueId()), node -> allowed(player, node));
    }
    public boolean active() { return !closed; }
    public boolean globalDefault(UUID id) { return globalDefaults.contains(id); }
    public void globalDefault(UUID id, boolean enabled) {
        if (enabled) globalDefaults.add(id); else globalDefaults.remove(id);
    }

    public boolean connected(Player player) {
        return !closed && player != null && player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    public boolean current(Player player) {
        if (!connected(player)) return false;
        boolean allowed = authentication.allowed(player);
        chatSessions.put(player, allowed ? authentication.revision(player) : 0L);
        return allowed;
    }

    public long session(Player player) { return current(player) ? authentication.revision(player) : 0L; }
    public boolean current(Player player, long expected) { return expected > 0 && session(player) == expected; }

    // Paper can begin chat processing off-thread; never query Bukkit permissions there.
    long chatSession(Player player) {
        return Bukkit.isPrimaryThread() ? session(player) : chatSessions.getOrDefault(player, 0L);
    }

    void nativeChat(java.util.function.BiConsumer<Player, Messages.TabChatSend> submit) {
        nativeChat = java.util.Objects.requireNonNull(submit);
    }

    void nativeChat(Player player, Messages.TabChatSend message) {
        if (connected(player) && nativeChat != null) nativeChat.accept(player, message);
    }

    void authenticationNotice(Player player) {
        if (connected(player)) player.sendMessage(PaperText.notice("[DM] Сначала пройдите авторизацию на сервере."));
    }

    void authenticationCommand(CommandSender source, String[] args) {
        if (source instanceof Player || !(source instanceof org.bukkit.command.ConsoleCommandSender
                || source instanceof org.bukkit.command.RemoteConsoleCommandSender)) {
            source.sendMessage(PaperText.notice("[DM] Управление авторизацией доступно только консоли сервера."));
            return;
        }
        if (args.length != 3 || !(args[1].equals("allow") || args[1].equals("block"))) {
            notice(source, "/dmmessenger auth allow|block <игрок>");
            return;
        }
        Player player = Bukkit.getPlayerExact(args[2]);
        if (!connected(player)) { notice(source, "[DM] Игрок не в сети."); return; }
        // Auto-login can confirm the connection before our PlayerJoinEvent handler runs.
        if (config().security().authentication().mode() == dmmessenger.config.AuthenticationOptions.Mode.SESSION)
            authentication.join(player);
        if (!authentication.setSession(player, args[1].equals("allow"))) {
            notice(source, "[DM] Для этой команды нужен authentication.mode: session в security.yml.");
            return;
        }
        authenticationTick();
        notice(source, "[DM] Доступ " + player.getName() + ": " + args[1] + " (текущая сессия).");
    }

    void authenticationTick() {
        if (closed) return;
        for (var change : authentication.changes()) {
            Player player = change.player();
            if (!connected(player)) continue;
            chatSessions.put(player, change.allowed() ? authentication.revision(player) : 0L);
            if (change.allowed()) {
                if (transport.hasClient(player)) ready(player);
                unreadNotice(player);
                creatorCommands.notifyPending(player);
                creatorChanged(creatorService.profile(player.getUniqueId()));
            } else {
                reportsMenu.revoke(player);
                globalDefaults.remove(player.getUniqueId());
                // Clear server-provided tabs/availability without releasing any private data.
                if (transport.hasClient(player)) {
                    transport.send(player, new Messages.TabsSync(List.of()));
                    transport.send(player, new Messages.MessengerDialogs(List.of(), List.of()));
                    transport.send(player, new Messages.VoiceAvailability(false, false, false, false));
                }
                sendCreatorPacket(player, CreatorProfileWire.Profile.clearAll(), false);
                broadcastCreatorPacket(clearCreator(player));
            }
            refreshPlayerList(player);
        }
    }

    void refreshPlayerList() {
        if (!closed) for (Player player : Bukkit.getOnlinePlayers()) refreshPlayerList(player);
    }

    private void refreshPlayerList(Player player) {
        if (!connected(player)) return;
        if (!current(player)) { playerList.update(player, null); return; }
        String real = player.getName();
        String nickname = FormattingPermissions.nickname(nicknames.get(player.getUniqueId()), real,
                node -> allowed(player, node), config().customNicknamePrefix());
        playerList.update(player, PaperPlayerList.name(real, nickname, prefix(player), suffix(player), creatorProfile(player)));
    }

    public void execute(Runnable action) {
        if (closed) return;
        if (Bukkit.isPrimaryThread()) action.run();
        else if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (!closed) action.run(); });
    }

    public boolean allowed(Player player, String node) {
        if (!current(player)) return false;
        if (node == null || node.isBlank()) return true;
        var result = luckPerms.getPlayerAdapter(Player.class).getPermissionData(player).checkPermission(node);
        return PermissionPolicy.allowed(node, result == Tristate.UNDEFINED ? null : result == Tristate.TRUE,
                config().permissionDefaults());
    }

    public boolean allowed(CommandSender source, String node) {
        return source instanceof Player player ? allowed(player, node)
                : source instanceof org.bukkit.command.ConsoleCommandSender
                    || source instanceof org.bukkit.command.RemoteConsoleCommandSender;
    }

    String prefix(Player player) {
        if (player == null) return "";
        String value = luckPerms.getPlayerAdapter(Player.class).getMetaData(player).getPrefix();
        CreatorProfile profile = creatorService.profile(player.getUniqueId());
        return FormattingPermissions.prefix(profile == null ? null : profile.customPrefix(), value,
                node -> allowed(player, node));
    }

    private String suffix(Player player) {
        String value = luckPerms.getPlayerAdapter(Player.class).getMetaData(player).getSuffix();
        return value == null ? "" : value;
    }

    PlayerSnapshot snapshot(Player player) {
        if (!current(player)) return null;
        var location = player.getLocation();
        return new PlayerSnapshot(player.getUniqueId(), player.getName(), player.getWorld().getKey().asString(),
                location.getX(), location.getZ(), (int) authentication.revision(player));
    }

    public void join(Player player) {
        authentication.join(player);
        current(player);
        refreshPlayerList(player);
        messenger.rememberPlayer(player.getUniqueId(), player.getName()).exceptionally(error -> {
            logFailure("Cannot remember connected player", error); return null;
        });
    }

    private void unreadNotice(Player player) {
        long session = session(player);
        if (config().messenger().noticeOnJoin()) messenger.countTotalUnread(player.getUniqueId())
                .whenComplete((count, error) -> execute(() -> {
                    if (current(player, session) && error == null && count != null && count > 0)
                        notice(player, "[DM] Непрочитанных сообщений: " + count + ". /messenger");
                }));
    }

    public void quit(Player player) {
        playerList.quit(player);
        reportsMenu.quit(player); authentication.quit(player); chatSessions.remove(player); globalDefaults.remove(player.getUniqueId());
        broadcastCreatorPacket(clearCreator(player));
    }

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
        if (!current(player)) { authenticationNotice(player); return; }
        syncTabs(player.getUniqueId());
        syncCreatorProfiles(player);
        if (liveVoice != null) liveVoice.callReady(player);
        plugin.getLogger().info("DM Paper client ready: " + player.getName());
    }

    private void message(Player player, V5Protocol.Message<?> message) {
        if (!connected(player) || !transport.hasClient(player)) return;
        // Password-in-chat must reach the authentication plugin even before DM access is granted.
        if (message.value() instanceof Messages.TabChatSend action) {
            nativeChat(player, action);
            return;
        }
        if (!current(player)) return;
        Object value = message.value();
        if (value instanceof Messages.GroupAction action) groupActions.handle(player, action);
        else if (value instanceof Messages.MessengerAction action) messengerActions.handle(player, action);
        else if (value instanceof Messages.VoiceSend action) voice.upload(player, action);
        else if (value instanceof Messages.VoiceRequest action) voice.download(player, action.voiceId());
        else if (value instanceof CallMessages.CallAction action) {
                if (liveVoice != null && callCapability(player.getUniqueId())) liveVoice.callAction(player, action);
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
    public void notice(CommandSender source, String text) {
        if (!(source instanceof Player player) || current(player)) source.sendMessage(PaperText.notice(text));
    }

    public void syncTabs(UUID id) {
        syncVoiceAvailability(id);
        Player player = Bukkit.getPlayer(id);
        if (!hasClient(id)) return;
        long session = session(player);
        transport.sendHudPolicy(player, config().messenger().locatorHeads());
        List<Messages.TabEntry> tabs = new ArrayList<>();
        for (var tab : config().tabs()) if (allowed(player, tab.permission()))
            tabs.add(new Messages.TabEntry(tab.id(), tab.displayName(), tab.defaultChannel(), tab.unreadCounter(), 0x55FFFF));
        groups.listPlayerGroups(id).whenComplete((list, error) -> execute(() -> {
            if (!current(player, session) || !hasClient(id) || error != null) return;
            for (var group : list) tabs.add(new Messages.TabEntry("group:" + group.id(), group.name(),
                    "group:" + group.id(), true, group.chatColor()));
            send(id, new Messages.TabsSync(tabs));
        }));
    }

    public void groupChat(Player player, long id, String body) { nativeChat(player, new Messages.TabChatSend("group:" + id, body)); }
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
        return PaperText.format(placeholders.expand(player, template), context, channel, display, creatorProfile(player));
    }

    private CreatorProfile creatorProfile(Player player) {
        if (!current(player)) return null;
        CreatorProfile profile = creatorService.profile(player.getUniqueId());
        if (profile == null) return null;
        return new CreatorProfile(profile.playerUuid(), player.getName(), profile.customPrefix(), profile.youtubeUrl(), profile.twitchUrl(),
                profile.youtubeLive() && allowed(player, "dmmessenger.youtube.live"),
                profile.twitchLive() && allowed(player, "dmmessenger.twitch.live"));
    }

    @Override public void creatorChanged(CreatorProfile profile) {
        if (profile == null) return;
        Player player = Bukkit.getPlayer(profile.playerUuid());
        refreshPlayerList(player);
        CreatorProfile visible = creatorProfile(player);
        broadcastCreatorPacket(visible == null
                ? new CreatorProfileWire.Profile(profile.playerUuid().toString(), profile.playerName(), "", "", false, false)
                : creatorPacket(visible));
    }

    void creatorChannelRegistered(Player player, String channel) {
        if (CreatorProfileWire.CHANNEL.equals(channel) && current(player)) syncCreatorProfiles(player);
    }

    private void syncCreatorProfiles(Player recipient) {
        if (!current(recipient)) return;
        sendCreatorPacket(recipient, CreatorProfileWire.Profile.clearAll(), true);
        for (Player player : Bukkit.getOnlinePlayers()) {
            CreatorProfile profile = creatorProfile(player);
            if (profile != null && profile.hasChannels()) sendCreatorPacket(recipient, creatorPacket(profile), true);
        }
    }

    private static CreatorProfileWire.Profile creatorPacket(CreatorProfile profile) {
        return new CreatorProfileWire.Profile(profile.playerUuid().toString(), profile.playerName(), profile.youtubeUrl(), profile.twitchUrl(),
                profile.youtubeLive(), profile.twitchLive());
    }

    private static CreatorProfileWire.Profile clearCreator(Player player) {
        return new CreatorProfileWire.Profile(player.getUniqueId().toString(), player.getName(), "", "", false, false);
    }

    private void broadcastCreatorPacket(CreatorProfileWire.Profile profile) {
        for (Player recipient : Bukkit.getOnlinePlayers()) sendCreatorPacket(recipient, profile, true);
    }

    private void sendCreatorPacket(Player recipient, CreatorProfileWire.Profile profile, boolean requireAuthorization) {
        if (!(requireAuthorization ? current(recipient) : connected(recipient))
                || !recipient.getListeningPluginChannels().contains(CreatorProfileWire.CHANNEL)) return;
        recipient.sendPluginMessage(plugin, CreatorProfileWire.CHANNEL, CreatorProfileWire.encode(profile));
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
                refreshPlayerList();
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
            else {
                if (value == null) nicknames.remove(player.getUniqueId()); else nicknames.put(player.getUniqueId(), value);
                refreshPlayerList(player);
                notice(player, "[DM] Имя обновлено.");
            }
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
        playerList.close();
        reportsMenu.close();
        closed = true;
        transport.close();
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, CreatorProfileWire.CHANNEL);
        files.shutdown();
        try { if (!files.awaitTermination(5, TimeUnit.SECONDS)) files.shutdownNow(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); files.shutdownNow(); }
        groups.close(); database.close(); authentication.clear(); chatSessions.clear();
    }

    private final class Platform implements ChatPlatform<Component> {
        public PlayerSnapshot player(UUID id) { return snapshot(Bukkit.getPlayer(id)); }
        public List<PlayerSnapshot> players() { return Bukkit.getOnlinePlayers().stream().map(PaperRuntime.this::snapshot).filter(java.util.Objects::nonNull).toList(); }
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
            return current(player) ? new Session(id, player.getName(), authentication.revision(player)) : null;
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
            Component outgoing = PaperText.privateLine(true, message.receiverName(), message.body(), creatorProfile(to));
            if (!current(to)) outgoing = outgoing.append(Component.text(" (офлайн)", TextColor.color(0x9AA0B0)));
            deliver(from, "general", outgoing);
            if (current(to)) deliver(to, "general", PaperText.privateLine(false, message.senderName(), message.body(), creatorProfile(from)));
            messengerActions.privateEvent(from, message.receiverUuid(), message.receiverName(), message, true);
            if (current(to)) messengerActions.privateEvent(to, sender.uuid(), sender.name(), message, false);
            messengerActions.dialogs(from, "");
        }
    }
}
