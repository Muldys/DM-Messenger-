CREATE TABLE private_messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    sender_uuid TEXT NOT NULL CHECK(length(sender_uuid) = 36),
    sender_name TEXT NOT NULL,
    receiver_uuid TEXT NOT NULL CHECK(length(receiver_uuid) = 36),
    receiver_name TEXT NOT NULL,
    body TEXT NOT NULL,
    voice_id INTEGER,
    created_at INTEGER NOT NULL,
    read_at INTEGER
);

CREATE INDEX pm_sender_receiver_id ON private_messages(sender_uuid, receiver_uuid, id DESC);
CREATE INDEX pm_receiver_sender_id ON private_messages(receiver_uuid, sender_uuid, id DESC);
CREATE INDEX pm_receiver_unread ON private_messages(receiver_uuid, read_at) WHERE read_at IS NULL;

CREATE TABLE voice_notes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    owner_uuid TEXT NOT NULL CHECK(length(owner_uuid) = 36),
    file_name TEXT NOT NULL,
    duration_ms INTEGER NOT NULL CHECK(duration_ms > 0),
    size_bytes INTEGER NOT NULL CHECK(size_bytes > 0),
    created_at INTEGER NOT NULL
);
