package dmmessenger.groups;

import dmmessenger.database.SqliteStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Persistence and validation logic for user-created chat groups stored in SQLite.
 */
public final class GroupStore {
    public static final int MAX_GROUPS_PER_PLAYER = 5;
    public static final int MAX_NAME_LENGTH = 16;

    private static final SecureRandom RANDOM = new SecureRandom();
    private final SqliteStore store;

    public record GroupInfo(
            long id,
            String name,
            UUID ownerUuid,
            String ownerName,
            boolean hasPassword,
            int memberCount,
            boolean isMember,
            int chatColor
    ) {
    }

    public record GroupMember(UUID playerUuid, String playerName, long joinedAt, boolean moderator) {
    }

    public record GroupDetails(
            long id,
            String name,
            UUID ownerUuid,
            String ownerName,
            boolean hasPassword,
            boolean voiceEnabled,
            int chatColor,
            List<GroupMember> members
    ) {
        public boolean canManage(UUID player) {
            return ownerUuid.equals(player) || members.stream().anyMatch(m -> m.playerUuid().equals(player) && m.moderator());
        }
    }

    public record ActionResult(
            boolean ok,
            String message,
            GroupDetails details,
            List<UUID> affectedPlayers
    ) {
        public static ActionResult fail(String message) {
            return new ActionResult(false, message, null, List.of());
        }

        public static ActionResult success(String message, GroupDetails details, List<UUID> affectedPlayers) {
            return new ActionResult(true, message, details, affectedPlayers);
        }
    }

    public GroupStore(SqliteStore store) {
        this.store = store;
    }

    public CompletableFuture<List<GroupInfo>> listPlayerGroups(UUID playerUuid) {
        return store.submit(c -> queryGroups(c, playerUuid, null, true, Integer.MAX_VALUE));
    }

    public CompletableFuture<List<GroupInfo>> searchGroups(UUID viewerUuid, String query, int limit) {
        return store.submit(c -> queryGroups(c, viewerUuid, query, false, limit));
    }

    public CompletableFuture<GroupDetails> getGroupDetails(long groupId) {
        return store.submit(c -> loadDetails(c, groupId));
    }

    public CompletableFuture<List<UUID>> getGroupMemberUuids(long groupId) {
        return store.submit(c -> loadMemberUuids(c, groupId));
    }

