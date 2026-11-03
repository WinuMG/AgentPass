-- AgentPass initial schema (project documentation, Section 6.2).
-- Rule: never store raw secrets. Passwords use Argon2id, random tokens use SHA-256,
-- TOTP secrets and private keys are encrypted by the application before they reach this database.

-- People who log in
CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email           VARCHAR(320) NOT NULL,
    password_hash   TEXT,                       -- null for passkey-only accounts
    email_verified  BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));

-- A user's passkey (WebAuthn) credentials
CREATE TABLE passkeys (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    credential_id   BYTEA        NOT NULL UNIQUE,
    public_key      BYTEA        NOT NULL,      -- COSE-encoded public key
    sign_count      BIGINT       NOT NULL DEFAULT 0,
    transports      TEXT[],
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_used_at    TIMESTAMPTZ
);
CREATE INDEX ix_passkeys_user ON passkeys (user_id);

-- TOTP two-factor settings
CREATE TABLE totp_secrets (
    user_id          UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    secret_encrypted BYTEA        NOT NULL,
    enabled          BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Applications allowed to use AgentPass (id is the public client_id)
CREATE TABLE clients (
    id              VARCHAR(100) PRIMARY KEY,
    name            VARCHAR(200) NOT NULL,
    type            VARCHAR(20)  NOT NULL CHECK (type IN ('public', 'confidential')),
    secret_hash     TEXT,
    redirect_uris   TEXT[]       NOT NULL DEFAULT '{}',
    allowed_scopes  TEXT[]       NOT NULL DEFAULT '{}',
    grant_types     TEXT[]       NOT NULL DEFAULT '{}',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_clients_secret CHECK (type = 'public' OR secret_hash IS NOT NULL)
);

-- Registered AI agents. Each agent is backed by its own OAuth client.
CREATE TABLE agents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id       VARCHAR(100) NOT NULL UNIQUE REFERENCES clients (id) ON DELETE CASCADE,
    owner_user_id   UUID         NOT NULL REFERENCES users (id),
    name            VARCHAR(200) NOT NULL,
    allowed_scopes  TEXT[]       NOT NULL DEFAULT '{}',
    risky_scopes    TEXT[]       NOT NULL DEFAULT '{}',
    expires_at      TIMESTAMPTZ,
    status          VARCHAR(20)  NOT NULL DEFAULT 'active'
                    CHECK (status IN ('active', 'suspended', 'revoked')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_agents_risky_subset CHECK (risky_scopes <@ allowed_scopes)
);
CREATE INDEX ix_agents_owner ON agents (owner_user_id);

-- What a user allowed an agent to do
CREATE TABLE consents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    agent_id        UUID         NOT NULL REFERENCES agents (id) ON DELETE CASCADE,
    scopes          TEXT[]       NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    revoked_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_consents_user_agent ON consents (user_id, agent_id);

-- Refresh token chain. All tokens from one login share family_id; reuse revokes the family.
CREATE TABLE refresh_tokens (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    token_hash      CHAR(64)     NOT NULL UNIQUE, -- hex SHA-256
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_id       VARCHAR(100) NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    family_id       UUID         NOT NULL,
    parent_id       UUID         REFERENCES refresh_tokens (id) ON DELETE SET NULL,
    scopes          TEXT[]       NOT NULL DEFAULT '{}',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    used_at         TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ,
    expires_at      TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);

-- Keys that sign tokens: next -> active -> retired
CREATE TABLE signing_keys (
    kid                   VARCHAR(64)  PRIMARY KEY,
    algorithm             VARCHAR(16)  NOT NULL,
    private_key_encrypted BYTEA        NOT NULL,
    public_jwk            JSONB        NOT NULL,
    status                VARCHAR(10)  NOT NULL CHECK (status IN ('next', 'active', 'retired')),
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    activated_at          TIMESTAMPTZ,
    retired_at            TIMESTAMPTZ
);
-- Exactly one key signs at a time
CREATE UNIQUE INDEX ux_signing_keys_one_active ON signing_keys (status) WHERE status = 'active';

-- The logbook. No foreign keys on purpose: history must survive deletion of users, agents or clients.
CREATE TABLE audit_events (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    time        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    event_type  VARCHAR(100) NOT NULL,
    user_id     UUID,
    agent_id    UUID,
    client_id   VARCHAR(100),
    scopes      TEXT[],
    ip          INET,
    result      VARCHAR(20)  NOT NULL,
    details     JSONB        NOT NULL DEFAULT '{}'
);
CREATE INDEX ix_audit_events_time ON audit_events (time DESC);
CREATE INDEX ix_audit_events_user ON audit_events (user_id, time DESC);
CREATE INDEX ix_audit_events_agent ON audit_events (agent_id, time DESC);

CREATE FUNCTION audit_events_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_events is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_events_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_append_only();
