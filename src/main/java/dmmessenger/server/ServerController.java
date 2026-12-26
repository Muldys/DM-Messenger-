package dmmessenger.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import dmmessenger.network.*;
import dmmessenger.platform.ServerPlatform;
import net.minecraft.command.CommandSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.nio.file.Path;
import java.util.UUID;

/** Common Minecraft server lifecycle, commands and packet dispatch. Call on the server thread. */
public final class ServerController {
    private ServerRuntime runtime;
    private ServerPlatform platform;
    private CommandDispatcher<ServerCommandSource> pendingCommands;

    public ServerRuntime runtime() { return runtime; }

    public boolean start(MinecraftServer server, Path directory, ServerPlatform platform) {
        return start(platform, () -> ServerRuntime.start(server, directory, platform));
    }

    boolean start(ServerPlatform platform, java.util.function.Supplier<ServerRuntime> startup) {
        if (runtime != null) throw new IllegalStateException("DM Messenger is already running");
        this.platform = java.util.Objects.requireNonNull(platform, "platform");
        try {
            runtime = java.util.Objects.requireNonNull(startup.get(), "runtime");
            if (pendingCommands != null) {
                registerCommands(pendingCommands);
                pendingCommands = null;
            }
            return true;
        } catch (RuntimeException error) {
            if (runtime != null) {
                try { runtime.close(); } catch (RuntimeException close) { error.addSuppressed(close); }
            }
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
        try { if (runtime != null) runtime.close(); }
        finally { runtime = null; platform = null; pendingCommands = null; }
    }

    public void tick() { if (runtime != null) runtime.tick(); }

    public boolean onChat(ServerPlayerEntity sender, String message) {
        if (runtime == null) return true;
        runtime.chat().handleChatMessage(sender, message);
        return false;
    }

    public void join(ServerPlayerEntity player) {
        if (runtime != null) runtime.onPlayerJoin(player);
    }

    public void disconnect(UUID player) {
        if (runtime != null) runtime.unregisterClient(player);
    }

    public void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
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
                    || "customnickname".equals(name) || "murestart".equals(name)
                    || "chatmode".equals(name) || "ch".equals(name)
                    || "r".equals(name) || "msgt".equals(name) || "messenger".equals(name);
        });
        for (String alias : new String[]{"dmmessenger", "dmmes"}) {
            dispatcher.register(CommandManager.literal(alias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.reload"))
                    .then(CommandManager.literal("status").executes(context -> runtime.status(context.getSource())))
                    .then(CommandManager.literal("config-language")
                            .then(CommandManager.argument("language", StringArgumentType.word())
                                    .suggests((ctx, builder) -> CommandSource.suggestMatching(java.util.List.of("ru", "en", "auto"), builder))
                                    .executes(context -> runtime.setConfigLanguage(context.getSource(),
                                            StringArgumentType.getString(context, "language")))))
                    .then(CommandManager.literal("reload").executes(context -> runtime.reload(context.getSource()))));
        }
        for (boolean moderation : new boolean[]{false, true}) {
            dispatcher.register(CommandManager.literal(moderation ? "adminvoicemes" : "genvoicemes")
                    .requires(source -> runtime != null && runtime.permissions().allowed(source,
                            moderation ? "dmmessenger.voicemessages.admin.toggle" : "dmmessenger.voicemessages.general.toggle"))
                    .then(CommandManager.literal("on").executes(context -> runtime.setChatVoice(context.getSource(), moderation, true)))
                    .then(CommandManager.literal("off").executes(context -> runtime.setChatVoice(context.getSource(), moderation, false))));
        }
        dispatcher.register(CommandManager.literal("ac")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.admin.send"))
                .then(CommandManager.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.chat().handleAdminCommand(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(CommandManager.literal("report")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.report.create"))
                .executes(context -> runtime.createReport(context.getSource(), ""))
                .then(CommandManager.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.createReport(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(CommandManager.literal("reports")
                .requires(source -> runtime != null && (runtime.permissions().allowed(source, "dmmessenger.report.view.own")
                        || runtime.permissions().allowed(source, "dmmessenger.report.view.all")))
                .executes(context -> runtime.listReports(context.getSource())));
        dispatcher.register(CommandManager.literal("myreports")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.report.view.own"))
                .executes(context -> runtime.openMyReports(context.getSource())));
        dispatcher.register(CommandManager.literal("groups")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.groups.use"))
                .executes(context -> runtime.openGroupsGui(context.getSource())));

        for (String pmAlias : java.util.List.of("msg", "m", "tell", "w")) {
            dispatcher.register(CommandManager.literal(pmAlias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                    .then(CommandManager.argument("player", StringArgumentType.word())
                            .suggests((ctx, builder) -> CommandSource.suggestMatching(ctx.getSource().getPlayerNames(), builder))
                            .then(CommandManager.argument("message", StringArgumentType.greedyString())
                                    .executes(context -> runtime.sendPrivateMessage(
                                            context.getSource(),
                                            StringArgumentType.getString(context, "player"),
                                            StringArgumentType.getString(context, "message"))))));
        }
        dispatcher.register(CommandManager.literal("r")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                .then(CommandManager.argument("message", StringArgumentType.greedyString())
                        .executes(context -> runtime.replyPrivateMessage(
                                context.getSource(),
                                StringArgumentType.getString(context, "message")))));
        dispatcher.register(CommandManager.literal("msgt")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.toggle"))
                .executes(context -> runtime.togglePrivateMessages(context.getSource())));
        dispatcher.register(CommandManager.literal("messenger")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.private.send"))
                .executes(context -> runtime.openMessenger(context.getSource(), null))
                .then(CommandManager.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(ctx.getSource().getPlayerNames(), builder))
                        .executes(context -> runtime.openMessenger(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(CommandManager.literal("ignore")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.ignore.use"))
                .then(CommandManager.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(ctx.getSource().getPlayerNames(), builder))
                        .executes(context -> runtime.toggleIgnore(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(CommandManager.literal("mute")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.mute"))
                .then(CommandManager.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(ctx.getSource().getPlayerNames(), builder))
                        .executes(context -> runtime.mutePlayer(
                                context.getSource(),
                                StringArgumentType.getString(context, "player"),
                                null))
                        .then(CommandManager.argument("args", StringArgumentType.greedyString())
                                .suggests((ctx, builder) -> CommandSource.suggestMatching(
                                        java.util.List.of("5m", "15m", "1h", "1d", "perm"), builder))
                                .executes(context -> runtime.mutePlayer(
                                        context.getSource(),
                                        StringArgumentType.getString(context, "player"),
                                        StringArgumentType.getString(context, "args"))))));
        dispatcher.register(CommandManager.literal("unmute")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.unmute"))
                .then(CommandManager.argument("player", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            java.util.Set<String> names = new java.util.LinkedHashSet<>();
                            if (runtime != null) names.addAll(runtime.mutedPlayerNames());
                            names.addAll(ctx.getSource().getPlayerNames());
                            return CommandSource.suggestMatching(names, builder);
                        })
                        .executes(context -> runtime.unmutePlayer(
                                context.getSource(),
                                StringArgumentType.getString(context, "player")))));
        dispatcher.register(CommandManager.literal("customnickname")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.customnickname"))
                .then(CommandManager.argument("nickname", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(java.util.List.of("reset"), builder))
                        .executes(context -> runtime.setCustomNickname(
                                context.getSource(),
                                StringArgumentType.getString(context, "nickname")))));
        dispatcher.register(CommandManager.literal("murestart")
                .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.murestart"))
                .then(CommandManager.argument("time", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(
                                java.util.List.of("10s", "30s", "1m", "5m", "cancel"), builder))
                        .executes(context -> runtime.scheduleRestart(
                                context.getSource(),
                                StringArgumentType.getString(context, "time")))));
        for (String modeAlias : java.util.List.of("chatmode", "ch")) {
            dispatcher.register(CommandManager.literal(modeAlias)
                    .requires(source -> runtime != null && runtime.permissions().allowed(source, "dmmessenger.general"))
                    .executes(context -> runtime.setChatMode(context.getSource(), null))
                    .then(CommandManager.argument("mode", StringArgumentType.word())
                            .suggests((ctx, builder) -> CommandSource.suggestMatching(
                                    java.util.List.of("local", "global"), builder))
                            .executes(context -> runtime.setChatMode(
                                    context.getSource(),
                                    StringArgumentType.getString(context, "mode")))));
        }
    }

    public void receive(ServerPlayerEntity player, HelloPayload payload) {
        if (runtime == null) return;
        if (!runtime.acceptHandshake(player.getUuid())) return;
        runtime.unregisterClient(player.getUuid());
        var negotiated = dmmessenger.protocol.ProtocolVersion.negotiate(payload.message());
        if (negotiated.isEmpty()) {
            player.sendMessage(dmmessenger.format.ChatFormatter.translatableNotice(
                    "dmmessenger.protocol.incompatible", "Версии DM Messenger несовместимы. Обновите клиент или пользуйтесь обычным чатом."), false);
            return;
        }
        if (!platform.canSend(player, WelcomePayload.ID)) return;
        runtime.registerClient(player.getUuid(), negotiated.get().capabilities());
        platform.send(player, new WelcomePayload(negotiated.get().protocol(), negotiated.get().capabilities()));
        runtime.syncTabs(player);
    }

    public void receive(ServerPlayerEntity player, TabChatSendPayload payload) {
        if (runtime != null) runtime.chat().handleTabChat(player, payload.tabId(), payload.message());
    }

    public void receive(ServerPlayerEntity player, GroupActionPayload payload) {
        if (runtime != null) runtime.handleGroupAction(player, payload);
    }

    public void receive(ServerPlayerEntity player, MessengerActionPayload payload) {
        if (runtime != null) runtime.handleMessengerAction(player, payload);
    }

    public void receive(ServerPlayerEntity player, VoiceSendPayload payload) {
        if (runtime != null) runtime.handleVoiceSend(player, payload);
    }

    public void receive(ServerPlayerEntity player, VoiceRequestPayload payload) {
        if (runtime != null) runtime.handleVoiceRequest(player, payload);
    }
}