    public CompletableFuture<ActionResult> createGroup(
            UUID ownerUuid, String ownerName, String rawName, String rawPassword) {
        String name = normalizeName(rawName);
        if (name == null) {
            return CompletableFuture.completedFuture(
                    ActionResult.fail("Название группы обязательно и не должно превышать " + MAX_NAME_LENGTH + " символов."));
        }
        String passwordHash = isBlank(rawPassword) ? null : hashPassword(rawPassword);
        String plainName = GroupAppearance.plainName(name);
        String nameLower = plainName.toLowerCase(Locale.ROOT);

        return store.submit(c -> {
            if (countPlayerGroups(c, ownerUuid) >= MAX_GROUPS_PER_PLAYER) {
                return ActionResult.fail("Достигнут лимит групп (" + MAX_GROUPS_PER_PLAYER + "/" + MAX_GROUPS_PER_PLAYER + ").");
            }
            if (nameExists(c, nameLower, -1)) {
                return ActionResult.fail("Группа с названием «" + name + "» уже существует.");
            }
            long now = Instant.now().toEpochMilli();
            c.setAutoCommit(false);
            try {
                long groupId;
                try (var ins = c.prepareStatement(
                        "INSERT INTO chat_groups(name, name_lower, owner_uuid, owner_name, password_hash, created_at, display_name) "
                                + "VALUES(?,?,?,?,?,?,?)")) {
                    ins.setString(1, plainName);
                    ins.setString(2, nameLower);
                    ins.setString(3, ownerUuid.toString());
                    ins.setString(4, ownerName);
                    if (passwordHash != null) ins.setString(5, passwordHash);
                    else ins.setNull(5, java.sql.Types.VARCHAR);
                    ins.setLong(6, now);
                    ins.setString(7, name);
                    ins.executeUpdate();
                }
                try (var idStmt = c.createStatement();
                     var keys = idStmt.executeQuery("SELECT last_insert_rowid()")) {
                    if (!keys.next()) throw new SQLException("Не получен ID новой группы");
                    groupId = keys.getLong(1);
                }
                try (var mem = c.prepareStatement(
                        "INSERT INTO chat_group_members(group_id, player_uuid, player_name, joined_at) VALUES(?,?,?,?)")) {
                    mem.setLong(1, groupId);
                    mem.setString(2, ownerUuid.toString());
                    mem.setString(3, ownerName);
                    mem.setLong(4, now);
                    mem.executeUpdate();
                }
                c.commit();
                return ActionResult.success("Группа «" + name + "» создана.", loadDetails(c, groupId), List.of(ownerUuid));
            } catch (Exception e) {
                try { c.rollback(); } catch (SQLException rb) { e.addSuppressed(rb); }
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<ActionResult> joinGroup(
            long groupId, UUID playerUuid, String playerName, String rawPassword) {
        return joinGroup(groupId, playerUuid, playerName, rawPassword, false);
    }

    // Permission is checked by ServerRuntime before calling this privileged entry point.
    public CompletableFuture<ActionResult> adminJoinGroup(long groupId, UUID playerUuid, String playerName) {
        return joinGroup(groupId, playerUuid, playerName, "", true);
    }

    private CompletableFuture<ActionResult> joinGroup(
            long groupId, UUID playerUuid, String playerName, String rawPassword, boolean administrator) {
        return store.submit(c -> {
            if (isMember(c, groupId, playerUuid)) {
                return ActionResult.fail("Вы уже состоите в этой группе.");
            }
            if (!administrator && countPlayerGroups(c, playerUuid) >= MAX_GROUPS_PER_PLAYER) {
                return ActionResult.fail("Вы уже состоите в максимуме групп (" + MAX_GROUPS_PER_PLAYER + "/" + MAX_GROUPS_PER_PLAYER + ").");
            }
            String storedHash;
            String groupName;
            try (var ps = c.prepareStatement("SELECT name, password_hash FROM chat_groups WHERE id = ?")) {
                ps.setLong(1, groupId);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return ActionResult.fail("Группа не найдена.");
                    groupName = rs.getString("name");
                    storedHash = rs.getString("password_hash");
                }
            }
            if (!administrator && storedHash != null && !verifyPassword(rawPassword, storedHash)) {
                return ActionResult.fail("Неверный пароль группы.");
            }
            try (var ins = c.prepareStatement(
                    "INSERT INTO chat_group_members(group_id, player_uuid, player_name, joined_at) VALUES(?,?,?,?)")) {
                ins.setLong(1, groupId);
                ins.setString(2, playerUuid.toString());
                ins.setString(3, playerName);
                ins.setLong(4, Instant.now().toEpochMilli());
                ins.executeUpdate();
            }
            return ActionResult.success("Вы вступили в группу «" + groupName + "».",
                    loadDetails(c, groupId), List.of(playerUuid));
        });
    }

    public CompletableFuture<ActionResult> leaveGroup(long groupId, UUID playerUuid) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!isMember(c, groupId, playerUuid)) return ActionResult.fail("Вы не состоите в этой группе.");
            if (details.ownerUuid().equals(playerUuid)) {
                return ActionResult.fail("Владелец не может выйти из группы. Передайте права или удалите группу.");
            }
            try (var del = c.prepareStatement("DELETE FROM chat_group_members WHERE group_id = ? AND player_uuid = ?")) {
                del.setLong(1, groupId);
                del.setString(2, playerUuid.toString());
                del.executeUpdate();
            }
            return ActionResult.success("Вы вышли из группы «" + details.name() + "».",
                    loadDetails(c, groupId), List.of(playerUuid));
        });
    }

    public CompletableFuture<ActionResult> renameGroup(long groupId, UUID actorUuid, String rawNewName) {
        String newName = normalizeName(rawNewName);
        if (newName == null) {
            return CompletableFuture.completedFuture(
                    ActionResult.fail("Название группы обязательно и не должно превышать " + MAX_NAME_LENGTH + " символов."));
        }
        String plainName = GroupAppearance.plainName(newName);
        String newLower = plainName.toLowerCase(Locale.ROOT);
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.canManage(actorUuid)) return ActionResult.fail("Только владелец или модератор может переименовать группу.");
            if (nameExists(c, newLower, groupId)) {
                return ActionResult.fail("Группа с названием «" + newName + "» уже существует.");
            }
            try (var upd = c.prepareStatement("UPDATE chat_groups SET name = ?, name_lower = ?, display_name = ? WHERE id = ?")) {
                upd.setString(1, plainName);
                upd.setString(2, newLower);
                upd.setString(3, newName);
                upd.setLong(4, groupId);
                upd.executeUpdate();
            }
            return ActionResult.success("Группа переименована в «" + newName + "».",
                    loadDetails(c, groupId), loadMemberUuids(c, groupId));
        });
    }

    public CompletableFuture<ActionResult> setChatColor(long groupId, UUID actorUuid, String rawColor) {
        Integer color = GroupAppearance.parseColor(rawColor);
        if (color == null) return CompletableFuture.completedFuture(ActionResult.fail("Укажите цвет в формате #RRGGBB."));
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.canManage(actorUuid)) return ActionResult.fail("Только владелец или модератор может менять цвет группы.");
            try (var update = c.prepareStatement("UPDATE chat_groups SET chat_color = ? WHERE id = ?")) {
                update.setInt(1, color);
                update.setLong(2, groupId);
                update.executeUpdate();
            }
            return ActionResult.success("Цвет группы обновлён.", loadDetails(c, groupId), loadMemberUuids(c, groupId));
        });
    }

    public CompletableFuture<ActionResult> setPassword(long groupId, UUID actorUuid, String rawNewPassword) {
        String hash = isBlank(rawNewPassword) ? null : hashPassword(rawNewPassword);
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.ownerUuid().equals(actorUuid)) return ActionResult.fail("Только владелец может менять пароль.");
            try (var upd = c.prepareStatement("UPDATE chat_groups SET password_hash = ? WHERE id = ?")) {
                if (hash != null) upd.setString(1, hash);
                else upd.setNull(1, java.sql.Types.VARCHAR);
                upd.setLong(2, groupId);
                upd.executeUpdate();
            }
            String msg = hash != null ? "Пароль группы обновлён." : "Пароль удалён: группа теперь открытая.";
            return ActionResult.success(msg, loadDetails(c, groupId), List.of(actorUuid));
        });
    }

    public CompletableFuture<ActionResult> setVoiceEnabled(long groupId, UUID actorUuid, boolean enabled) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Group not found.");
            if (!details.ownerUuid().equals(actorUuid)) return ActionResult.fail("Only the group owner can change voice settings.");
            try (var upd = c.prepareStatement("UPDATE chat_groups SET voice_enabled = ? WHERE id = ?")) {
                upd.setInt(1, enabled ? 1 : 0);
                upd.setLong(2, groupId);
                upd.executeUpdate();
            }
            return ActionResult.success(enabled ? "Voice messages enabled." : "Voice messages disabled.",
                    loadDetails(c, groupId), loadMemberUuids(c, groupId));
        });
    }

    public CompletableFuture<ActionResult> setModerator(long groupId, UUID actorUuid, UUID targetUuid, boolean moderator) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.ownerUuid().equals(actorUuid)) return ActionResult.fail("Только владелец может менять роли участников.");
            if (details.ownerUuid().equals(targetUuid)) return ActionResult.fail("Нельзя изменить роль владельца группы.");
            if (!isMember(c, groupId, targetUuid)) return ActionResult.fail("Игрок не состоит в этой группе.");
            try (var update = c.prepareStatement("UPDATE chat_group_members SET moderator = ? WHERE group_id = ? AND player_uuid = ?")) {
                update.setInt(1, moderator ? 1 : 0);
                update.setLong(2, groupId);
                update.setString(3, targetUuid.toString());
                update.executeUpdate();
            }
            return ActionResult.success(moderator ? "Участник повышен до модератора." : "Роль модератора снята.",
                    loadDetails(c, groupId), loadMemberUuids(c, groupId));
        });
    }

    public CompletableFuture<ActionResult> kickMember(long groupId, UUID actorUuid, UUID targetUuid) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.canManage(actorUuid)) return ActionResult.fail("Только владелец или модератор может исключать участников.");
            if (actorUuid.equals(targetUuid)) return ActionResult.fail("Нельзя исключить самого себя.");
            if (details.ownerUuid().equals(targetUuid)) return ActionResult.fail("Нельзя исключить владельца группы.");
            if (!details.ownerUuid().equals(actorUuid) && details.members().stream()
                    .anyMatch(m -> m.playerUuid().equals(targetUuid) && m.moderator())) {
                return ActionResult.fail("Модератор не может исключать других модераторов.");
            }
            if (!isMember(c, groupId, targetUuid)) return ActionResult.fail("Игрок не состоит в этой группе.");
            try (var del = c.prepareStatement("DELETE FROM chat_group_members WHERE group_id = ? AND player_uuid = ?")) {
                del.setLong(1, groupId);
                del.setString(2, targetUuid.toString());
                del.executeUpdate();
            }
            return ActionResult.success("Участник исключён из группы.",
                    loadDetails(c, groupId), List.of(targetUuid));
        });
    }

    public CompletableFuture<ActionResult> transferOwnership(long groupId, UUID actorUuid, UUID newOwnerUuid) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.ownerUuid().equals(actorUuid)) return ActionResult.fail("Только владелец может передать права.");
            if (actorUuid.equals(newOwnerUuid)) return ActionResult.fail("Вы уже владелец этой группы.");
            GroupMember targetMember = details.members().stream()
                    .filter(m -> m.playerUuid().equals(newOwnerUuid))
                    .findFirst().orElse(null);
            if (targetMember == null) return ActionResult.fail("Новый владелец должен состоять в группе.");
            try (var upd = c.prepareStatement("UPDATE chat_groups SET owner_uuid = ?, owner_name = ? WHERE id = ?")) {
                upd.setString(1, newOwnerUuid.toString());
                upd.setString(2, targetMember.playerName());
                upd.setLong(3, groupId);
                upd.executeUpdate();
            }
            return ActionResult.success("Права владельца переданы игроку " + targetMember.playerName() + ".",
                    loadDetails(c, groupId), List.of(actorUuid, newOwnerUuid));
        });
    }

    public CompletableFuture<ActionResult> deleteGroup(long groupId, UUID actorUuid) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            if (!details.ownerUuid().equals(actorUuid)) return ActionResult.fail("Только владелец может удалить группу.");
            List<UUID> members = loadMemberUuids(c, groupId);
            try (var del = c.prepareStatement("DELETE FROM chat_groups WHERE id = ?")) {
                del.setLong(1, groupId);
                del.executeUpdate();
            }
            return ActionResult.success("Группа «" + details.name() + "» удалена.", null, members);
        });
    }

    public CompletableFuture<ActionResult> adminDeleteGroup(long groupId) {
        return store.submit(c -> {
            GroupDetails details = loadDetails(c, groupId);
            if (details == null) return ActionResult.fail("Группа не найдена.");
            List<UUID> members = loadMemberUuids(c, groupId);
            try (var del = c.prepareStatement("DELETE FROM chat_groups WHERE id = ?")) {
                del.setLong(1, groupId);
                del.executeUpdate();
            }
            return ActionResult.success("Группа «" + details.name() + "» удалена администратором.", details, members);
        });
    }

    private List<GroupInfo> queryGroups(Connection c, UUID viewerUuid, String query, boolean onlyMember, int limit) throws SQLException {
        StringBuilder sql = new StringBuilder(
                "SELECT g.id, COALESCE(g.display_name, g.name) AS name, g.chat_color, g.owner_uuid, g.owner_name, (g.password_hash IS NOT NULL) AS has_pw, "
                        + "(SELECT COUNT(*) FROM chat_group_members m WHERE m.group_id = g.id) AS cnt, "
                        + "EXISTS(SELECT 1 FROM chat_group_members m2 WHERE m2.group_id = g.id AND m2.player_uuid = ?) AS is_mem "
                        + "FROM chat_groups g WHERE 1=1 ");
        if (onlyMember) {
            sql.append("AND EXISTS(SELECT 1 FROM chat_group_members m3 WHERE m3.group_id = g.id AND m3.player_uuid = ?) ");
        }
        if (query != null && !query.isBlank()) {
            sql.append("AND g.name_lower LIKE ? ");
        }
        sql.append("ORDER BY g.id ASC LIMIT ?");

        List<GroupInfo> list = new ArrayList<>();
        try (var ps = c.prepareStatement(sql.toString())) {
            int idx = 1;
            ps.setString(idx++, viewerUuid.toString());
            if (onlyMember) ps.setString(idx++, viewerUuid.toString());
            if (query != null && !query.isBlank()) {
                String plainQuery = GroupAppearance.plainName(query.trim()).toLowerCase(Locale.ROOT);
                ps.setString(idx++, "%" + plainQuery + "%");
            }
            ps.setInt(idx, limit);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new GroupInfo(
                            rs.getLong("id"),
                            rs.getString("name"),
                            UUID.fromString(rs.getString("owner_uuid")),
                            rs.getString("owner_name"),
                            rs.getInt("has_pw") != 0,
                            rs.getInt("cnt"),
                            rs.getInt("is_mem") != 0,
                            rs.getInt("chat_color")));
                }
            }
        }
        return list;
    }

    private GroupDetails loadDetails(Connection c, long groupId) throws SQLException {
        String name, ownerUuid, ownerName;
        boolean hasPassword;
        boolean voiceEnabled;
        int chatColor;
        try (var ps = c.prepareStatement(
                "SELECT COALESCE(display_name, name) AS name, chat_color, owner_uuid, owner_name, (password_hash IS NOT NULL) AS has_pw, voice_enabled FROM chat_groups WHERE id = ?")) {
            ps.setLong(1, groupId);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                name = rs.getString("name");
                ownerUuid = rs.getString("owner_uuid");
                ownerName = rs.getString("owner_name");
                hasPassword = rs.getInt("has_pw") != 0;
                voiceEnabled = rs.getInt("voice_enabled") != 0;
                chatColor = rs.getInt("chat_color");
            }
        }
        List<GroupMember> members = new ArrayList<>();
        try (var ps = c.prepareStatement(
                "SELECT player_uuid, player_name, joined_at, moderator FROM chat_group_members WHERE group_id = ? ORDER BY joined_at ASC")) {
            ps.setLong(1, groupId);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.add(new GroupMember(
                            UUID.fromString(rs.getString("player_uuid")),
                            rs.getString("player_name"),
                            rs.getLong("joined_at"), rs.getInt("moderator") != 0));
                }
            }
        }
        return new GroupDetails(groupId, name, UUID.fromString(ownerUuid), ownerName, hasPassword, voiceEnabled, chatColor, members);
    }

    private List<UUID> loadMemberUuids(Connection c, long groupId) throws SQLException {
        List<UUID> uuids = new ArrayList<>();
        try (var ps = c.prepareStatement("SELECT player_uuid FROM chat_group_members WHERE group_id = ?")) {
            ps.setLong(1, groupId);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) uuids.add(UUID.fromString(rs.getString("player_uuid")));
            }
        }
        return uuids;
    }

    private int countPlayerGroups(Connection c, UUID playerUuid) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM chat_group_members WHERE player_uuid = ?")) {
            ps.setString(1, playerUuid.toString());
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private boolean isMember(Connection c, long groupId, UUID playerUuid) throws SQLException {
        try (var ps = c.prepareStatement("SELECT 1 FROM chat_group_members WHERE group_id = ? AND player_uuid = ?")) {
            ps.setLong(1, groupId);
            ps.setString(2, playerUuid.toString());
            try (var rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean nameExists(Connection c, String nameLower, long excludeGroupId) throws SQLException {
        try (var ps = c.prepareStatement("SELECT 1 FROM chat_groups WHERE name_lower = ? AND id <> ?")) {
            ps.setString(1, nameLower);
            ps.setLong(2, excludeGroupId);
            try (var rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static String normalizeName(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > GroupAppearance.MAX_RAW_NAME_LENGTH) return null;
        String visible = GroupAppearance.plainName(trimmed);
        if (visible.isBlank() || visible.codePoints().anyMatch(Character::isISOControl)
                || GroupAppearance.visibleNameLength(trimmed) > MAX_NAME_LENGTH) return null;
        return trimmed;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String hashPassword(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        String saltHex = HexFormat.of().formatHex(salt);
        return saltHex + ":" + sha256(saltHex + ":" + password);
    }

    private static boolean verifyPassword(String rawPassword, String stored) {
        if (rawPassword == null || stored == null) return false;
        int sep = stored.indexOf(':');
        if (sep <= 0) return false;
        String saltHex = stored.substring(0, sep);
        String expected = stored.substring(sep + 1);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sha256(saltHex + ":" + rawPassword).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
