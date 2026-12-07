-- A login refresh family belongs to one verified cryptographic device.
ALTER TABLE sessions ADD COLUMN e2ee_device_id uuid REFERENCES e2ee_devices(id);
CREATE INDEX sessions_e2ee_device_idx ON sessions(e2ee_device_id) WHERE e2ee_device_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS sessions_previous_idx ON sessions(previous_session_id);
CREATE TABLE e2ee_session_challenges (
    session_id uuid PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,
    nonce text NOT NULL CHECK (length(nonce)=44),
    expires_at timestamptz NOT NULL
);
