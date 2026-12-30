package dmmessenger.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dmmessenger.network.*;
import dmmessenger.platform.ServerPlatform;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Common Minecraft server lifecycle, commands and packet dispatch. Call on the server thread. */
public final class ServerController {
    private ServerRuntime runtime;
    private ServerPlatform platform;
    private CommandDispatcher<CommandSourceStack> pendingCommands;
    private VoiceUploadAssembler voiceUploads;
    private volatile java.util.Map<net.minecraft.server.network.ServerGamePacketListenerImpl, Long> packetAdmissions = java.util.Map.of();

    /** Read-only snapshot for legacy loader callbacks on Netty threads. */
    public long packetAdmission(ServerPlayer player) { return packetAdmissions.getOrDefault(player.connection, 0L); }

    /** Validate on the server thread before consuming a queued, decoded request. */
    public boolean packetStillAdmitted(ServerPlayer player, long revision) {
        return runtime != null && revision != 0L && runtime.accessRevision(player) == revision;
    }

    private void publishPacketAdmissions() {
        if (runtime == null) { packetAdmissions = java.util.Map.of(); return; }
        var admissions = new java.util.IdentityHashMap<net.minecraft.server.network.ServerGamePacketListenerImpl, Long>();
        for (var player : runtime.onlinePlayers()) admissions.put(player.connection, runtime.accessRevision(player));
        packetAdmissions = java.util.Collections.unmodifiableMap(admissions);
    }

    public ServerRuntime runtime() { return runtime; }

    public boolean start(MinecraftServer server, Path directory, ServerPlatform platform) {
        return start(platform, () -> ServerRuntime.start(server, directory, platform));
    }

    boolean start(ServerPlatform platform, java.util.function.Supplier<ServerRuntime> startup) {
        if (runtime != null) throw new IllegalStateException("DM Messenger is already running");
        this.platform = java.util.Objects.requireNonNull(platform, "platform");
        try {
            runtime = java.util.Objects.requireNonNull(startup.get(), "runtime");
            NativeChatBridge.activate(runtime);
            if (pendingCommands != null) {
                registerCommands(pendingCommands);
                pendingCommands = null;
            }
            return true;
        } catch (RuntimeException error) {
            if (runtime != null) {
                try { runtime.close(); } catch (RuntimeException close) { error.addSuppressed(close); }
            }
            NativeChatBridge.deactivate(runtime);
            runtime = null;
            this.platform = null;
            dmmessenger.DMMessenger.LOGGER.error(
                    "DM Messenger disabled: startup failed. Minecraft will keep running with its normal chat and commands. "
                            + "Check database.type and the selected database connection/configuration, then restart. "
                            + "No automatic database transfer or fallback was performed.", error);
            return false;
        }
    }

    public void stop() {
        if (voiceUploads != null) voiceUploads.close();
        voiceUploads = null;
        packetAdmissions = java.util.Map.of();
        try { if (runtime != null) runtime.close(); }
        finally { NativeChatBridge.deactivate(runtime); runtime = null; platform = null; pendingCommands = null; }
    }

    public void tick() {
        if (runtime == null) return;
        runtime.tick();
        publishPacketAdmissions();
        if (voiceUploads != null) voiceUploads.expire(System.nanoTime(), (key, revision) -> {
            var connection = (net.minecraft.server.network.ServerGamePacketListenerImpl) key;
            return connection.isAcceptingMessages() && runtime.accessRevision(connection.player) == revision;
        });
    }

    public boolean onChat(ServerPlayer sender, String message) {
        if (runtime == null) return true;
        if (runtime.authorized(sender)) runtime.chat().handleChatMessage(sender, message);
        return false;
    }

    public void join(ServerPlayer player) {
        if (runtime != null) runtime.onPlayerJoin(player);
        publishPacketAdmissions();
    }

