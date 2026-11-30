CREATE TABLE chat_groups (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL CHECK(length(name) > 0 AND length(name) <= 16),
    name_lower TEXT NOT NULL UNIQUE,
    owner_uuid TEXT NOT NULL CHECK(length(owner_uuid) = 36),
    owner_name TEXT NOT NULL,
    password_hash TEXT,
    created_at INTEGER NOT NULL
);

CREATE TABLE chat_group_members (
    group_id INTEGER NOT NULL REFERENCES chat_groups(id) ON DELETE CASCADE,
    player_uuid TEXT NOT NULL CHECK(length(player_uuid) = 36),
    player_name TEXT NOT NULL,
    joined_at INTEGER NOT NULL,
    PRIMARY KEY(group_id, player_uuid)
);

CREATE INDEX chat_group_members_player ON chat_group_members(player_uuid, group_id);
