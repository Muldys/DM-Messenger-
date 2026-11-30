CREATE TABLE channel_messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    channel_type TEXT NOT NULL,
    channel_key TEXT NOT NULL,
    sub_type TEXT NOT NULL,
    sender_uuid TEXT NOT NULL,
    sender_name TEXT NOT NULL,
    body TEXT NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE INDEX cm_key_id ON channel_messages(channel_type, channel_key, id DESC);

CREATE TABLE channel_message_visibility (
    message_id INTEGER NOT NULL,
    viewer_uuid TEXT NOT NULL CHECK(length(viewer_uuid) = 36),
    PRIMARY KEY (message_id, viewer_uuid)
);

CREATE INDEX cmv_viewer_msg ON channel_message_visibility(viewer_uuid, message_id DESC);

CREATE TABLE messenger_hidden_messages (
    viewer_uuid TEXT NOT NULL CHECK(length(viewer_uuid) = 36),
    chat_kind TEXT NOT NULL,
    message_id INTEGER NOT NULL,
    PRIMARY KEY (viewer_uuid, chat_kind, message_id)
);

CREATE TABLE messenger_dialog_state (
    viewer_uuid TEXT NOT NULL CHECK(length(viewer_uuid) = 36),
    dialog_key TEXT NOT NULL,
    cleared_before_id INTEGER NOT NULL DEFAULT 0,
    hidden INTEGER NOT NULL DEFAULT 0,
    last_read_id INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (viewer_uuid, dialog_key)
);
