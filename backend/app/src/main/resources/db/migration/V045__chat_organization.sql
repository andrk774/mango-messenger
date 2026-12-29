-- Personal conversation settings. Archiving does not hide a chat from other members.
ALTER TABLE conversation_members
    ADD COLUMN is_pinned boolean NOT NULL DEFAULT false,
    ADD COLUMN is_archived boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT chat_pin_excludes_archive CHECK (NOT (is_pinned AND is_archived));
