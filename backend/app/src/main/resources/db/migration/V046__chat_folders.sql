-- Reuse folders already installed by the standalone organizer, including versioned overrides.
CREATE TABLE IF NOT EXISTS chat_folders (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title text NOT NULL CHECK (length(btrim(title)) BETWEEN 1 AND 40),
    rule text NOT NULL CHECK (rule IN ('manual','direct','groups','unread','favourites')),
    version integer NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(id,owner_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS chat_folder_name ON chat_folders(owner_id,lower(title));
CREATE TABLE IF NOT EXISTS chat_folder_overrides (
    folder_id uuid NOT NULL,
    owner_id uuid NOT NULL,
    conversation_id uuid NOT NULL,
    included boolean NOT NULL,
    PRIMARY KEY(folder_id,conversation_id),
    FOREIGN KEY(folder_id,owner_id) REFERENCES chat_folders(id,owner_id) ON DELETE CASCADE,
    FOREIGN KEY(conversation_id,owner_id) REFERENCES conversation_members(conversation_id,user_id) ON DELETE CASCADE
);
