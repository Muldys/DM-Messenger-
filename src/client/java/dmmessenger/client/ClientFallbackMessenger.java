package dmmessenger.client;

import dmmessenger.client.network.ClientTransport;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.client.ui.MessengerScreen;
import static dmmessenger.client.ui.ModText.tr;
import dmmessenger.network.MessengerDialogsPayload;
import dmmessenger.network.MessengerHistoryPayload.MessageEntry;
import dmmessenger.network.TabsSyncPayload;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;

/** Session-only native chat. Never interprets server-formatted messages as private conversations. */
public final class ClientFallbackMessenger {
    private static ClientPacketListener connection;
    private static boolean ownsStores;
    private static boolean noticed;
    private static int ticks;
    private static String query = "";
    private static final FallbackChatHistory history = new FallbackChatHistory();

    private ClientFallbackMessenger() { }

    public static void initialize(ClientPlatform hooks) {
        hooks.onJoin(handler -> { reset(); connection = handler; ensure(); });
        hooks.onDisconnect(handler -> { if (connection == handler) reset(); });
        hooks.onTick(client -> {
            if (connection == null && client.getConnection() != null && !ClientTransport.serverReady()) connection = client.getConnection();
            if (!active()) return;
            ensure();
            if (++ticks % 20 == 0) refreshDialogs();
            if (ticks >= 60 && !noticed && client.player != null) {
                noticed = true;
                client.gui.hud.getChat().addClientSystemMessage(Component.literal(
                        tr("[DM Messenger] Серверный DM Messenger недоступен: работает общий чат. Группы и голосовые сообщения недоступны; ЛС зависят от команд сервера.",
                                "[DM Messenger] Server DM Messenger is unavailable: general chat works. Groups and recorded messages are unavailable; private messages require a server command.")));
            }
        });
    }

    public static boolean active() {
        return connection != null && connection == Minecraft.getInstance().getConnection() && !ClientTransport.serverReady();
    }

    public static void reset() {
        connection = null;
        ownsStores = false;
        noticed = false;
        ticks = 0;
        query = "";
        history.clear();
    }

    /** Called before the first negotiated DM payload is allowed through. */
    public static void serverReady() {
        boolean wasFallback = ownsStores;
        if (wasFallback) {
            ClientTabStore.get().reset();
            ClientMessengerStore.get().reset();
        }
        reset();
        var client = Minecraft.getInstance();
        if (wasFallback && client != null && client.gui.screen() instanceof MessengerScreen screen) {
            screen.onServerReady();
        }
    }

    private static void ensure() {
        if (!active() || ownsStores) return;
        ownsStores = true;
        ClientTabStore.get().setTabs(List.of(new TabsSyncPayload.TabEntry("general", tr("Общий чат", "General chat"), "global", false)));
        refreshDialogs();
        ClientMessengerStore.get().selectPeer("general", tr("Общий чат", "General chat"));
        showHistory("general");
    }

    public static boolean handleAction(String action, String target, long id, String text) {
        if (!active()) return false;
        ensure();
        String peer = target.startsWith("general:") ? "general" : target;
        switch (action) {
            case "LOAD_DIALOGS" -> { query = text == null ? "" : text; refreshDialogs(); }
            case "LOAD_HISTORY" -> { if (id == 0) showHistory(peer); }
            case "SEND_TEXT" -> sendText(peer, text);
            case "CLEAR_HISTORY", "CLEAR_DIALOG" -> {
                history.clearPeer(peer);
                ClientMessengerStore.get().clearActiveMessagesLocally();
            }
            case "DELETE_MSG_ME" -> {
                history.remove(peer, id);
                ClientMessengerStore.get().removeMessageLocally(id);
            }
            case "OPEN_BY_NAME" -> {
                PlayerInfo player = connection.getPlayerInfo(text);
                if (player != null) {
                    String uuid = player.getProfile().id().toString();
                    ClientMessengerStore.get().selectPeer(uuid, player.getProfile().name());
                    showHistory(uuid);
                    Minecraft.getInstance().gui.setScreen(new MessengerScreen());
                }
            }
            default -> { }
        }
        return true;
    }

    public static boolean canMessage(String peer) {
        if (!active() || peer == null || peer.isEmpty()) return false;
        if (peer.equals("general")) return true;
        PlayerInfo player = player(peer);
        return player != null && FallbackCommandSupport.safePlayerName(player.getProfile().name()) && !privateCommand().isEmpty();
    }

