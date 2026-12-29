ALTER TABLE chat_groups DROP CHECK chat_groups_chk_1;
ALTER TABLE chat_groups ADD CONSTRAINT dm_group_name_length CHECK(CHAR_LENGTH(name) > 0 AND CHAR_LENGTH(name) <= 24);
