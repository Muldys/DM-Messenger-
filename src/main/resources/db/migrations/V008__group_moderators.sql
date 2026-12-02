ALTER TABLE chat_group_members ADD COLUMN moderator INTEGER NOT NULL DEFAULT 0 CHECK(moderator IN (0, 1));
