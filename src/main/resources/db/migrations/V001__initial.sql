CREATE TABLE player_settings (
    player_uuid TEXT PRIMARY KEY CHECK(length(player_uuid) = 36),
    last_known_name TEXT NOT NULL,
    private_messages_enabled INTEGER NOT NULL DEFAULT 1
        CHECK(private_messages_enabled IN (0,1)),
    spy_local_enabled INTEGER NOT NULL DEFAULT 0
        CHECK(spy_local_enabled IN (0,1)),
    spy_private_enabled INTEGER NOT NULL DEFAULT 0
        CHECK(spy_private_enabled IN (0,1)),
    updated_at INTEGER NOT NULL
);

CREATE TABLE ignored_players (
    owner_uuid TEXT NOT NULL CHECK(length(owner_uuid) = 36),
    ignored_uuid TEXT NOT NULL CHECK(length(ignored_uuid) = 36),
    created_at INTEGER NOT NULL,
    PRIMARY KEY(owner_uuid, ignored_uuid),
    CHECK(owner_uuid <> ignored_uuid)
);

CREATE TABLE reports (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    author_uuid TEXT NOT NULL CHECK(length(author_uuid) = 36),
    author_name TEXT NOT NULL,
    body TEXT NOT NULL CHECK(length(body) > 0),
    created_at INTEGER NOT NULL,
    dimension_id TEXT NOT NULL,
    x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL,
    status TEXT NOT NULL DEFAULT 'OPEN'
        CHECK(status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    updated_at INTEGER NOT NULL,
    version INTEGER NOT NULL DEFAULT 0 CHECK(version >= 0)
);
CREATE INDEX reports_status_date_id ON reports(status, created_at, id);
CREATE INDEX reports_author_status_date_id
    ON reports(author_uuid, status, created_at, id);

CREATE TABLE report_status_history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    report_id INTEGER NOT NULL REFERENCES reports(id),
    actor_uuid TEXT NOT NULL CHECK(length(actor_uuid) = 36),
    actor_name TEXT NOT NULL,
    from_status TEXT CHECK(from_status IS NULL OR
        from_status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    to_status TEXT NOT NULL CHECK(to_status IN ('OPEN','IN_PROGRESS','RESOLVED')),
    changed_at INTEGER NOT NULL
);
CREATE INDEX report_status_history_report_id ON report_status_history(report_id, id);

CREATE TABLE report_replies (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    report_id INTEGER NOT NULL REFERENCES reports(id),
    author_uuid TEXT NOT NULL CHECK(length(author_uuid) = 36),
    author_name TEXT NOT NULL,
    body TEXT NOT NULL CHECK(length(body) > 0),
    created_at INTEGER NOT NULL,
    notification_sent_at INTEGER
);
CREATE INDEX report_replies_report_id ON report_replies(report_id, id);
CREATE INDEX report_replies_pending ON report_replies(report_id, id)
    WHERE notification_sent_at IS NULL;

CREATE TABLE mutes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    target_uuid TEXT NOT NULL CHECK(length(target_uuid) = 36),
    target_name TEXT NOT NULL,
    actor_uuid TEXT CHECK(actor_uuid IS NULL OR length(actor_uuid) = 36),
    actor_name TEXT NOT NULL,
    reason TEXT,
    issued_at INTEGER NOT NULL,
    expires_at INTEGER,
    revoked_at INTEGER,
    revoked_by_uuid TEXT,
    CHECK(expires_at IS NULL OR expires_at > issued_at)
);
CREATE INDEX mutes_target ON mutes(target_uuid, issued_at, id)
    WHERE revoked_at IS NULL;

CREATE TABLE audit_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_type TEXT NOT NULL,
    actor_uuid TEXT,
    target_uuid TEXT,
    report_id INTEGER REFERENCES reports(id),
    happened_at INTEGER NOT NULL,
    details_json TEXT NOT NULL
);
CREATE INDEX audit_events_date_id ON audit_events(happened_at, id);

CREATE TABLE outbox_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_key TEXT NOT NULL UNIQUE,
    event_type TEXT NOT NULL,
    aggregate_id TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    processed_at INTEGER
);
CREATE INDEX outbox_pending ON outbox_events(id) WHERE processed_at IS NULL;
