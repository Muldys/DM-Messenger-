package dmmessenger.paper;

import dmmessenger.groups.GroupActionService;
import dmmessenger.messenger.MessengerRepository;
import dmmessenger.messenger.DialogOrder;
import dmmessenger.messenger.MessengerStore;
import dmmessenger.protocol.Messages;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Messenger UI operations, with authorization checked again after asynchronous reads. */
final class PaperMessenger {
    private final PaperRuntime runtime;
    PaperMessenger(PaperRuntime runtime) { this.runtime = runtime; }

    void open(Player player, String peerName) {
        if (!runtime.config().messenger().enabled() || !runtime.allowed(player, "dmmessenger.private.send")) return;
        if (!runtime.hasClient(player.getUniqueId())) {
            runtime.notice(player, "[DM] Для интерфейса нужен клиентский мод. Команды: /msg, /r, /groups, /report."); return;
        }
        Player peer = peerName == null ? null : Bukkit.getPlayerExact(peerName);
        runtime.send(player.getUniqueId(), new Messages.OpenMessenger(peer == null ? "" : peer.getUniqueId().toString(), peer == null ? "" : peer.getName()));
        dialogs(player, "");
    }

    void handle(Player player, Messages.MessengerAction action) {
        if (!runtime.current(player) || !runtime.config().messenger().enabled() || !runtime.allowed(player, "dmmessenger.private.send")
                || !InputRules.text(action.action(), InputRules.MAX_ACTION, false)
                || !InputRules.text(action.targetUuid(), InputRules.MAX_TARGET, true)
                || !InputRules.text(action.text(), InputRules.MAX_TEXT, true) || action.beforeId() < 0) return;
        var budget = switch (action.action()) {
            case "LOAD_DIALOGS", "LOAD_HISTORY", "MARK_READ", "OPEN_BY_NAME", "SEND_TEXT" -> RequestGuard.Action.READ;
            case "DELETE_MSG_ME", "DELETE_MSG_ALL", "CLEAR_HISTORY", "DELETE_DIALOG" -> RequestGuard.Action.GROUP_WRITE;
            default -> null;
        };
        if (budget == null || !runtime.guard().allow(player.getUniqueId(), budget)) return;
        long session = runtime.session(player);
        String target = action.targetUuid();
        switch (action.action()) {
            case "LOAD_DIALOGS" -> {
                if (action.text().length() <= runtime.config().security().limits().maxSearchLength()) dialogs(player, action.text());
            }
            case "OPEN_BY_NAME" -> open(player, action.text());
            case "SEND_TEXT" -> {
                if ("general:local".equals(target) || "general:global".equals(target) || MessengerStore.isChannelDialog(target))
                    runtime.nativeChat(player, new Messages.TabChatSend(target, action.text()));
                else {
                    UUID peer = uuid(target);
                    if (peer != null) runtime.privateMessages.send(player.getUniqueId(), peer, peer.toString(), action.text(), true);
                }
            }
            case "LOAD_HISTORY" -> {
                if (MessengerStore.isChannelDialog(target)) authorizeChannel(player, target, allowed -> {
                    if (allowed) { channelHistory(player, target, action.beforeId()); runtime.messenger.markChannelRead(player.getUniqueId(), target, historyTypes(player, target)); }
                });
                else { UUID peer = uuid(target); if (peer != null) { history(player, peer, action.beforeId()); markRead(player, peer); } }
            }
            case "MARK_READ" -> {
                if (MessengerStore.isChannelDialog(target)) authorizeChannel(player, target, allowed -> {
                    if (allowed) runtime.messenger.markChannelRead(player.getUniqueId(), target, historyTypes(player, target));
                });
                else { UUID peer = uuid(target); if (peer != null) markRead(player, peer); }
            }
            case "DELETE_MSG_ME" -> { if (!target.isBlank() && action.beforeId() > 0) runtime.messenger.hideMessageForMe(player.getUniqueId(), target, action.beforeId(), historyTypes(player, target)); }
            case "DELETE_MSG_ALL" -> {
                if (MessengerStore.isChannelDialog(target) || action.beforeId() <= 0) return;
                runtime.messenger.deletePrivateMessageForAll(player.getUniqueId(), action.beforeId()).whenComplete((peer, error) -> runtime.execute(() -> {
                    if (!runtime.current(player, session) || error != null || peer == null) return;
                    runtime.send(peer, new Messages.MessengerEvent(player.getUniqueId().toString(), player.getName(), runtime.prefix(player), true,
                            new Messages.MessageEntry(-2, false, String.valueOf(action.beforeId()), 0, 0, 0, true)));
                }));
            }
            case "CLEAR_HISTORY", "DELETE_DIALOG" -> {
                if (!target.isBlank()) runtime.messenger.clearOrDeleteDialog(player.getUniqueId(), target, action.action().equals("DELETE_DIALOG"), historyTypes(player, target));
            }
            default -> { }
        }
    }

