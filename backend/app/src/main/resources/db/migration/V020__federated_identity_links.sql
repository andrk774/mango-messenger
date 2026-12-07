-- Additive foundation only. Existing users, IDs, roles and password hashes are unchanged.
-- Email/display name are deliberately absent from the identity key.
ALTER TABLE users ADD COLUMN local_credentials_enabled boolean NOT NULL DEFAULT true;
ALTER TABLE sessions ADD COLUMN auth_provider text NOT NULL DEFAULT 'local' CHECK (auth_provider IN ('local','mango','custom'));
ALTER TABLE sessions ADD COLUMN oidc_issuer text;
ALTER TABLE sessions ADD COLUMN oidc_subject text;
ALTER TABLE sessions ADD COLUMN oidc_sid text;
ALTER TABLE sessions ADD COLUMN oidc_issued_at timestamptz;
CREATE TABLE oidc_logout_events (
 issuer text NOT NULL, jti text NOT NULL, subject text, sid text, issued_at timestamptz NOT NULL,
 PRIMARY KEY(issuer,jti)
);

CREATE TABLE federated_identity_links (
    id uuid PRIMARY KEY,
    local_user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    provider_id text NOT NULL CHECK (provider_id IN ('mango', 'custom')),
    issuer text NOT NULL CHECK (length(issuer) BETWEEN 1 AND 2048),
    subject text NOT NULL CHECK (length(subject) BETWEEN 1 AND 255),
    created_at timestamptz NOT NULL DEFAULT now(),
    last_login_at timestamptz,
    CONSTRAINT federated_identity_issuer_subject_key UNIQUE (issuer, subject),
    CONSTRAINT federated_identity_user_provider_key UNIQUE (local_user_id, provider_id)
);
CREATE INDEX federated_identity_local_user_idx ON federated_identity_links(local_user_id);
