-- Per-app "Require PKCE". On for every app unless an admin turns it off, and only a confidential app may turn it
-- off: such an app then needs the openid scope and a nonce instead (OAuth 2.1, Section 7.5.1). A public app has no
-- secret, so PKCE is the only thing that protects its codes.
ALTER TABLE clients
    ADD COLUMN require_pkce BOOLEAN NOT NULL DEFAULT TRUE,
    ADD CONSTRAINT ck_clients_require_pkce CHECK (type = 'confidential' OR require_pkce);