    void authorizeChannel(Player player, String dialog, Consumer<Boolean> result) {
        if (!runtime.current(player)) { result.accept(false); return; }
        long session = runtime.session(player);
        if (dialog.startsWith("group:")) {
            long id;
            try { id = Long.parseLong(dialog.substring(6)); } catch (NumberFormatException invalid) { result.accept(false); return; }
            runtime.groups().getGroupDetails(id).whenComplete((group, error) -> runtime.execute(() -> result.accept(
                    runtime.current(player, session) && error == null && group != null
                            && group.members().stream().anyMatch(member -> member.playerUuid().equals(player.getUniqueId())))));
        } else if (dialog.equals("admin")) {
            var admin = runtime.config().channels().get("admin");
            result.accept(runtime.readableTypes(player).contains("admin"));
        } else result.accept(dialog.equals("general"));
    }

    void dialogs(Player player, String query) {
        if (!runtime.current(player) || !runtime.hasClient(player.getUniqueId())) return;
        long session = runtime.session(player);
        UUID viewer = player.getUniqueId();
        Set<String> readable = runtime.readableTypes(player);
        var pm = runtime.messenger.loadDialogs(viewer, 50);
        var groups = runtime.groups().listPlayerGroups(viewer);
        var search = query.isBlank() ? CompletableFuture.completedFuture(List.<MessengerRepository.KnownPlayer>of())
                : runtime.messenger.searchKnownPlayers(query, viewer, 20);
        var channelSummaries = groups.thenCompose(list -> {
            Map<String, CompletableFuture<MessengerRepository.ChannelDialogSummary>> futures = new LinkedHashMap<>();
            futures.put("general", runtime.messenger.loadChannelDialogSummary(viewer, "general", readable));
            futures.put("admin", runtime.messenger.loadChannelDialogSummary(viewer, "admin", readable));
            for (var group : list) futures.put("group:" + group.id(), runtime.messenger.loadChannelDialogSummary(viewer, "group:" + group.id()));
            return CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new)).thenApply(unused -> {
                Map<String, MessengerRepository.ChannelDialogSummary> done = new LinkedHashMap<>();
                futures.forEach((id, future) -> done.put(id, future.join()));
                return done;
            });
        });
        CompletableFuture.allOf(pm, groups, search, channelSummaries).whenComplete((ignored, error) -> runtime.execute(() -> {
            if (!runtime.current(player, session) || error != null || !runtime.allowed(player, "dmmessenger.private.send")) return;
            if (!runtime.readableTypes(player).containsAll(readable)) return;
            List<Messages.DialogEntry> entries = new ArrayList<>();
            var summaries = channelSummaries.join();
            addChannel(entries, "general", "Общий чат", summaries.get("general"));
            var admin = runtime.config().channels().get("admin");
            if (runtime.readableTypes(player).contains("admin")) addChannel(entries, "admin", "Модерация", summaries.get("admin"));
            for (var group : groups.join()) addChannel(entries, "group:" + group.id(), group.name(), summaries.get("group:" + group.id()));
            for (var row : pm.join()) {
                Player peer = Bukkit.getPlayer(row.peerUuid());
                entries.add(new Messages.DialogEntry(row.peerUuid().toString(), row.peerName(), runtime.prefix(peer), peer != null,
                        row.lastPreview(), row.lastMessageAt(), row.unreadCount()));
            }
            List<Messages.PlayerSearchEntry> players = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            if (!query.isBlank()) {
                String lower = query.toLowerCase(java.util.Locale.ROOT);
                for (Player peer : Bukkit.getOnlinePlayers()) if (!peer.getUniqueId().equals(viewer) && peer.getName().toLowerCase(java.util.Locale.ROOT).contains(lower)) {
                    seen.add(peer.getUniqueId());
                    players.add(new Messages.PlayerSearchEntry(peer.getUniqueId().toString(), peer.getName(), runtime.prefix(peer), true));
                }
                for (var peer : search.join()) if (seen.add(peer.uuid())) {
                    Player online = Bukkit.getPlayer(peer.uuid());
                    players.add(new Messages.PlayerSearchEntry(peer.uuid().toString(), peer.name(), runtime.prefix(online), online != null));
                }
            }
            entries.sort((left, right) -> DialogOrder.compare(left.peerUuid(), left.lastMessageAt(), right.peerUuid(), right.lastMessageAt()));
            runtime.send(viewer, new Messages.MessengerDialogs(entries, players));
        }));
    }

    private static void addChannel(List<Messages.DialogEntry> entries, String id, String title, MessengerRepository.ChannelDialogSummary summary) {
        if (DialogOrder.pinned(id) || summary == null || !summary.hidden()) entries.add(new Messages.DialogEntry(id, title, "", true,
                summary == null ? "" : summary.lastPreview(), summary == null ? 0 : summary.lastMessageAt(), summary == null ? 0 : summary.unreadCount()));
    }

    private void history(Player player, UUID peerId, long before) {
        long session = runtime.session(player);
        int size = runtime.config().messenger().historyPageSize();
        var identity = runtime.identity(peerId);
        runtime.messenger.loadHistory(player.getUniqueId(), peerId, before, size + 1).thenCombine(identity, History::new)
                .whenComplete((history, error) -> runtime.execute(() -> {
            if (!runtime.current(player, session) || error != null || history.peer() == null || !runtime.allowed(player, "dmmessenger.private.send")) return;
            var rows = history.messages();
            boolean more = rows.size() > size;
            var page = more ? rows.subList(1, rows.size()) : rows;
            Player peer = Bukkit.getPlayer(peerId);
            runtime.send(player.getUniqueId(), new Messages.MessengerHistory(peerId.toString(), history.peer().name(), runtime.prefix(peer), peer != null, more,
                    page.stream().map(row -> privateEntry(row, row.senderUuid().equals(player.getUniqueId()))).toList()));
        }));
    }

    private void channelHistory(Player player, String dialog, long before) {
        long session = runtime.session(player);
        int size = runtime.config().messenger().historyPageSize();
        Set<String> types = historyTypes(player, dialog);
        runtime.messenger.loadChannelHistory(player.getUniqueId(), dialog, before, size + 1, types).whenComplete((rows, error) -> runtime.execute(() -> {
            if (!runtime.current(player, session) || error != null) return;
            if (types != null && !runtime.readableTypes(player).containsAll(types)) return;
            authorizeChannel(player, dialog, allowed -> {
                if (!allowed) return;
                boolean more = rows.size() > size;
                var page = more ? rows.subList(1, rows.size()) : rows;
                runtime.send(player.getUniqueId(), new Messages.MessengerHistory(dialog, title(dialog), "", true, more,
                        page.stream().map(row -> channelEntry(row, player.getUniqueId())).toList()));
            });
        }));
    }

    private Set<String> historyTypes(Player player, String dialog) {
        return dialog.startsWith("group:") ? null : runtime.readableTypes(player);
    }

    private void markRead(Player reader, UUID peer) {
        long session = runtime.session(reader);
        runtime.messenger.markDialogRead(reader.getUniqueId(), peer).whenComplete((count, error) -> runtime.execute(() -> {
            if (!runtime.current(reader, session) || error != null || count == null || count <= 0) return;
            runtime.send(peer, new Messages.MessengerEvent(reader.getUniqueId().toString(), reader.getName(), runtime.prefix(reader), true,
                    new Messages.MessageEntry(-1, true, "", -1, 0, 0, true)));
        }));
    }

    void privateEvent(Player receiver, UUID peer, String name, MessengerRepository.SavedMessage message, boolean outgoing) {
        if (!runtime.current(receiver)) return;
        Player online = Bukkit.getPlayer(peer);
        runtime.send(receiver.getUniqueId(), new Messages.MessengerEvent(peer.toString(), name, runtime.prefix(online), online != null,
                privateEntry(message, outgoing)));
    }

    void channelMessage(String dialog, String type, UUID sender, String name, String body, List<UUID> recipients) {
        // Configured Minecraft tabs share General history; their sub-type keeps independent channel rights.
        if (!MessengerStore.isChannelDialog(dialog)) dialog = "general";
        final String savedDialog = dialog;
        List<Recipient> viewers = recipients.stream().map(Bukkit::getPlayer).filter(runtime::current)
                .filter(player -> runtime.hasClient(player.getUniqueId()))
                .map(player -> new Recipient(player, runtime.session(player))).toList();
        String channelType = dialog.equals("general") ? "general" : dialog.equals("admin") ? "admin" : "group";
        runtime.messenger.saveChannelMessage(channelType, dialog.startsWith("group:") ? dialog.substring(6) : dialog,
                type, sender, name, body, recipients).whenComplete((saved, error) -> runtime.execute(() -> {
            if (error != null) { runtime.logFailure("Cannot save channel message", error); return; }
            if (saved == null) return;
            if (viewers.isEmpty()) return;
            if ("group".equals(channelType)) {
                runtime.groups().getGroupMemberUuids(Long.parseLong(saved.channelKey())).whenComplete((members, failure) ->
                        runtime.execute(() -> {
                            if (failure != null) { runtime.logFailure("Cannot check group message audience", failure); return; }
                            sendChannelEvent(savedDialog, saved, viewers, new HashSet<>(members));
                        }));
            } else {
                sendChannelEvent(savedDialog, saved, viewers, null);
            }
        }));
    }

    private void sendChannelEvent(String dialog, MessengerRepository.ChannelMessage saved,
                                  List<Recipient> viewers, Set<UUID> groupMembers) {
        String text = body(saved.subType(), saved.senderName(), saved.body());
        for (Recipient admission : viewers) {
            Player viewer = admission.player();
            UUID id = viewer.getUniqueId();
            if (groupMembers != null && !groupMembers.contains(id)) continue;
            if (!runtime.current(viewer, admission.session()) || !runtime.hasClient(id)) continue;
            if (groupMembers == null) {
                Set<String> readable = runtime.readableTypes(viewer);
                if (!readable.contains(saved.subType()) || ("admin".equals(dialog) && !readable.contains("admin"))) continue;
            }
            boolean outgoing = id.equals(saved.senderUuid());
            runtime.send(id, new Messages.MessengerEvent(dialog, title(dialog), "", true,
                    new Messages.MessageEntry(saved.id(), outgoing, text, -1, 0, saved.createdAt(), outgoing)));
        }
    }

    static Messages.MessageEntry privateEntry(MessengerRepository.SavedMessage row, boolean outgoing) {
        long voiceId = row.voiceId() == null ? -1L : row.voiceId();
        String body = voiceId > 0 ? row.senderName() : row.body();
        return new Messages.MessageEntry(row.id(), outgoing, body, voiceId,
                row.voiceDurationMs(), row.createdAt(), row.readAt() != null);
    }

    static Messages.MessageEntry channelEntry(MessengerRepository.ChannelMessage row, UUID viewer) {
        long voiceId = row.voiceId() == null ? -1L : row.voiceId();
        String body = voiceId > 0 ? row.senderName() : body(row.subType(), row.senderName(), row.body());
        return new Messages.MessageEntry(row.id(), row.senderUuid().equals(viewer), body, voiceId,
                row.voiceDurationMs(), row.createdAt(), true);
    }

    static String body(String type, String name, String body) { return (type.equals("local") ? "[L] " : type.equals("global") ? "[G] " : "") + name + ": " + body; }
    static String title(String dialog) { return dialog.equals("general") ? "Общий чат" : dialog.equals("admin") ? "Модерация" : "Группа"; }
    static UUID uuid(String text) { return GroupActionService.uuid(text); }
    private record History(List<MessengerRepository.SavedMessage> messages, MessengerRepository.KnownPlayer peer) { }
    private record Recipient(Player player, long session) { }
}
