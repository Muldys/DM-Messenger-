package dmmessenger.server;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.command.CommandSource;
import net.minecraft.server.command.CommandManager;
import dmmessenger.DMMessenger;
import dmmessenger.config.ConfigPaths;
import dmmessenger.network.GroupActionPayload;
import dmmessenger.network.HelloPayload;
import dmmessenger.network.MessengerActionPayload;
import dmmessenger.network.TabChatSendPayload;
import dmmessenger.network.VoiceRequestPayload;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.network.WelcomePayload;

public final class DMMessengerServer implements DedicatedServerModInitializer {
    private ServerRuntime runtime;

    @Override
    public void onInitializeServer() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (!FabricLoader.getInstance().isModLoaded("luckperms"))
                throw new IllegalStateException("DM Messenger: установите серверный LuckPerms для Fabric 1.21.1");
            runtime = ServerRuntime.start(server,
                    ConfigPaths.serverDirectory(FabricLoader.getInstance().getConfigDir()));
            ServerRuntime started = runtime;
            dmmessenger.network.FabricPacketIngress.activate(new dmmessenger.security.PacketIngressGuard(
                    started.requestGuard(), started::securityOptions));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            dmmessenger.network.FabricPacketIngress.close();
            if (runtime != null) {
                try { runtime.close(); } finally { runtime = null; }
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> {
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
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (runtime != null) runtime.tick();
        });

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (runtime == null) return true;
            runtime.chat().handleChatMessage(sender, message.getContent().getString());
            return false;
        });

        ServerPlayNetworking.registerGlobalReceiver(HelloPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            var player = context.player();
            if (!runtime.acceptHandshake(player.getUuid())) return;
            runtime.unregisterClient(player.getUuid());
            var negotiated = dmmessenger.protocol.ProtocolVersion.negotiate(payload.message());
            if (negotiated.isEmpty()) {
                player.sendMessage(net.minecraft.text.Text.translatableWithFallback(
                        "dmmessenger.protocol.incompatible", "[DM] Версии DM Messenger несовместимы. Обновите клиент или пользуйтесь обычным чатом."), false);
                return;
            }
            if (!ServerPlayNetworking.canSend(player, WelcomePayload.ID)) return;
            runtime.registerClient(player.getUuid(), negotiated.get().capabilities());
            ServerPlayNetworking.send(player, new WelcomePayload(negotiated.get().protocol(), negotiated.get().capabilities()));
            runtime.syncTabs(player);
        });
        ServerPlayNetworking.registerGlobalReceiver(TabChatSendPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            runtime.chat().handleTabChat(context.player(), payload.tabId(), payload.message());
        });
        ServerPlayNetworking.registerGlobalReceiver(GroupActionPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            runtime.handleGroupAction(context.player(), payload);
        });
        ServerPlayNetworking.registerGlobalReceiver(MessengerActionPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            runtime.handleMessengerAction(context.player(), payload);
        });
        ServerPlayNetworking.registerGlobalReceiver(VoiceSendPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            runtime.handleVoiceSend(context.player(), payload);
        });
        ServerPlayNetworking.registerGlobalReceiver(VoiceRequestPayload.ID, (payload, context) -> {
            if (runtime == null) return;
            runtime.handleVoiceRequest(context.player(), payload);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (runtime != null) runtime.onPlayerJoin(handler.player);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (runtime != null) runtime.unregisterClient(handler.player.getUuid());
        });
        DMMessenger.LOGGER.info("DM Messenger: адаптер Fabric зарегистрирован; протокол {}", HelloPayload.PROTOCOL);
    }
}
