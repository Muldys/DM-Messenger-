ALTER TABLE chat_groups ADD COLUMN display_name TEXT CHECK(display_name IS NULL OR length(display_name) <= 512);
ALTER TABLE chat_groups ADD COLUMN chat_color INTEGER NOT NULL DEFAULT 5636095 CHECK(chat_color >= 0 AND chat_color <= 16777215);
