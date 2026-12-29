ALTER TABLE messages ADD COLUMN IF NOT EXISTS expires_at timestamptz;
CREATE INDEX IF NOT EXISTS due_message_expiry ON messages(expires_at) WHERE expires_at IS NOT NULL AND deleted_at IS NULL;
CREATE TABLE IF NOT EXISTS chat_polls(
 id uuid PRIMARY KEY, conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
 author uuid NOT NULL REFERENCES users ON DELETE CASCADE, question text NOT NULL, choices jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS chat_poll_list ON chat_polls(conversation_id,created_at DESC);
CREATE TABLE IF NOT EXISTS chat_votes(
 poll_id uuid NOT NULL REFERENCES chat_polls ON DELETE CASCADE,
 user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE, choice integer NOT NULL, PRIMARY KEY(poll_id,user_id)
);

CREATE TABLE IF NOT EXISTS scheduled_outbox (
  owner_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
  operation_id uuid NOT NULL,
  due_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  payload jsonb,
  state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','sending','failed','sent','cancelled')),
  attempts integer NOT NULL DEFAULT 0,
  retry_at timestamptz,
  PRIMARY KEY(owner_id,operation_id)
);
CREATE INDEX IF NOT EXISTS scheduled_outbox_due ON scheduled_outbox(due_at) WHERE state IN ('pending','sending');
CREATE INDEX IF NOT EXISTS scheduled_outbox_cleanup ON scheduled_outbox(created_at);
