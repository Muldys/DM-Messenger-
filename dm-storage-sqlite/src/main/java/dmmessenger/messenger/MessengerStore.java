package dmmessenger.messenger;

import dmmessenger.database.SqliteStore;
import dmmessenger.database.SqlDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Persistence layer for private messages, dialogs, unread counts, and /msgt settings.
 */
public final class MessengerStore implements MessengerRepository {
    private static final String PRIVATE_DIALOG_FILTER = "((pm.sender_uuid = ? AND pm.receiver_uuid = ?) "
            + "OR (pm.sender_uuid = ? AND pm.receiver_uuid = ?))";

    private final SqliteStore store;

    public MessengerStore(SqliteStore store) {
        this.store = store;
    }

    public CompletableFuture<SavedMessage> saveMessage(
            UUID senderUuid, String senderName,
            UUID receiverUuid, String receiverName,
            String body, Long voiceId, boolean markRead) {
        return saveMessage(senderUuid, senderName, receiverUuid, receiverName, body, voiceId, 0, markRead);
    }

    public CompletableFuture<SavedMessage> saveMessage(
            UUID senderUuid, String senderName,
            UUID receiverUuid, String receiverName,
            String body, Long voiceId, int voiceDurationMs, boolean markRead) {
        return store.submit(c -> {
            long now = Instant.now().toEpochMilli();
            Long readAt = markRead ? now : null;
            c.setAutoCommit(false);
            try {
                upsertKnownPlayer(c, senderUuid, senderName, now);
                upsertKnownPlayer(c, receiverUuid, receiverName, now);
                long id;
                try (var ps = c.prepareStatement(
                        "INSERT INTO private_messages(sender_uuid, sender_name, receiver_uuid, receiver_name, "
                                + "body, voice_id, created_at, read_at) VALUES(?,?,?,?,?,?,?,?)")) {
                    ps.setString(1, senderUuid.toString());
                    ps.setString(2, senderName);
                    ps.setString(3, receiverUuid.toString());
                    ps.setString(4, receiverName);
                    ps.setString(5, body);
                    if (voiceId != null) ps.setLong(6, voiceId);
                    else ps.setNull(6, java.sql.Types.INTEGER);
                    ps.setLong(7, now);
                    if (readAt != null) ps.setLong(8, readAt);
                    else ps.setNull(8, java.sql.Types.INTEGER);
                    ps.executeUpdate();
                }
                try (var idStmt = c.createStatement();
                     var keys = idStmt.executeQuery(SqlDialect.of(c).lastInsertIdQuery())) {
                    if (!keys.next()) throw new SQLException("Не получен ID личного сообщения");
                    id = keys.getLong(1);
                }
                c.commit();
                return new SavedMessage(id, senderUuid, senderName, receiverUuid, receiverName,
                        body, voiceId, voiceDurationMs, now, readAt);
            } catch (Exception e) {
                try { c.rollback(); } catch (SQLException rb) { e.addSuppressed(rb); }
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<List<DialogSummary>> loadDialogs(UUID viewerUuid, int limit) {
        String viewer = viewerUuid.toString();
        return store.submitRead(c -> {
            Map<UUID, Integer> unreadBySender = new HashMap<>();
            try (var ps = c.prepareStatement(
                    "SELECT sender_uuid, COUNT(*) AS cnt FROM private_messages "
                            + "WHERE receiver_uuid = ? AND read_at IS NULL GROUP BY sender_uuid")) {
                ps.setString(1, viewer);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        unreadBySender.put(UUID.fromString(rs.getString("sender_uuid")), rs.getInt("cnt"));
                    }
                }
            }

            Map<UUID, DialogSummary> dialogs = new LinkedHashMap<>();
            try (var ps = c.prepareStatement(
                    "SELECT id, sender_uuid, COALESCE((SELECT last_known_name FROM player_settings WHERE player_uuid = sender_uuid), sender_name) AS sender_name, "
                            + "receiver_uuid, COALESCE((SELECT last_known_name FROM player_settings WHERE player_uuid = receiver_uuid), receiver_name) AS receiver_name, body, voice_id, created_at "
                            + "FROM private_messages WHERE sender_uuid = ? OR receiver_uuid = ? "
                            + "ORDER BY id DESC LIMIT ?")) {
                ps.setString(1, viewer);
                ps.setString(2, viewer);
                ps.setInt(3, Math.max(limit * 10, 200));
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        UUID sUuid = UUID.fromString(rs.getString("sender_uuid"));
                        UUID rUuid = UUID.fromString(rs.getString("receiver_uuid"));
                        boolean outgoing = sUuid.equals(viewerUuid);
                        UUID peerUuid = outgoing ? rUuid : sUuid;
                        if (dialogs.containsKey(peerUuid)) continue;

                        String peerName = outgoing ? rs.getString("receiver_name") : rs.getString("sender_name");
                        rs.getLong("voice_id");
                        boolean isVoice = !rs.wasNull();
                        String preview = isVoice ? "Голосовое сообщение" : rs.getString("body");
                        if (outgoing && !isVoice) preview = "Вы: " + preview;
                        dialogs.put(peerUuid, new DialogSummary(
                                peerUuid, peerName, preview, rs.getLong("created_at"),
                                unreadBySender.getOrDefault(peerUuid, 0)));
                        if (dialogs.size() >= limit) break;
                    }
                }
            }
            return new ArrayList<>(dialogs.values());
        });
    }

