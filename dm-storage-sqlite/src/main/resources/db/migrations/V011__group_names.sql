CREATE TABLE chat_groups_v011 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL CHECK(length(name) > 0 AND length(name) <= 24),
    name_lower TEXT NOT NULL UNIQUE,
    owner_uuid TEXT NOT NULL CHECK(length(owner_uuid) = 36),
    owner_name TEXT NOT NULL,
    password_hash TEXT,
    created_at INTEGER NOT NULL,
    voice_enabled INTEGER NOT NULL DEFAULT 1 CHECK(voice_enabled IN (0, 1)),
    display_name TEXT CHECK(display_name IS NULL OR length(display_name) <= 512),
    chat_color INTEGER NOT NULL DEFAULT 5636095 CHECK(chat_color >= 0 AND chat_color <= 16777215)
);
INSERT INTO chat_groups_v011(id,name,name_lower,owner_uuid,owner_name,password_hash,created_at,voice_enabled,display_name,chat_color)
    SELECT id,name,name_lower,owner_uuid,owner_name,password_hash,created_at,voice_enabled,display_name,chat_color FROM chat_groups;
INSERT INTO sqlite_sequence(name,seq)
    SELECT 'chat_groups_v011',seq FROM sqlite_sequence WHERE name='chat_groups'
    AND NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name='chat_groups_v011');
UPDATE sqlite_sequence SET seq=MAX(seq,COALESCE((SELECT seq FROM sqlite_sequence WHERE name='chat_groups'),0)) WHERE name='chat_groups_v011';
DROP TABLE chat_groups;
ALTER TABLE chat_groups_v011 RENAME TO chat_groups;
