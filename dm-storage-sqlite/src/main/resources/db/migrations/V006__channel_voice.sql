ALTER TABLE chat_groups ADD COLUMN voice_enabled INTEGER NOT NULL DEFAULT 1 CHECK(voice_enabled IN (0, 1));

ALTER TABLE channel_messages ADD COLUMN voice_id INTEGER REFERENCES voice_notes(id);

CREATE INDEX cm_voice_id ON channel_messages(voice_id);