    public CompletableFuture<List<SavedMessage>> loadHistory(UUID viewerUuid, UUID peerUuid, long beforeId, int limit) {
        String v = viewerUuid.toString();
        String p = peerUuid.toString();
        String dKey = "pm:" + p;
        return store.submitRead(c -> {
            long clearedBefore = getClearedBeforeId(c, v, dKey);
            List<SavedMessage> list = new ArrayList<>();
            String sql = beforeId > 0
                    ? "SELECT pm.id, pm.sender_uuid, pm.sender_name, pm.receiver_uuid, pm.receiver_name, "
                            + "pm.body, pm.voice_id, COALESCE(vn.duration_ms, 0) AS dur, pm.created_at, pm.read_at "
                            + "FROM private_messages pm LEFT JOIN voice_notes vn ON pm.voice_id = vn.id "
                             + "WHERE " + PRIVATE_DIALOG_FILTER + " AND pm.id > ? AND pm.id < ? "
                            + "AND NOT EXISTS (SELECT 1 FROM messenger_hidden_messages h WHERE h.viewer_uuid = ? AND h.chat_kind = 'pm' AND h.message_id = pm.id) "
                            + "ORDER BY pm.id DESC LIMIT ?"
                    : "SELECT pm.id, pm.sender_uuid, pm.sender_name, pm.receiver_uuid, pm.receiver_name, "
                            + "pm.body, pm.voice_id, COALESCE(vn.duration_ms, 0) AS dur, pm.created_at, pm.read_at "
                            + "FROM private_messages pm LEFT JOIN voice_notes vn ON pm.voice_id = vn.id "
                             + "WHERE " + PRIVATE_DIALOG_FILTER + " AND pm.id > ? "
                            + "AND NOT EXISTS (SELECT 1 FROM messenger_hidden_messages h WHERE h.viewer_uuid = ? AND h.chat_kind = 'pm' AND h.message_id = pm.id) "
                            + "ORDER BY pm.id DESC LIMIT ?";
            try (var ps = c.prepareStatement(sql)) {
                int idx = bindPrivateDialog(ps, 1, v, p);
                ps.setLong(idx++, clearedBefore);
                if (beforeId > 0) ps.setLong(idx++, beforeId);
                ps.setString(idx++, v);
                ps.setInt(idx, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long vIdRaw = rs.getLong("voice_id");
                        Long vId = rs.wasNull() ? null : vIdRaw;
                        long rAtRaw = rs.getLong("read_at");
                        Long rAt = rs.wasNull() ? null : rAtRaw;
                        list.add(new SavedMessage(
                                rs.getLong("id"),
                                UUID.fromString(rs.getString("sender_uuid")),
                                rs.getString("sender_name"),
                                UUID.fromString(rs.getString("receiver_uuid")),
                                rs.getString("receiver_name"),
                                rs.getString("body"),
                                vId,
                                rs.getInt("dur"),
                                rs.getLong("created_at"),
                                rAt));
                    }
                }
            }
            Collections.reverse(list);
            return list;
        });
    }

    public CompletableFuture<Integer> markDialogRead(UUID readerUuid, UUID peerUuid) {
        return store.submit(c -> {
            long now = Instant.now().toEpochMilli();
            try (var ps = c.prepareStatement(
                    "UPDATE private_messages SET read_at = ? "
                            + "WHERE receiver_uuid = ? AND sender_uuid = ? AND read_at IS NULL")) {
                ps.setLong(1, now);
                ps.setString(2, readerUuid.toString());
                ps.setString(3, peerUuid.toString());
                return ps.executeUpdate();
            }
        });
    }

    public CompletableFuture<Integer> countTotalUnread(UUID receiverUuid) {
        return store.submitRead(c -> {
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM private_messages WHERE receiver_uuid = ? AND read_at IS NULL")) {
                ps.setString(1, receiverUuid.toString());
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    @Override
    public CompletableFuture<KnownPlayer> findKnownPlayer(UUID uuid) {
        return store.submitRead(c -> {
            try (var ps = c.prepareStatement("SELECT last_known_name FROM player_settings WHERE player_uuid = ?")) {
                ps.setString(1, uuid.toString());
                try (var rows = ps.executeQuery()) { return rows.next() ? new KnownPlayer(uuid, rows.getString(1)) : null; }
            }
        });
    }

    @Override
    public CompletableFuture<Void> rememberPlayer(UUID uuid, String name) {
        return store.submit(c -> { upsertKnownPlayer(c, uuid, name, Instant.now().toEpochMilli()); return null; });
    }

    @Override
    public CompletableFuture<KnownPlayer> findKnownPlayer(String name) {
        return store.submitRead(c -> {
            try (var ps = c.prepareStatement(
                    "SELECT player_uuid, last_known_name FROM player_settings "
                            + "WHERE " + SqlDialect.of(c).caseInsensitiveNameEquals() + " ORDER BY updated_at DESC LIMIT 1")) {
                ps.setString(1, name);
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? new KnownPlayer(UUID.fromString(rs.getString(1)), rs.getString(2)) : null;
                }
            }
        });
    }

    public CompletableFuture<List<KnownPlayer>> searchKnownPlayers(String query, UUID excludeUuid, int limit) {
        return store.submitRead(c -> {
            List<KnownPlayer> result = new ArrayList<>();
            String pattern = "%" + (query == null ? "" : query.trim().toLowerCase(Locale.ROOT)) + "%";
            try (var ps = c.prepareStatement(
                    "SELECT player_uuid, last_known_name FROM player_settings "
                            + "WHERE player_uuid <> ? AND lower(last_known_name) LIKE ? "
                            + "ORDER BY updated_at DESC LIMIT ?")) {
                ps.setString(1, excludeUuid.toString());
                ps.setString(2, pattern);
                ps.setInt(3, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(new KnownPlayer(
                                UUID.fromString(rs.getString("player_uuid")),
                                rs.getString("last_known_name")));
                    }
                }
            }
            return result;
        });
    }

    public CompletableFuture<Void> setPmEnabled(UUID playerUuid, String name, boolean enabled) {
        return store.submit(c -> {
            long now = Instant.now().toEpochMilli();
            try (var ps = c.prepareStatement(
                    "INSERT INTO player_settings(player_uuid, last_known_name, private_messages_enabled, updated_at) "
                            + "VALUES(?,?,?,?) "
                            + SqlDialect.of(c).upsert("player_uuid", "last_known_name", "private_messages_enabled", "updated_at"))) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, name);
                ps.setInt(3, enabled ? 1 : 0);
                ps.setLong(4, now);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Map<UUID, Boolean>> loadPmSettings() {
        return store.submitRead(c -> {
            Map<UUID, Boolean> map = new HashMap<>();
            try (var ps = c.prepareStatement("SELECT player_uuid, private_messages_enabled FROM player_settings");
                 var rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(UUID.fromString(rs.getString("player_uuid")),
                            rs.getInt("private_messages_enabled") != 0);
                }
            }
            return map;
        });
    }

    public CompletableFuture<Long> saveVoiceNote(UUID ownerUuid, String fileName, int durationMs, int sizeBytes) {
        return store.submit(c -> {
            long now = Instant.now().toEpochMilli();
            try (var ps = c.prepareStatement(
                    "INSERT INTO voice_notes(owner_uuid, file_name, duration_ms, size_bytes, created_at) VALUES(?,?,?,?,?)")) {
                ps.setString(1, ownerUuid.toString());
                ps.setString(2, fileName);
                ps.setInt(3, durationMs);
                ps.setInt(4, sizeBytes);
                ps.setLong(5, now);
                ps.executeUpdate();
            }
            try (var idStmt = c.createStatement();
                 var keys = idStmt.executeQuery(SqlDialect.of(c).lastInsertIdQuery())) {
                if (!keys.next()) throw new SQLException("Не получен ID голосовой записи");
                return keys.getLong(1);
            }
        });
    }

    public CompletableFuture<VoiceMeta> getAuthorizedVoiceNote(long voiceId, UUID requesterUuid) {
        String req = requesterUuid.toString();
        return store.submitRead(c -> {
            try (var ps = c.prepareStatement(
                    "SELECT vn.id, vn.file_name, vn.duration_ms, cm.channel_type FROM voice_notes vn "
                            + "LEFT JOIN channel_messages cm ON cm.voice_id = vn.id "
                            + "WHERE vn.id = ? AND (EXISTS (SELECT 1 FROM private_messages pm "
                            + "WHERE pm.voice_id = vn.id AND (pm.sender_uuid = ? OR pm.receiver_uuid = ?)) "
                            + "OR (cm.id IS NOT NULL AND EXISTS (SELECT 1 FROM channel_message_visibility vis "
                            + "WHERE vis.message_id = cm.id AND vis.viewer_uuid = ?) "
                            + "AND (cm.channel_type <> 'group' OR EXISTS (SELECT 1 FROM chat_group_members gm "
                            + "WHERE gm.group_id = " + SqlDialect.of(c).channelGroupId() + " AND gm.player_uuid = ?)))) LIMIT 1")) {
                ps.setLong(1, voiceId);
                ps.setString(2, req);
                ps.setString(3, req);
                ps.setString(4, req);
                ps.setString(5, req);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    return new VoiceMeta(rs.getLong("id"), rs.getString("file_name"),
                            rs.getInt("duration_ms"), rs.getString("channel_type"));
                }
            }
        });
    }

    private static void upsertKnownPlayer(Connection c, UUID uuid, String name, long now) throws SQLException {
        try (var ps = c.prepareStatement(
                "INSERT INTO player_settings(player_uuid, last_known_name, updated_at) VALUES(?,?,?) "
                        + SqlDialect.of(c).upsert("player_uuid", "last_known_name", "updated_at"))) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.setLong(3, now);
            ps.executeUpdate();
        }
    }

    public CompletableFuture<ChannelMessage> saveChannelMessage(
            String channelType, String channelKey, String subType,
            UUID senderUuid, String senderName, String body, List<UUID> viewers) {
        return saveChannelMessage(channelType, channelKey, subType, senderUuid, senderName,
                body, null, 0, viewers);
    }

    public CompletableFuture<ChannelMessage> saveChannelMessage(
            String channelType, String channelKey, String subType,
            UUID senderUuid, String senderName, String body, Long voiceId, int voiceDurationMs,
            List<UUID> viewers) {
        return saveChannel(channelType, channelKey, subType, senderUuid, senderName, body, voiceId, voiceDurationMs, viewers)
                .thenApply(saved -> saved == null ? null : saved.message());
    }

    @Override
    public CompletableFuture<SavedChannelVoice> saveChannelVoice(
            String channelType, String channelKey, String subType, UUID senderUuid, String senderName,
            long voiceId, int voiceDurationMs, List<UUID> viewers) {
        return saveChannel(channelType, channelKey, subType, senderUuid, senderName, "Voice message", voiceId, voiceDurationMs, viewers);
    }

    private CompletableFuture<SavedChannelVoice> saveChannel(
            String channelType, String channelKey, String subType, UUID senderUuid, String senderName,
            String body, Long voiceId, int voiceDurationMs, List<UUID> requestedViewers) {
        List<UUID> candidates = requestedViewers == null ? List.of() : List.copyOf(requestedViewers);
        boolean audienceScoped = requestedViewers != null;
        return store.submit(c -> {
            c.setAutoCommit(false);
            try {
                List<UUID> viewers = candidates;
                if (voiceId != null && "group".equals(channelType)) {
                    var members = new HashSet<UUID>();
                    try (var ps = c.prepareStatement("SELECT gm.player_uuid FROM chat_group_members gm "
                            + "JOIN chat_groups g ON g.id = gm.group_id WHERE g.id = ? AND g.voice_enabled = 1")) {
                        ps.setLong(1, Long.parseLong(channelKey));
                        try (var rows = ps.executeQuery()) {
                            while (rows.next()) members.add(UUID.fromString(rows.getString(1)));
                        }
                    }
                    if (!members.contains(senderUuid)) {
                        c.rollback();
                        return null;
                    }
                    viewers = candidates.stream().filter(members::contains).toList();
                }
                ChannelMessage message = insertChannelMessage(c, channelType, channelKey, subType, senderUuid,
                        senderName, body, voiceId, voiceDurationMs, viewers, audienceScoped);
                c.commit();
                return new SavedChannelVoice(message, viewers);
            } catch (Exception failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            } finally {
                c.setAutoCommit(true);
            }
        });
    }

    private static ChannelMessage insertChannelMessage(Connection c, String channelType, String channelKey, String subType,
                                                       UUID senderUuid, String senderName, String body, Long voiceId,
                                                       int voiceDurationMs, List<UUID> viewers, boolean audienceScoped) throws SQLException {
        long now = Instant.now().toEpochMilli();
        try (var ps = c.prepareStatement(
                "INSERT INTO channel_messages(channel_type, channel_key, sub_type, sender_uuid, sender_name, body, voice_id, created_at, audience_scoped) "
                        + "VALUES(?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, channelType);
            ps.setString(2, channelKey);
            ps.setString(3, subType);
            ps.setString(4, senderUuid.toString());
            ps.setString(5, senderName);
            ps.setString(6, body);
            if (voiceId != null) ps.setLong(7, voiceId);
            else ps.setNull(7, java.sql.Types.BIGINT);
            ps.setLong(8, now);
            ps.setBoolean(9, audienceScoped);
            ps.executeUpdate();
        }
        long id;
        try (var idStmt = c.createStatement();
             var keys = idStmt.executeQuery(SqlDialect.of(c).lastInsertIdQuery())) {
            if (!keys.next()) throw new SQLException("Не получен ID сообщения канала");
            id = keys.getLong(1);
        }
        if (!viewers.isEmpty()) {
            try (var vps = c.prepareStatement(
                    "INSERT INTO channel_message_visibility(message_id, viewer_uuid) VALUES(?,?)"
                            + SqlDialect.of(c).ignoreDuplicate("message_id"))) {
                for (UUID viewer : viewers) {
                    vps.setLong(1, id);
                    vps.setString(2, viewer.toString());
                    vps.addBatch();
                }
                vps.executeBatch();
            }
        }
        String dKey = "group".equals(channelType) ? "group:" + channelKey : channelType;
        try (var ups = c.prepareStatement(
                "UPDATE messenger_dialog_state SET hidden = 0 WHERE dialog_key = ? AND hidden = 1 "
                        + "AND EXISTS (SELECT 1 FROM channel_messages cm WHERE cm.id = ? AND "
                        + channelAudienceSql(c, "messenger_dialog_state.viewer_uuid") + ")")) {
            ups.setString(1, dKey);
            ups.setLong(2, id);
            ups.executeUpdate();
        }
        return new ChannelMessage(id, channelType, channelKey, subType, senderUuid, senderName,
                body, voiceId, voiceDurationMs, now);
    }

    @Override public CompletableFuture<List<ChannelMessage>> loadChannelHistory(
            UUID viewerUuid, String dialogId, long beforeId, int limit, Set<String> allowedSubTypes) {
        String v = viewerUuid.toString();
        Set<String> subTypes = allowedSubTypes == null ? null : Set.copyOf(allowedSubTypes);
        return store.submitRead(c -> {
            long clearedBefore = getClearedBeforeId(c, v, dialogId);
            String sql = "SELECT cm.id, cm.channel_type, cm.channel_key, cm.sub_type, cm.sender_uuid, cm.sender_name, "
                    + "cm.body, cm.voice_id, COALESCE(vn.duration_ms, 0) AS voice_duration_ms, cm.created_at "
                    + "FROM channel_messages cm LEFT JOIN voice_notes vn ON vn.id = cm.voice_id "
                    + channelFilterSql(c, subTypes) + "AND cm.id > ? " + (beforeId > 0 ? "AND cm.id < ? " : "")
                    + "ORDER BY cm.id DESC LIMIT ?";

            List<ChannelMessage> list = new ArrayList<>();
            try (var ps = c.prepareStatement(sql)) {
                int idx = bindChannelFilter(ps, 1, v, dialogId, subTypes);
                ps.setLong(idx++, clearedBefore);
                if (beforeId > 0) {
                    ps.setLong(idx++, beforeId);
                }
                ps.setInt(idx, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long voiceId = rs.getLong("voice_id");
                        Long voiceIdOrNull = rs.wasNull() ? null : voiceId;
                        list.add(new ChannelMessage(
                                rs.getLong("id"),
                                rs.getString("channel_type"),
                                rs.getString("channel_key"),
                                rs.getString("sub_type"),
                                UUID.fromString(rs.getString("sender_uuid")),
                                rs.getString("sender_name"),
                                rs.getString("body"),
                                voiceIdOrNull,
                                rs.getInt("voice_duration_ms"),
                                rs.getLong("created_at")
                        ));
                    }
                }
            }
            Collections.reverse(list);
            return list;
        });
    }

    @Override public CompletableFuture<ChannelDialogSummary> loadChannelDialogSummary(
            UUID viewerUuid, String dialogId, Set<String> allowedSubTypes) {
        String v = viewerUuid.toString();
        Set<String> subTypes = allowedSubTypes == null ? null : Set.copyOf(allowedSubTypes);
        return store.submitRead(c -> {
            long clearedBefore = 0;
            boolean hidden = false;
            long lastReadId = 0;
            try (var ps = c.prepareStatement(
                    "SELECT cleared_before_id, hidden, last_read_id FROM messenger_dialog_state "
                            + "WHERE viewer_uuid = ? AND dialog_key = ?")) {
                ps.setString(1, v);
                ps.setString(2, dialogId);
                try (var rs = ps.executeQuery()) {
                    if (rs.next()) {
                        clearedBefore = rs.getLong("cleared_before_id");
                        hidden = rs.getInt("hidden") != 0;
                        lastReadId = rs.getLong("last_read_id");
                    }
                }
            }
            String filter = channelFilterSql(c, subTypes) + "AND cm.id > ? ";
            String lastSql = "SELECT cm.sub_type, cm.sender_name, cm.body, cm.voice_id, cm.created_at "
                    + "FROM channel_messages cm " + filter + "ORDER BY cm.id DESC LIMIT 1";
            String preview = "";
            long lastAt = 0;
            try (var ps = c.prepareStatement(lastSql)) {
                ps.setLong(bindChannelFilter(ps, 1, v, dialogId, subTypes), clearedBefore);
                try (var rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String prefix = "local".equals(rs.getString("sub_type")) ? "[Л] "
                                : ("global".equals(rs.getString("sub_type")) ? "[Г] " : "");
                        rs.getLong("voice_id");
                        boolean voice = !rs.wasNull();
                        preview = voice ? "Голосовое сообщение"
                                : prefix + rs.getString("sender_name") + ": " + rs.getString("body");
                        lastAt = rs.getLong("created_at");
                    }
                }
            }
            String unreadSql = "SELECT COUNT(*) FROM channel_messages cm " + filter;
            int unread = 0;
            try (var ps = c.prepareStatement(unreadSql)) {
                ps.setLong(bindChannelFilter(ps, 1, v, dialogId, subTypes), Math.max(clearedBefore, lastReadId));
                try (var rs = ps.executeQuery()) {
                    if (rs.next()) unread = rs.getInt(1);
                }
            }
            return new ChannelDialogSummary(dialogId, preview, lastAt, unread, hidden);
        });
    }

    @Override public CompletableFuture<Void> markChannelRead(UUID viewerUuid, String dialogId, Set<String> allowedSubTypes) {
        if (!isChannelDialog(dialogId) || !isCanonicalDialog(dialogId) || !allowsChannelState(dialogId, allowedSubTypes)) {
            return CompletableFuture.completedFuture(null);
        }
        String v = viewerUuid.toString();
        Set<String> subTypes = allowedSubTypes == null ? null : Set.copyOf(allowedSubTypes);
        return store.submit(c -> {
            long maxId = newestVisibleChannelMessageId(c, v, dialogId, subTypes);
            if (maxId == 0 || maxId <= getClearedBeforeId(c, v, dialogId)) return null;
            try (var ps = c.prepareStatement(
                    "INSERT INTO messenger_dialog_state(viewer_uuid, dialog_key, last_read_id) VALUES(?,?,?) "
                            + SqlDialect.of(c).dialogReadUpsert())) {
                ps.setString(1, v);
                ps.setString(2, dialogId);
                ps.setLong(3, maxId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    @Override public CompletableFuture<Void> hideMessageForMe(
            UUID viewerUuid, String dialogId, long messageId, Set<String> allowedSubTypes) {
        boolean channel = isChannelDialog(dialogId);
        if (messageId <= 0 || !isCanonicalDialog(dialogId) || (channel && !allowsChannelState(dialogId, allowedSubTypes))) {
            return CompletableFuture.completedFuture(null);
        }
        String v = viewerUuid.toString();
        Set<String> subTypes = allowedSubTypes == null ? null : Set.copyOf(allowedSubTypes);
        return store.submit(c -> {
            String insert = "INSERT INTO messenger_hidden_messages(viewer_uuid, chat_kind, message_id) ";
            long clearedBefore = getClearedBeforeId(c, v, channel ? dialogId : "pm:" + dialogId);
            if (messageId <= clearedBefore) return null;
            if (channel) {
                try (var ps = c.prepareStatement(insert + "SELECT ?, 'channel', cm.id FROM channel_messages cm "
                        + channelFilterSql(c, subTypes) + "AND cm.id = ?"
                        + SqlDialect.of(c).ignoreDuplicate("message_id"))) {
                    ps.setString(1, v);
                    ps.setLong(bindChannelFilter(ps, 2, v, dialogId, subTypes), messageId);
                    ps.executeUpdate();
                }
            } else {
                try (var ps = c.prepareStatement(insert + "SELECT ?, 'pm', pm.id FROM private_messages pm "
                        + "WHERE " + PRIVATE_DIALOG_FILTER + " AND pm.id = ?"
                        + SqlDialect.of(c).ignoreDuplicate("message_id"))) {
                    ps.setString(1, v);
                    ps.setLong(bindPrivateDialog(ps, 2, v, dialogId), messageId);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    public CompletableFuture<UUID> deletePrivateMessageForAll(UUID actorUuid, long messageId) {
        String actor = actorUuid.toString();
        return store.submit(c -> {
            UUID peer = null;
            try (var ps = c.prepareStatement(
                    "SELECT sender_uuid, receiver_uuid FROM private_messages WHERE id = ?")) {
                ps.setLong(1, messageId);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    if (!actor.equals(rs.getString("sender_uuid"))) return null;
                    peer = UUID.fromString(rs.getString("receiver_uuid"));
                }
            }
            try (var del = c.prepareStatement("DELETE FROM private_messages WHERE id = ? AND sender_uuid = ?")) {
                del.setLong(1, messageId);
                del.setString(2, actor);
                del.executeUpdate();
            }
            return peer;
        });
    }

    @Override public CompletableFuture<Void> clearOrDeleteDialog(
            UUID viewerUuid, String dialogId, boolean hide, Set<String> allowedSubTypes) {
        boolean channel = isChannelDialog(dialogId);
        if (!isCanonicalDialog(dialogId) || (channel && !allowsChannelState(dialogId, allowedSubTypes))) {
            return CompletableFuture.completedFuture(null);
        }
        String v = viewerUuid.toString();
        String dKey = channel ? dialogId : "pm:" + dialogId;
        Set<String> subTypes = allowedSubTypes == null ? null : Set.copyOf(allowedSubTypes);
        return store.submit(c -> {
            long maxId;
            if (channel) {
                maxId = newestVisibleChannelMessageId(c, v, dialogId, subTypes);
                // Members may hide an empty group. Clearing it has no effect until there is visible history.
                if (maxId == 0 && (!hide || (!DialogOrder.pinned(dialogId) && !isGroupMember(c, v, dialogId)))) {
                    return null;
                }
            } else {
                try (var ps = c.prepareStatement(
                        "SELECT COALESCE(MAX(pm.id), 0) FROM private_messages pm WHERE " + PRIVATE_DIALOG_FILTER)) {
                    bindPrivateDialog(ps, 1, v, dialogId);
                    try (var rs = ps.executeQuery()) {
                        if (!rs.next() || (maxId = rs.getLong(1)) == 0) return null;
                    }
                }
            }
            try (var ps = c.prepareStatement(
                    "INSERT INTO messenger_dialog_state(viewer_uuid, dialog_key, cleared_before_id, hidden, last_read_id) "
                            + "VALUES(?,?,?,?,?) "
                            + SqlDialect.of(c).dialogClearUpsert())) {
                ps.setString(1, v);
                ps.setString(2, dKey);
                ps.setLong(3, maxId);
                ps.setInt(4, hide ? 1 : 0);
                ps.setLong(5, maxId);
                ps.setInt(6, hide ? 1 : 0);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public static boolean isChannelDialog(String dialogId) {
        return DialogOrder.isChannelDialog(dialogId);
    }

    private static boolean isCanonicalDialog(String dialogId) {
        if (dialogId == null) return false;
        if (DialogOrder.pinned(dialogId)) return true;
        try {
            if (isChannelDialog(dialogId)) {
                String key = dialogChannelKey(dialogId);
                long groupId = Long.parseLong(key);
                return groupId > 0 && Long.toString(groupId).equals(key);
            }
            return dialogId.length() == 36 && UUID.fromString(dialogId).toString().equals(dialogId);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean allowsChannelState(String dialogId, Set<String> allowedSubTypes) {
        if (allowedSubTypes == null) return true;
        return switch (dialogId) {
            case "admin" -> allowedSubTypes.contains("admin");
            case "general" -> allowedSubTypes.stream().anyMatch(type -> !"admin".equals(type));
            default -> !allowedSubTypes.isEmpty();
        };
    }

    private static boolean isGroupMember(Connection c, String viewer, String dialogId) throws SQLException {
        try (var ps = c.prepareStatement("SELECT 1 FROM chat_group_members WHERE group_id = ? AND player_uuid = ?")) {
            ps.setLong(1, Long.parseLong(dialogChannelKey(dialogId)));
            ps.setString(2, viewer);
            try (var rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static int bindPrivateDialog(PreparedStatement ps, int index, String viewer, String peer) throws SQLException {
        ps.setString(index++, viewer);
        ps.setString(index++, peer);
        ps.setString(index++, peer);
        ps.setString(index++, viewer);
        return index;
    }

    private static String dialogChannelType(String dialogId) {
        if ("general".equals(dialogId)) return "general";
        if ("admin".equals(dialogId)) return "admin";
        return "group";
    }

    private static String dialogChannelKey(String dialogId) {
        if ("general".equals(dialogId) || "admin".equals(dialogId)) return dialogId;
        return dialogId.substring("group:".length());
    }

    private static String channelAudienceSql(Connection c, String viewer) throws SQLException {
        return "((cm.audience_scoped = 0 AND cm.voice_id IS NULL AND (cm.channel_type <> 'general' OR cm.sub_type = 'global')) "
                + "OR EXISTS (SELECT 1 FROM channel_message_visibility vis WHERE vis.message_id = cm.id AND vis.viewer_uuid = " + viewer + ")) "
                + "AND (cm.channel_type <> 'group' OR EXISTS (SELECT 1 FROM chat_group_members gm "
                + "WHERE gm.group_id = " + SqlDialect.of(c).channelGroupId() + " AND gm.player_uuid = " + viewer + ")) ";
    }

    private static String channelFilterSql(Connection c, Set<String> allowedSubTypes) throws SQLException {
        String filter = "WHERE cm.channel_type = ? AND cm.channel_key = ? AND " + channelAudienceSql(c, "?")
                + "AND NOT EXISTS (SELECT 1 FROM messenger_hidden_messages h "
                + "WHERE h.viewer_uuid = ? AND h.chat_kind = 'channel' AND h.message_id = cm.id) ";
        if (allowedSubTypes == null) return filter;
        if (allowedSubTypes.isEmpty()) return filter + "AND 0 ";
        return filter + "AND cm.sub_type IN (" + String.join(",", Collections.nCopies(allowedSubTypes.size(), "?")) + ") ";
    }

    private static int bindChannelFilter(PreparedStatement ps, int index, String viewer, String dialog,
                                         Set<String> allowedSubTypes) throws SQLException {
        ps.setString(index++, dialogChannelType(dialog));
        ps.setString(index++, dialogChannelKey(dialog));
        ps.setString(index++, viewer);
        ps.setString(index++, viewer);
        ps.setString(index++, viewer);
        if (allowedSubTypes != null) {
            for (String subType : allowedSubTypes) ps.setString(index++, subType);
        }
        return index;
    }

    private static long newestVisibleChannelMessageId(Connection c, String viewer, String dialog,
                                                      Set<String> allowedSubTypes) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COALESCE(MAX(cm.id), 0) FROM channel_messages cm "
                + channelFilterSql(c, allowedSubTypes))) {
            bindChannelFilter(ps, 1, viewer, dialog, allowedSubTypes);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static long getClearedBeforeId(Connection c, String viewerUuid, String dialogKey) throws SQLException {
        try (var ps = c.prepareStatement(
                "SELECT cleared_before_id FROM messenger_dialog_state WHERE viewer_uuid = ? AND dialog_key = ?")) {
            ps.setString(1, viewerUuid);
            ps.setString(2, dialogKey);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }
}
