-- Indexes for lookups that so far read the whole table (system hardening review, December 2026).
--
-- refresh_tokens is the table that grows with every login and every refresh:
--   * (user_id, client_id): disabling a user, a user's /revoke and a revoked agent consent find their rows by user,
--     or by user and app; deleting a user (ON DELETE CASCADE) finds them by user too.
--   * (client_id): deleting an app removes its rows (ON DELETE CASCADE).
--   * (parent_id): deleting a row sets its child's parent_id to NULL (ON DELETE SET NULL); without this every deleted
--     row costs a full scan, which made the nightly clean-up (oauth.RefreshTokenPurgeJob) quadratic.
--   * (expires_at): the nightly clean-up finds expired rows.
CREATE INDEX IF NOT EXISTS ix_refresh_tokens_user_client ON refresh_tokens (user_id, client_id);
CREATE INDEX IF NOT EXISTS ix_refresh_tokens_client ON refresh_tokens (client_id);
CREATE INDEX IF NOT EXISTS ix_refresh_tokens_parent ON refresh_tokens (parent_id);
CREATE INDEX IF NOT EXISTS ix_refresh_tokens_expires_at ON refresh_tokens (expires_at);

-- consents by agent: suspending or deleting an agent closes every consent given to it, and deleting an agent removes
-- them (ON DELETE CASCADE). ix_consents_user_agent starts with user_id, so it cannot serve these.
CREATE INDEX IF NOT EXISTS ix_consents_agent ON consents (agent_id);
