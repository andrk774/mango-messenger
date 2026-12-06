-- Scoped, revocable grants. These tokens are never valid as Messenger sessions.
CREATE TABLE cloudbox_codes (
  hash text PRIMARY KEY, user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  session_id uuid NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
  challenge text NOT NULL, redirect_uri text NOT NULL, scope text NOT NULL,
  expires_at timestamptz NOT NULL
);
CREATE TABLE cloudbox_grants (
  hash text PRIMARY KEY, user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  session_id uuid NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
  scope text NOT NULL, expires_at timestamptz NOT NULL
);
CREATE INDEX cloudbox_grants_user_idx ON cloudbox_grants(user_id);
