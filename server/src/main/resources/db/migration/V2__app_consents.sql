-- What a user allowed an app (OAuth client) to see, so the consent page is asked only once (FR-02).
-- Separate from `consents`, which is for AI agents and has an expiry.
CREATE TABLE app_consents (
    user_id     UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    client_id   VARCHAR(100) NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    scopes      TEXT[]       NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, client_id)
);
CREATE INDEX ix_app_consents_client ON app_consents (client_id);
