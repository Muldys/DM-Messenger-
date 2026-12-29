package dmmessenger.client;

import dmmessenger.client.network.ClientTransport;
import dmmessenger.protocol.CallMessages;
import dmmessenger.protocol.CallMessages.Participant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;

import static dmmessenger.client.ui.ModText.tr;

/** Per-play-connection call state. Only the server snapshot authorizes a private audio scope. */
public final class ClientCallStore {
    private static final UUID WAITING_SCOPE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static volatile CallMessages.CallSnapshot current = idle(true);
    private static volatile boolean pending;
    private static CallMessages.Action pendingAction;
    private static UUID pendingConversation;
    private static long pendingGroup;
    private static String localStatus = "";
    private static UUID pendingPeer;
    private static UUID statusPeer;
    private static long statusGroup;
    private static String statusChannel = "";
    private ClientCallStore() { }

    private static CallMessages.CallSnapshot idle(boolean allowed) {
        return new CallMessages.CallSnapshot(CallMessages.State.IDLE, null, 0, List.of(), "", allowed);
    }
    public static CallMessages.CallSnapshot snapshot() { return current; }
    public static boolean supported() { return ClientTransport.supportsCalls(); }
    public static boolean transitionPending() { return pending; }
    public static boolean hasConversation() {
        return active();
    }
    public static boolean inPrivate(UUID peer) { return current.state() == CallMessages.State.ACTIVE && peer.equals(current.privatePeerId()); }
    public static boolean inGroup(long group) { return current.state() == CallMessages.State.ROOM && group == current.groupId(); }
    public static boolean inChannel(String channel) { return current.state() == CallMessages.State.CHANNEL && channel.equals(current.channelKey()); }
    public static boolean active() { return current.state() == CallMessages.State.ACTIVE || current.state() == CallMessages.State.ROOM || current.state() == CallMessages.State.CHANNEL; }
    public static boolean inDialog(String dialog) {
        if ("general".equals(dialog) || "admin".equals(dialog)) return inChannel(dialog);
        try { return dialog.startsWith("group:") ? inGroup(Long.parseLong(dialog.substring(6))) : inPrivate(UUID.fromString(dialog)); }
        catch (IllegalArgumentException ignored) { return false; }
    }
    public static void toggleDialog(String dialog) {
        if ("general".equals(dialog) || "admin".equals(dialog)) { toggleChannel(dialog); return; }
        try {
            if (dialog.startsWith("group:")) toggleRoom(Long.parseLong(dialog.substring(6)));
            else togglePrivate(UUID.fromString(dialog));
        } catch (IllegalArgumentException ignored) { }
    }
    public static boolean serverMuted() {
        var client = Minecraft.getInstance();
        return active() && (client.player == null || current.participants().stream()
                .noneMatch(p -> p.playerId().equals(client.player.getUUID()) && !p.muted()));
    }
    public static UUID conversationId() { return current.conversationId(); }
    public static UUID audioScopeId() { return current.audioScopeId(); }
    public static String status() { return localStatus.isEmpty() ? reason(current.reason()) : localStatus; }
    public static String privateStatus(UUID peer) {
        if (peer.equals(statusPeer) && !status().isEmpty()) return status();
        return inPrivate(peer) ? current.participants().size() == 1
                ? tr("Ожидание собеседника", "Waiting for peer") : tr("В голосе", "In voice") : "";
    }
    public static String groupStatus(long group) { return statusGroup == group ? status() : ""; }
    public static String dialogStatus(String dialog) {
        if ("general".equals(dialog) || "admin".equals(dialog)) {
            String value = statusChannel.equals(dialog) ? status() : "";
            return !value.isEmpty() ? value : inChannel(dialog) ? tr("В голосе", "In voice") : "";
        }
        try {
            if (dialog.startsWith("group:")) {
                String value = groupStatus(Long.parseLong(dialog.substring(6)));
                return !value.isEmpty() ? value : inDialog(dialog) ? tr("В голосе", "In voice") : "";
            }
            return privateStatus(UUID.fromString(dialog));
        } catch (IllegalArgumentException ignored) { return ""; }
    }