    public static String status(String peer) {
        if ("general".equals(peer)) return tr("Без серверного DM · обычный чат", "No server DM · native chat");
        if (!canMessage(peer)) return tr("ЛС недоступны: нет команды или игрока", "Private messages unavailable: no command or player");
        return tr("ЛС через /", "Private messages via /") + privateCommand()
                + tr(" · ответы в общем чате", " · replies in general chat");
    }

    public static String status(String peer, String text) {
        if (canMessage(peer) && text != null && !text.isBlank() && !canSendText(peer, text)) {
            int limit = peer.equals("general") ? 256
                    : FallbackCommandSupport.privateMessageLimit(privateCommand(), player(peer).getProfile().name());
            return tr("Максимум ", "Maximum ") + limit
                    + tr(" символов; переводы строк и управляющие символы запрещены", " characters; newlines and control characters are unsupported");
        }
        return status(peer);
    }

    public static boolean canSendText(String peer, String text) {
        if (!canMessage(peer) || !FallbackCommandSupport.safeMessage(text)) return false;
        return peer.equals("general") || !FallbackCommandSupport.composePrivateMessage(privateCommand(),
                player(peer).getProfile().name(), text).isEmpty();
    }

    public static boolean sendText(String peer, String text) {
        if (!canSendText(peer, text)) return false;
        if ("general".equals(peer)) {
            if (text.startsWith("/")) connection.sendCommand(text.substring(1));
            else connection.sendChat(text);
        } else {
            String command = privateCommand();
            PlayerInfo recipient = player(peer);
            if (command.isEmpty() || recipient == null) return false;
            String composed = FallbackCommandSupport.composePrivateMessage(command, recipient.getProfile().name(), text);
            if (composed.isEmpty()) return false;
            connection.sendCommand(composed);
            append(peer, Component.literal(text), true);
        }
        return true;
    }

    public static void capture(GuiMessage message) {
        if (!active()) return;
        ensure();
        append("general", message.content().copy(), false);
    }

    public static Component messageComponent(MessageEntry entry) {
        return history.component(entry);
    }

    private static void append(String peer, Component text, boolean outgoing) {
        var entry = history.append(peer, text, outgoing, System.currentTimeMillis());
        if (peer.equals(ClientMessengerStore.get().activePeerUuid())) {
            ClientMessengerStore.get().replaceLocalHistory(peer, name(peer), history.entries(peer));
            if (Minecraft.getInstance().gui.screen() instanceof MessengerScreen screen) screen.onNewMessage(entry);
        }
    }

    private static void showHistory(String peer) {
        if (!peer.equals("general") && player(peer) == null) return;
        ClientMessengerStore.get().replaceLocalHistory(peer, name(peer), history.entries(peer));
    }

    private static void refreshDialogs() {
        var dialogs = new ArrayList<MessengerDialogsPayload.DialogEntry>();
        var search = new ArrayList<MessengerDialogsPayload.PlayerSearchEntry>();
        dialogs.add(new MessengerDialogsPayload.DialogEntry("general", tr("Общий чат", "General chat"), "", true,
                tr("Обычный чат сервера · только этот сеанс", "Native server chat · this session only"), 0, 0));
        var client = Minecraft.getInstance();
        connection.getOnlinePlayers().stream()
                .filter(info -> client.player == null || !info.getProfile().id().equals(client.player.getUUID()))
                .sorted(Comparator.comparing(info -> info.getProfile().name(), String.CASE_INSENSITIVE_ORDER))
                .limit(512).forEach(info -> {
                    String uuid = info.getProfile().id().toString();
                    String name = info.getProfile().name();
                    dialogs.add(new MessengerDialogsPayload.DialogEntry(uuid, name, "", true, "", 0, 0));
                    if (name.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))
                        search.add(new MessengerDialogsPayload.PlayerSearchEntry(uuid, name, "", true));
                });
        ClientMessengerStore.get().onDialogs(new MessengerDialogsPayload(dialogs, search));
    }

    private static String privateCommand() {
        return FallbackCommandSupport.privateMessageCommand(connection.getCommands().getRoot());
    }

    private static PlayerInfo player(String peer) {
        try { return connection.getPlayerInfo(UUID.fromString(peer)); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static String name(String peer) {
        if (peer.equals("general")) return tr("Общий чат", "General chat");
        PlayerInfo player = player(peer);
        return player == null ? "" : player.getProfile().name();
    }
}
