CREATE TABLE player_settings (
    player_uuid VARCHAR(36) PRIMARY KEY CHECK(CHAR_LENGTH(player_uuid) = 36),
    last_known_name VARCHAR(255) NOT NULL,
    private_messages_enabled BOOLEAN NOT NULL DEFAULT TRUE CHECK(private_messages_enabled IN (0,1)),
    spy_local_enabled BOOLEAN NOT NULL DEFAULT FALSE CHECK(spy_local_enabled IN (0,1)),
    spy_private_enabled BOOLEAN NOT NULL DEFAULT FALSE CHECK(spy_private_enabled IN (0,1)),
    updated_at BIGINT NOT NULL,
    custom_nickname TEXT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE ignored_players (
    owner_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(owner_uuid) = 36),
    ignored_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(ignored_uuid) = 36),
    created_at BIGINT NOT NULL,
    PRIMARY KEY(owner_uuid, ignored_uuid),
    CHECK(owner_uuid <> ignored_uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE reports (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    author_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(author_uuid) = 36),
    author_name VARCHAR(255) NOT NULL,
    body MEDIUMTEXT NOT NULL CHECK(CHAR_LENGTH(body) > 0),
    created_at BIGINT NOT NULL,
    dimension_id VARCHAR(255) NOT NULL,
    x DOUBLE NOT NULL, y DOUBLE NOT NULL, z DOUBLE NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    updated_at BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 0 CHECK(version >= 0),
    target_uuid VARCHAR(36) CHECK(CHAR_LENGTH(target_uuid) = 36),
    target_name VARCHAR(255),
    assigned_moderator_uuid VARCHAR(36) CHECK(CHAR_LENGTH(assigned_moderator_uuid) = 36),
    assigned_moderator_name VARCHAR(255),
    resolved_moderator_uuid VARCHAR(36) CHECK(CHAR_LENGTH(resolved_moderator_uuid) = 36),
    resolved_moderator_name VARCHAR(255),
    CHECK((target_uuid IS NULL) = (target_name IS NULL) AND (target_name IS NULL OR CHAR_LENGTH(target_name) > 0)),
    INDEX reports_status_date_id(status, created_at, id),
    INDEX reports_author_status_date_id(author_uuid, status, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE report_status_history (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    report_id BIGINT NOT NULL,
    actor_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(actor_uuid) = 36),
    actor_name VARCHAR(255) NOT NULL,
    from_status VARCHAR(16) CHECK(from_status IS NULL OR from_status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    to_status VARCHAR(16) NOT NULL CHECK(to_status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    changed_at BIGINT NOT NULL,
    FOREIGN KEY(report_id) REFERENCES reports(id),
    INDEX report_status_history_report_id(report_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE report_replies (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    report_id BIGINT NOT NULL,
    author_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(author_uuid) = 36),
    author_name VARCHAR(255) NOT NULL,
    body MEDIUMTEXT NOT NULL CHECK(CHAR_LENGTH(body) > 0),
    created_at BIGINT NOT NULL,
    notification_sent_at BIGINT,
    FOREIGN KEY(report_id) REFERENCES reports(id),
    INDEX report_replies_report_id(report_id, id),
    INDEX report_replies_pending(notification_sent_at, report_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE mutes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    target_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(target_uuid) = 36),
    target_name VARCHAR(255) NOT NULL,
    actor_uuid VARCHAR(36) CHECK(actor_uuid IS NULL OR CHAR_LENGTH(actor_uuid) = 36),
    actor_name VARCHAR(255) NOT NULL,
    reason MEDIUMTEXT,
    issued_at BIGINT NOT NULL,
    expires_at BIGINT,
    revoked_at BIGINT,
    revoked_by_uuid VARCHAR(36),
    CHECK(expires_at IS NULL OR expires_at > issued_at),
    INDEX mutes_target(target_uuid, revoked_at, issued_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE audit_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_type VARCHAR(128) NOT NULL,
    actor_uuid VARCHAR(36),
    target_uuid VARCHAR(36),
    report_id BIGINT,
    happened_at BIGINT NOT NULL,
    details_json MEDIUMTEXT NOT NULL,
    FOREIGN KEY(report_id) REFERENCES reports(id),
    INDEX audit_events_date_id(happened_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE outbox_events (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_key VARCHAR(512) NOT NULL UNIQUE,
    event_type VARCHAR(128) NOT NULL,
    aggregate_id VARCHAR(255) NOT NULL,
    created_at BIGINT NOT NULL,
    processed_at BIGINT,
    INDEX outbox_pending(processed_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE chat_groups (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(64) NOT NULL CHECK(CHAR_LENGTH(name) > 0 AND CHAR_LENGTH(name) <= 16),
    name_lower VARCHAR(64) NOT NULL UNIQUE,
    owner_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(owner_uuid) = 36),
    owner_name VARCHAR(255) NOT NULL,
    password_hash VARCHAR(512),
    created_at BIGINT NOT NULL,
    voice_enabled BOOLEAN NOT NULL DEFAULT TRUE CHECK(voice_enabled IN (0,1)),
    display_name TEXT CHECK(display_name IS NULL OR CHAR_LENGTH(display_name) <= 512),
    chat_color INT NOT NULL DEFAULT 5636095 CHECK(chat_color >= 0 AND chat_color <= 16777215)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE chat_group_members (
    group_id BIGINT NOT NULL,
    player_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(player_uuid) = 36),
    player_name VARCHAR(255) NOT NULL,
    joined_at BIGINT NOT NULL,
    moderator BOOLEAN NOT NULL DEFAULT FALSE CHECK(moderator IN (0,1)),
    PRIMARY KEY(group_id, player_uuid),
    FOREIGN KEY(group_id) REFERENCES chat_groups(id) ON DELETE CASCADE,
    INDEX chat_group_members_player(player_uuid, group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE private_messages (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    sender_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(sender_uuid) = 36),
    sender_name VARCHAR(255) NOT NULL,
    receiver_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(receiver_uuid) = 36),
    receiver_name VARCHAR(255) NOT NULL,
    body MEDIUMTEXT NOT NULL,
    voice_id BIGINT,
    created_at BIGINT NOT NULL,
    read_at BIGINT,
    INDEX pm_sender_receiver_id(sender_uuid, receiver_uuid, id DESC),
    INDEX pm_receiver_sender_id(receiver_uuid, sender_uuid, id DESC),
    INDEX pm_receiver_unread(receiver_uuid, read_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE voice_notes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    owner_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(owner_uuid) = 36),
    file_name VARCHAR(512) NOT NULL,
    duration_ms INT NOT NULL CHECK(duration_ms > 0),
    size_bytes BIGINT NOT NULL CHECK(size_bytes > 0),
    created_at BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE channel_messages (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    channel_type VARCHAR(32) NOT NULL,
    channel_key VARCHAR(128) NOT NULL,
    sub_type VARCHAR(32) NOT NULL,
    sender_uuid VARCHAR(36) NOT NULL,
    sender_name VARCHAR(255) NOT NULL,
    body MEDIUMTEXT NOT NULL,
    created_at BIGINT NOT NULL,
    voice_id BIGINT,
    audience_scoped BOOLEAN NOT NULL DEFAULT FALSE CHECK(audience_scoped IN (0,1)),
    FOREIGN KEY(voice_id) REFERENCES voice_notes(id),
    INDEX cm_key_id(channel_type, channel_key, id DESC),
    INDEX cm_voice_id(voice_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE channel_message_visibility (
    message_id BIGINT NOT NULL,
    viewer_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(viewer_uuid) = 36),
    PRIMARY KEY(message_id, viewer_uuid),
    INDEX cmv_viewer_msg(viewer_uuid, message_id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE messenger_hidden_messages (
    viewer_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(viewer_uuid) = 36),
    chat_kind VARCHAR(32) NOT NULL,
    message_id BIGINT NOT NULL,
    PRIMARY KEY(viewer_uuid, chat_kind, message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE messenger_dialog_state (
    viewer_uuid VARCHAR(36) NOT NULL CHECK(CHAR_LENGTH(viewer_uuid) = 36),
    dialog_key VARCHAR(191) NOT NULL,
    cleared_before_id BIGINT NOT NULL DEFAULT 0,
    hidden BOOLEAN NOT NULL DEFAULT FALSE CHECK(hidden IN (0,1)),
    last_read_id BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY(viewer_uuid, dialog_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