    public static void reset() {
        current = idle(true); pending = false; pendingAction = null; pendingConversation = null; pendingGroup = 0;
        localStatus = ""; pendingPeer = null; statusPeer = null; statusGroup = 0; statusChannel = "";
        LiveVoiceClientController.setConversationScope(null, Set.of());
    }
    public static void handle(CallMessages.CallSnapshot update) {
        if (!supported()) return;
        // Telephone invitations are not part of independently joined voice channels.
        if (update.state() == CallMessages.State.INCOMING || update.state() == CallMessages.State.OUTGOING) return;
        boolean entering = !active() && (update.state() == CallMessages.State.ACTIVE || update.state() == CallMessages.State.ROOM || update.state() == CallMessages.State.CHANNEL);
        // A late END from a previous conversation cannot clear a new accepted scope.
        if (hasConversation() && update.state() == CallMessages.State.ENDED
                && !java.util.Objects.equals(update.conversationId(), current.conversationId())) return;
        if (active() && update.state() == CallMessages.State.IDLE && !update.reason().isEmpty()) {
            localStatus = reason(update.reason()); clearPending(); applyAudioScope(); return;
        }
        if (resolvesTransition(update)) clearPending();
        current = update; localStatus = "";
        if (active()) {
            if (update.audioScopeId() == null) {
                pending = true;
                localStatus = tr("Ожидание голосового соединения…", "Waiting for voice connection…");
            }
            applyAudioScope();
            if (entering) {
                if (LiveVoiceClientController.muted()) selfState(CallMessages.Action.SET_MUTE, true);
                if (LiveVoiceClientController.deafened()) selfState(CallMessages.Action.SET_DEAFEN, true);
            }
        } else applyAudioScope();
    }
    private static void clearPending() {
        pending = false; pendingAction = null; pendingConversation = null; pendingGroup = 0; pendingPeer = null;
    }
    private static void applyAudioScope() {
        if (!active()) {
            LiveVoiceClientController.setConversationScope(pending ? WAITING_SCOPE : null, Set.of());
            return;
        }
        UUID self = Minecraft.getInstance().player == null ? null : Minecraft.getInstance().player.getUUID();
        var participant = current.participants().stream().filter(p -> p.playerId().equals(self)).findFirst().orElse(null);
        boolean receivingBlocked = pending || participant == null || participant.deafened() || LiveVoiceClientController.deafened();
        Set<UUID> members = receivingBlocked ? Set.of() : current.participants().stream().filter(p -> !p.muted())
                .map(CallMessages.Participant::playerId).collect(Collectors.toUnmodifiableSet());
        boolean hearProximity = !receivingBlocked && current.state() == CallMessages.State.ROOM && current.groupMode() != 2;
        LiveVoiceClientController.setConversationScope(current.audioScopeId() == null ? WAITING_SCOPE : current.audioScopeId(), members, hearProximity);
    }
    public static void tick(Minecraft client) {
        if (!supported()) {
            if (hasConversation() || pending) reset();
            return;
        }
    }
    public static void togglePrivate(UUID target) {
        if (pending) return;
        if (inPrivate(target)) { endOrLeave(); return; }
        if (active()) return;
        send(new CallMessages.CallAction(CallMessages.Action.JOIN_PRIVATE, null, target, 0, false), true);
    }
    public static void toggleRoom(long group) {
        if (pending) return;
        if (inGroup(group)) { endOrLeave(); return; }
        if (active()) return;
        send(new CallMessages.CallAction(CallMessages.Action.JOIN_ROOM, null, null, group, false), true);
    }
    public static void endOrLeave() {
        if (pending || !active()) return;
        action(current.state() == CallMessages.State.ROOM ? CallMessages.Action.LEAVE_ROOM
                        : current.state() == CallMessages.State.CHANNEL ? CallMessages.Action.LEAVE_CHANNEL : CallMessages.Action.END,
                null, false, true);
    }
    public static void toggleChannel(String channel) {
        if (pending) return;
        if (inChannel(channel)) { endOrLeave(); return; }
        if (active() || !("general".equals(channel) || "admin".equals(channel))) return;
        send(new CallMessages.CallAction(CallMessages.Action.JOIN_CHANNEL, null, null, 0, false, channel), true);
    }
    public static void kick(UUID target) { action(CallMessages.Action.KICK, target, false, false); }
    public static void setParticipantMuted(UUID target, boolean muted) { action(CallMessages.Action.SET_MUTE, target, muted, false); }
    public static void toggleSelfMute() {
        LiveVoiceClientController.toggleMuted();
    }
    public static void toggleSelfDeafened() {
        LiveVoiceClientController.toggleDeafened();
    }
    public static void syncSelfState(boolean muted, boolean deafened) {
        if (!active()) return;
        applyAudioScope();
        selfState(CallMessages.Action.SET_MUTE, muted);
        selfState(CallMessages.Action.SET_DEAFEN, deafened);
    }
    private static void selfState(CallMessages.Action type, boolean value) {
        var client = Minecraft.getInstance();
        if (client.player != null) action(type, client.player.getUUID(), value, false);
    }
    private static void action(CallMessages.Action type, UUID target, boolean value, boolean suspend) {
        if (current.conversationId() != null) send(new CallMessages.CallAction(type, current.conversationId(), target, 0, value), suspend);
    }
    private static void send(CallMessages.CallAction action, boolean suspend) {
        localStatus = "";
        if (ClientTransport.sendCall(action)) {
            if (suspend) {
                pending = true; pendingAction = action.action(); pendingConversation = action.conversationId(); pendingGroup = action.groupId();
                pendingPeer = action.targetPlayer();
                statusPeer = action.action() == CallMessages.Action.JOIN_PRIVATE ? action.targetPlayer() : current.privatePeerId();
                statusGroup = action.action() == CallMessages.Action.JOIN_ROOM ? action.groupId() : current.groupId();
                statusChannel = action.action() == CallMessages.Action.JOIN_CHANNEL ? action.channelKey() : current.channelKey();
                applyAudioScope();
            }
        }
        else localStatus = tr("Сервер не поддерживает голосовые каналы DM.", "This server does not support DM voice channels.");
    }
    private static boolean resolvesTransition(CallMessages.CallSnapshot update) {
        if (!pending || !update.reason().isEmpty()) return true;
        if (pendingAction == null) return update.audioScopeId() != null || update.state() == CallMessages.State.ENDED;
        return switch (pendingAction) {
            case JOIN_PRIVATE -> update.state() == CallMessages.State.ACTIVE
                    && java.util.Objects.equals(update.privatePeerId(), pendingPeer);
            case JOIN_ROOM -> update.state() == CallMessages.State.ROOM && update.groupId() == pendingGroup;
            case JOIN_CHANNEL -> update.state() == CallMessages.State.CHANNEL && update.channelKey().equals(statusChannel);
            case END, LEAVE_ROOM, LEAVE_CHANNEL -> update.state() == CallMessages.State.IDLE
                    || update.state() == CallMessages.State.ENDED && java.util.Objects.equals(update.conversationId(), pendingConversation);
            default -> true;
        };
    }
    public static String stateLabel() {
        return switch (current.state()) {
            case ACTIVE -> tr("Личный голосовой канал", "Private voice channel");
            case ROOM -> tr("Голос группы", "Group voice");
            case CHANNEL -> "admin".equals(current.channelKey()) ? tr("Голос модерации", "Moderation voice") : tr("Общий голос", "General voice");
            case ENDED -> tr("Вы вышли из голоса", "Left voice");
            default -> tr("Голос", "Voice");
        };
    }
    private static String reason(String reason) {
        return switch (reason) {
            case "" -> "";
            case "BUSY" -> tr("Игрок уже в разговоре.", "Player is already in a conversation.");
            case "UNAVAILABLE" -> tr("Игрок или его голосовое соединение недоступны.", "Player or voice connection is unavailable.");
            case "FORBIDDEN" -> tr("Нет доступа к голосовому каналу.", "Voice channel access denied.");
            case "THROTTLED" -> tr("Подождите перед повторным входом.", "Wait before joining again.");
            case "FULL" -> tr("Достигнут лимит участников или разговоров.", "Participant or conversation limit reached.");
            case "STALE_SESSION", "DISCONNECTED" -> tr("Соединение с участником потеряно.", "Participant connection lost.");
            case "NOT_FOUND" -> tr("Этот разговор уже завершён.", "This conversation has already ended.");
            case "INVALID_TARGET" -> tr("Недопустимый участник.", "Invalid participant.");
            case "ENDED" -> tr("Вы вышли из голоса.", "Left voice.");
            case "MEMBERSHIP_CHANGED" -> tr("Доступ к комнате изменился.", "Room access has changed.");
            case "DISABLED" -> tr("Голосовые комнаты отключены.", "Voice rooms are disabled.");
            default -> reason;
        };
    }
}