    public void disconnect(ServerPlayer player) {
        if (voiceUploads != null) voiceUploads.discard(player.connection);
        if (runtime != null) runtime.disconnect(player);
        publishPacketAdmissions();
    }

    public void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        // The dispatcher exists before the database opens. Preserve vanilla
        // commands until the selected backend has started successfully.
        if (runtime == null) {
            pendingCommands = dispatcher;
            return;
        }
        dispatcher.getRoot().getChildren().removeIf(node -> {
            String name = node.getName();
            return "msg".equals(name) || "m".equals(name) || "tell".equals(name) || "w".equals(name)
                    || "mute".equals(name) || "unmute".equals(name)
                    || "report".equals(name) || "reports".equals(name) || "myreports".equals(name)
                    || "ignore".equals(name) || "ac".equals(name) || "groups".equals(name)
                    || "customnickname".equals(name) || "customprefix".equals(name)
                    || "youtube".equals(name) || "twitch".equals(name) || "murestart".equals(name)
                    || "chatmode".equals(name) || "ch".equals(name)
                    || "r".equals(name) || "msgt".equals(name) || "messenger".equals(name);
        });
        for (String alias : new String[]{"dmmessenger", "dmmes"}) {
            dispatcher.register(Commands.literal(alias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.reload"))
                    .then(Commands.literal("status").executes(context -> runtime.status(context.getSource())))
                    .then(Commands.literal("config-language")
                            .then(Commands.argument("language", StringArgumentType.word())
                                    .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(java.util.List.of("ru", "en", "auto"), builder))
                                    .executes(context -> runtime.setConfigLanguage(context.getSource(),
                                            StringArgumentType.getString(context, "language")))))
                    .then(Commands.literal("reload").executes(context -> runtime.reload(context.getSource())))
                    .then(Commands.literal("auth").requires(ServerRuntime::consoleSource)
                            .then(authenticationBranch("allow"))
                            .then(authenticationBranch("block"))));
        }
        for (boolean moderation : new boolean[]{false, true}) {
            dispatcher.register(Commands.literal(moderation ? "adminvoicemes" : "genvoicemes")
                    .requires(source -> runtime != null && runtime.permissions().allowed(source,
                            moderation ? "dmmessenger.voicemessages.admin.toggle" : "dmmessenger.voicemessages.general.toggle"))
                    .then(Commands.literal("on").executes(context -> runtime.setChatVoice(context.getSource(), moderation, true)))
                    .then(Commands.literal("off").executes(context -> runtime.setChatVoice(context.getSource(), moderation, false))));
        }
        dispatcher.register(Commands.literal("ac")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.admin.send"))
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.chat().handleAdminCommand(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(Commands.literal("report")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.report.create"))
                .executes(context -> runtime.createReport(context.getSource(), ""))
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.createReport(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(Commands.literal("reports")
                .requires(source -> runtime != null && (runtime.permissions().allowed(source, "dmmessenger.report.view.own")
                        || runtime.permissions().allowed(source, "dmmessenger.report.view.all")))
                .executes(context -> runtime.listReports(context.getSource())));
        dispatcher.register(Commands.literal("myreports")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.report.view.own"))
                .executes(context -> runtime.openMyReports(context.getSource())));
        dispatcher.register(Commands.literal("groups")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.groups.use"))
                .executes(context -> runtime.openGroupsGui(context.getSource())));

        for (String pmAlias : java.util.List.of("msg", "m", "tell", "w")) {
            dispatcher.register(Commands.literal(pmAlias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                    .then(Commands.argument("player", StringArgumentType.word())
                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
                            .then(Commands.argument("message", StringArgumentType.greedyString())
                                    .executes(context -> runtime.sendPrivateMessage(
                                            context.getSource(),
                                            StringArgumentType.getString(context, "player"),
                                            StringArgumentType.getString(context, "message"))))));
        }
        dispatcher.register(Commands.literal("r")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.replyPrivateMessage(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(Commands.literal("msgt")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.toggle"))
                .executes(context -> runtime.togglePrivateMessages(context.getSource())));
        dispatcher.register(Commands.literal("messenger")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                .executes(context -> runtime.openMessenger(context.getSource(), null))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
                        .executes(context -> runtime.openMessenger(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(Commands.literal("ignore")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.ignore.use"))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
                        .executes(context -> runtime.toggleIgnore(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(Commands.literal("mute")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.mute"))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
                        .executes(context -> runtime.mutePlayer(
                                context.getSource(),
                                StringArgumentType.getString(context, "player"),
                                null))
                        .then(Commands.argument("args", StringArgumentType.greedyString())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                        java.util.List.of("5m", "15m", "1h", "1d", "perm"), builder))
                                .executes(context -> runtime.mutePlayer(
                                        context.getSource(),
                                        StringArgumentType.getString(context, "player"),
                                        StringArgumentType.getString(context, "args"))))));
        dispatcher.register(Commands.literal("unmute")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.unmute"))
                .then(Commands.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            java.util.Set<String> names = new java.util.LinkedHashSet<>();
                            if (runtime != null) names.addAll(runtime.mutedPlayerNames());
                            names.addAll(ctx.getSource().getOnlinePlayerNames());
                            return SharedSuggestionProvider.suggest(names, builder);
                        })
                        .executes(context -> runtime.unmutePlayer(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(Commands.literal("customnickname")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.customnickname"))
                .then(Commands.argument("nickname", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(java.util.List.of("reset"), builder))
                        .executes(context -> runtime.setCustomNickname(
                                context.getSource(),
                                StringArgumentType.getString(context, "nickname")))));
        dispatcher.register(Commands.literal("customprefix")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.customprefix"))
                .executes(context -> runtime.creatorUsage(context.getSource(), null))
                .then(Commands.argument("prefix", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(java.util.List.of("reset"), builder))
                        .executes(context -> runtime.setCustomPrefix(context.getSource(), StringArgumentType.getString(context, "prefix")))));
        for (var creatorPlatform : dmmessenger.creators.CreatorPlatform.values()) {
            String creatorCommand = creatorPlatform.name().toLowerCase(java.util.Locale.ROOT);
            String creatorPermission = "dmmessenger." + creatorCommand + ".";
            dispatcher.register(Commands.literal(creatorCommand)
                    .requires(source -> runtime != null && runtime.creatorCommandVisible(source, creatorPlatform))
                    .executes(context -> runtime.creatorUsage(context.getSource(), creatorPlatform))
                    .then(Commands.literal("url")
                            .requires(source -> runtime.permissions().allowed(source, creatorPermission + "link"))
                            .then(Commands.argument("url", StringArgumentType.greedyString())
                                    .executes(context -> runtime.requestCreatorLink(context.getSource(), creatorPlatform,
                                            StringArgumentType.getString(context, "url")))))
                    .then(Commands.literal("on")
                            .requires(source -> runtime.permissions().allowed(source, creatorPermission + "live"))
                            .executes(context -> runtime.setCreatorLive(context.getSource(), creatorPlatform, true)))
                    .then(Commands.literal("off")
                            .requires(source -> runtime.permissions().allowed(source, creatorPermission + "live"))
                            .executes(context -> runtime.setCreatorLive(context.getSource(), creatorPlatform, false)))
                    .then(Commands.literal("requests")
                            .requires(source -> runtime.permissions().allowed(source, creatorPermission + "confirm"))
                            .executes(context -> runtime.pendingCreatorLinks(context.getSource(), creatorPlatform)))
                    .then(Commands.literal("confirm")
                            .requires(source -> runtime.permissions().allowed(source, creatorPermission + "confirm"))
                            .then(Commands.argument("player", StringArgumentType.word())
                                    .executes(context -> runtime.confirmCreatorLink(context.getSource(), creatorPlatform,
                                            StringArgumentType.getString(context, "player"))))));
        }
        dispatcher.register(Commands.literal("murestart")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.murestart"))
                .then(Commands.argument("time", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("10s", "30s", "1m", "5m", "cancel"), builder))
                        .executes(context -> runtime.scheduleRestart(
                                context.getSource(),
                                StringArgumentType.getString(context, "time")))));
        for (String modeAlias : java.util.List.of("chatmode", "ch")) {
            dispatcher.register(Commands.literal(modeAlias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.general"))
                    .executes(context -> runtime.setChatMode(context.getSource(), null))
                    .then(Commands.argument("mode", StringArgumentType.word())
                            .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                    java.util.List.of("local", "global"), builder))
                            .executes(context -> runtime.setChatMode(
                                    context.getSource(),
                                    StringArgumentType.getString(context, "mode")))));
        }
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> authenticationBranch(String action) {
        return Commands.literal(action).then(Commands.argument("player", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(ctx.getSource().getOnlinePlayerNames(), builder))
                .executes(ctx -> runtime.authenticationCommand(ctx.getSource(), action,
                        StringArgumentType.getString(ctx, "player"))));
    }

    public void receive(ServerPlayer player, HelloPayload payload) {
        if (runtime == null) return;
        if (!runtime.acceptHandshake(player.getUUID())) return;
        runtime.unregisterClient(player.getUUID());
        var negotiated = dmmessenger.protocol.ProtocolVersion.negotiate(payload.message());
        if (negotiated.isEmpty()) {
            player.sendSystemMessage(dmmessenger.format.ChatFormatter.translatableNotice(
                    "dmmessenger.protocol.incompatible", "Версии DM Messenger несовместимы. Обновите клиент или пользуйтесь обычным чатом."), false);
            return;
        }
        if (!platform.canSend(player, WelcomePayload.ID)) return;
        runtime.registerClient(player.getUUID(), negotiated.get().capabilities());
        platform.send(player, new WelcomePayload(negotiated.get().protocol(), negotiated.get().capabilities()));
        runtime.syncTabs(player);
        runtime.syncCreatorProfiles(player);
    }

    public void receive(ServerPlayer player, TabChatSendPayload payload) {
        if (runtime != null) runtime.submitNativeChat(player, payload.tabId(), payload.message());
    }

    public void receive(ServerPlayer player, GroupActionPayload payload) {
        if (runtime != null) runtime.handleGroupAction(player, payload);
    }

    public void receive(ServerPlayer player, MessengerActionPayload payload) {
        if (runtime != null) runtime.handleMessengerAction(player, payload);
    }

    public void receive(ServerPlayer player, VoiceSendPayload payload) {
        if (runtime != null) runtime.handleVoiceSend(player, payload);
    }

    public void receive(ServerPlayer player, VoiceFragmentPayload payload) {
        if (runtime == null || !runtime.hasClient(player.getUUID()) || !runtime.authorized(player)) return;
        if (voiceUploads == null) voiceUploads = new VoiceUploadAssembler(() -> runtime.securityOptions().transport());
        try {
            var value = voiceUploads.accept(player.connection, runtime.accessRevision(player), payload.bytes(), System.nanoTime(),
                    bytes -> runtime.requestGuard().allow(player.getUUID(), dmmessenger.security.RequestGuard.Action.UPLOAD_BYTES, bytes));
            if (value != null)
                runtime.handleVoiceSend(player, new VoiceSendPayload(value.targetUuid(), value.durationMs(), value.audioData()), true);
        } catch (dmmessenger.protocol.WireDecodeException | IllegalArgumentException error) {
            runtime.requestGuard().allow(player.getUUID(), dmmessenger.security.RequestGuard.Action.MALFORMED);
        }
    }

    public void receive(ServerPlayer player, VoiceRequestPayload payload) {
        if (runtime != null) runtime.handleVoiceRequest(player, payload);
    }
}
