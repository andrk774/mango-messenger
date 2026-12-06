-- Additive staging for client-only MLS. This migration does not convert legacy history.
-- No private identity, attachment key, group secret or decrypted content belongs here.
CREATE TABLE e2ee_devices (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id),
    signing_key text NOT NULL CHECK (length(signing_key) = 44),
    created_at timestamptz NOT NULL DEFAULT now(),
    revoked_at timestamptz
);
CREATE INDEX e2ee_devices_user ON e2ee_devices(user_id);
CREATE TABLE e2ee_key_packages (
    id uuid PRIMARY KEY,
    device_id uuid NOT NULL REFERENCES e2ee_devices(id),
    package text NOT NULL CHECK (length(package) <= 131072),
    claimed_by uuid REFERENCES e2ee_devices(id),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX e2ee_packages_available ON e2ee_key_packages(device_id) WHERE claimed_by IS NULL;
CREATE TABLE e2ee_groups (
    conversation_id uuid PRIMARY KEY REFERENCES conversations(id),
    epoch bigint NOT NULL DEFAULT 0 CHECK (epoch >= 0),
    seq bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE e2ee_group_devices (
    conversation_id uuid NOT NULL REFERENCES e2ee_groups(conversation_id),
    device_id uuid NOT NULL REFERENCES e2ee_devices(id),
    PRIMARY KEY(conversation_id, device_id)
);
CREATE TABLE e2ee_operations (
    conversation_id uuid NOT NULL REFERENCES e2ee_groups(conversation_id),
    device_id uuid NOT NULL REFERENCES e2ee_devices(id),
    operation_id varchar(128) NOT NULL,
    request_hash text NOT NULL,
    seq bigint NOT NULL,
    epoch bigint NOT NULL,
    PRIMARY KEY(conversation_id, device_id, operation_id)
);
CREATE TABLE e2ee_delivery (
    conversation_id uuid NOT NULL REFERENCES e2ee_groups(conversation_id),
    device_id uuid NOT NULL REFERENCES e2ee_devices(id),
    seq bigint NOT NULL,
    event_id uuid NOT NULL,
    kind text NOT NULL CHECK (kind IN ('MESSAGE', 'COMMIT', 'WELCOME')),
    ciphertext text NOT NULL CHECK (length(ciphertext) <= 2796212),
    PRIMARY KEY(conversation_id, device_id, seq)
);
CREATE TABLE e2ee_blobs (
    id uuid PRIMARY KEY,
    conversation_id uuid NOT NULL REFERENCES e2ee_groups(conversation_id),
    owner_device_id uuid NOT NULL REFERENCES e2ee_devices(id),
    ciphertext bytea NOT NULL CHECK (octet_length(ciphertext) BETWEEN 16 AND 8388624),
    sha256 text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
-- Defence in depth: an activated group cannot accidentally accept legacy cleartext
-- through another application service. Deletes/migration cleanup remain possible.
CREATE FUNCTION reject_plaintext_in_e2ee_group() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.body IS NULL AND NEW.deleted_at IS NOT NULL THEN
        RETURN NEW;
    END IF;
    IF EXISTS (SELECT 1 FROM e2ee_groups WHERE conversation_id = NEW.conversation_id) THEN
        RAISE EXCEPTION 'E2EE required for this conversation' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER messages_require_e2ee BEFORE INSERT OR UPDATE OF body ON messages
FOR EACH ROW EXECUTE FUNCTION reject_plaintext_in_e2ee_group();
