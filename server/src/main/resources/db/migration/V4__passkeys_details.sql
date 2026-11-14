-- Passkey details (FR-07): a name the user recognises, the authenticator model id (AAGUID, all zeros when the
-- device does not say), and the backup flags. Backup-eligible passkeys are synced between devices (for example
-- through a password manager); the library needs both flags to check every login.
ALTER TABLE passkeys
    ADD COLUMN name            VARCHAR(100) NOT NULL DEFAULT 'Passkey',
    ADD COLUMN aaguid          UUID,
    ADD COLUMN backup_eligible BOOLEAN      NOT NULL DEFAULT FALSE,
    ADD COLUMN backup_state    BOOLEAN      NOT NULL DEFAULT FALSE,
    ADD COLUMN uv_initialized  BOOLEAN      NOT NULL DEFAULT TRUE;
