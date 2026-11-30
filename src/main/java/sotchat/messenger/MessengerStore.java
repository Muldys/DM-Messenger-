package sotchat.messenger;

import sotchat.database.SqliteStore;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Persistence layer for private messages, dialogs, unread counts, and /msgt settings.
 */
public final class MessengerStore {
    private final SqliteStore store;

    public record SavedMessage(
            long id,
            UUID senderUuid,
            String senderName,
            UUID receiverUuid,
            String receiverName,
            String body,
            Long voiceId,
            int voiceDurationMs,
            long createdAt,
            Long readAt
    ) {
    }

    public record VoiceMeta(long id, String fileName, int durationMs) {
    }

    public record DialogSummary(
            UUID peerUuid,
            String peerName,
            String lastPreview,
            long lastMessageAt,
            int unreadCount
    ) {
    }

    public record KnownPlayer(UUID uuid, String name) {
    }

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
                     var keys = idStmt.executeQuery("SELECT last_insert_rowid()")) {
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
        return store.submit(c -> {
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
                    "SELECT id, sender_uuid, sender_name, receiver_uuid, receiver_name, body, voice_id, created_at "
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
        return store.submit(c -> {
            List<SavedMessage> list = new ArrayList<>();
            String sql = beforeId > 0
                    ? "SELECT pm.id, pm.sender_uuid, pm.sender_name, pm.receiver_uuid, pm.receiver_name, "
                            + "pm.body, pm.voice_id, COALESCE(vn.duration_ms, 0) AS dur, pm.created_at, pm.read_at "
                            + "FROM private_messages pm LEFT JOIN voice_notes vn ON pm.voice_id = vn.id "
                            + "WHERE ((pm.sender_uuid = ? AND pm.receiver_uuid = ?) "
                            + "OR (pm.sender_uuid = ? AND pm.receiver_uuid = ?)) AND pm.id < ? ORDER BY pm.id DESC LIMIT ?"
                    : "SELECT pm.id, pm.sender_uuid, pm.sender_name, pm.receiver_uuid, pm.receiver_name, "
                            + "pm.body, pm.voice_id, COALESCE(vn.duration_ms, 0) AS dur, pm.created_at, pm.read_at "
                            + "FROM private_messages pm LEFT JOIN voice_notes vn ON pm.voice_id = vn.id "
                            + "WHERE ((pm.sender_uuid = ? AND pm.receiver_uuid = ?) "
                            + "OR (pm.sender_uuid = ? AND pm.receiver_uuid = ?)) ORDER BY pm.id DESC LIMIT ?";
            try (var ps = c.prepareStatement(sql)) {
                ps.setString(1, v);
                ps.setString(2, p);
                ps.setString(3, p);
                ps.setString(4, v);
                int idx = 5;
                if (beforeId > 0) ps.setLong(idx++, beforeId);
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
        return store.submit(c -> {
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM private_messages WHERE receiver_uuid = ? AND read_at IS NULL")) {
                ps.setString(1, receiverUuid.toString());
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public CompletableFuture<List<KnownPlayer>> searchKnownPlayers(String query, UUID excludeUuid, int limit) {
        return store.submit(c -> {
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
                            + "ON CONFLICT(player_uuid) DO UPDATE SET "
                            + "last_known_name = excluded.last_known_name, "
                            + "private_messages_enabled = excluded.private_messages_enabled, "
                            + "updated_at = excluded.updated_at")) {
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
        return store.submit(c -> {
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
                 var keys = idStmt.executeQuery("SELECT last_insert_rowid()")) {
                if (!keys.next()) throw new SQLException("Не получен ID голосовой записи");
                return keys.getLong(1);
            }
        });
    }

    public CompletableFuture<VoiceMeta> getAuthorizedVoiceNote(long voiceId, UUID requesterUuid) {
        String req = requesterUuid.toString();
        return store.submit(c -> {
            try (var ps = c.prepareStatement(
                    "SELECT vn.id, vn.file_name, vn.duration_ms FROM voice_notes vn "
                            + "JOIN private_messages pm ON pm.voice_id = vn.id "
                            + "WHERE vn.id = ? AND (pm.sender_uuid = ? OR pm.receiver_uuid = ?) LIMIT 1")) {
                ps.setLong(1, voiceId);
                ps.setString(2, req);
                ps.setString(3, req);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    return new VoiceMeta(rs.getLong("id"), rs.getString("file_name"), rs.getInt("duration_ms"));
                }
            }
        });
    }

    private static void upsertKnownPlayer(Connection c, UUID uuid, String name, long now) throws SQLException {
        try (var ps = c.prepareStatement(
                "INSERT INTO player_settings(player_uuid, last_known_name, updated_at) VALUES(?,?,?) "
                        + "ON CONFLICT(player_uuid) DO UPDATE SET "
                        + "last_known_name = excluded.last_known_name, updated_at = excluded.updated_at")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.setLong(3, now);
            ps.executeUpdate();
        }
    }
}
