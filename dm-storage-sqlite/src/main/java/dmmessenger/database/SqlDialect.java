package dmmessenger.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.stream.Collectors;

/** Explicit SQL differences used by the repositories; never rewrites SQL text. */
public enum SqlDialect {
    SQLITE, MYSQL;

    public static SqlDialect of(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName();
        if ("SQLite".equalsIgnoreCase(product)) return SQLITE;
        if ("MySQL".equalsIgnoreCase(product)) return MYSQL;
        throw new SQLException("Unsupported database product: " + product);
    }

    public String lastInsertIdQuery() {
        return this == MYSQL ? "SELECT LAST_INSERT_ID()" : "SELECT last_insert_rowid()";
    }

    public String upsert(String conflictColumns, String... updatedColumns) {
        identifiers(conflictColumns.split(",\\s*"));
        identifiers(updatedColumns);
        String assignments = Arrays.stream(updatedColumns)
                .map(column -> column + " = " + inserted(column)).collect(Collectors.joining(", "));
        return (this == MYSQL ? "ON DUPLICATE KEY UPDATE "
                : "ON CONFLICT(" + conflictColumns + ") DO UPDATE SET ") + assignments;
    }

    public String dialogReadUpsert() {
        return updateDialog("last_read_id = " + maximum("last_read_id", inserted("last_read_id")));
    }

    public String dialogClearUpsert() {
        return updateDialog("cleared_before_id = " + maximum("cleared_before_id", inserted("cleared_before_id"))
                + ", hidden = CASE WHEN ? = 1 THEN 1 ELSE hidden END, last_read_id = "
                + maximum("last_read_id", inserted("last_read_id")));
    }

    /** Append to an INSERT to ignore only duplicate keys, without hiding other errors. */
    public String ignoreDuplicate(String column) {
        identifiers(column);
        return this == MYSQL ? " ON DUPLICATE KEY UPDATE " + column + " = " + column
                : " ON CONFLICT DO NOTHING";
    }

    public String channelGroupId() {
        // SQL optimizers may evaluate this expression for non-group rows even
        // when an enclosing OR already grants access. Keep textual channel keys
        // out of the cast itself: MySQL strict mode rejects values like general.
        return "CAST(CASE WHEN cm.channel_type = 'group' THEN cm.channel_key END AS "
                + (this == MYSQL ? "SIGNED" : "INTEGER") + ")";
    }

    public String caseInsensitiveNameEquals() {
        // Minecraft account names contain only ASCII. Use an explicit collation
        // for this lookup while all persistent identifiers stay case-sensitive.
        return this == MYSQL ? "last_known_name COLLATE utf8mb4_general_ci = ?"
                : "last_known_name = ? COLLATE NOCASE";
    }

    private String updateDialog(String assignments) {
        return (this == MYSQL ? "ON DUPLICATE KEY UPDATE "
                : "ON CONFLICT(viewer_uuid, dialog_key) DO UPDATE SET ") + assignments;
    }

    private String inserted(String column) {
        return this == MYSQL ? "VALUES(" + column + ")" : "excluded." + column;
    }

    private String maximum(String left, String right) {
        return (this == MYSQL ? "GREATEST(" : "MAX(") + left + ", " + right + ")";
    }

    private static void identifiers(String... identifiers) {
        if (identifiers.length == 0) throw new IllegalArgumentException("Missing SQL identifier");
        for (String identifier : identifiers)
            if (!identifier.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid SQL identifier");
    }
}
