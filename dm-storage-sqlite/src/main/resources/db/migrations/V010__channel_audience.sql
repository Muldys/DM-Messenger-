ALTER TABLE channel_messages ADD COLUMN audience_scoped INTEGER NOT NULL DEFAULT 0 CHECK(audience_scoped IN (0, 1));
