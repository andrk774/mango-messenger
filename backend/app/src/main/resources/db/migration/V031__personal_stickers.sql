CREATE TABLE personal_stickers (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title text NOT NULL CHECK (char_length(title) BETWEEN 1 AND 64),
    mime_type text NOT NULL CHECK (mime_type IN ('image/png','image/jpeg','image/gif')),
    image bytea NOT NULL CHECK (octet_length(image) BETWEEN 1 AND 10485760),
    thumbnail bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX personal_stickers_owner ON personal_stickers(owner_id, created_at DESC, id);
