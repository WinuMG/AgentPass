-- The access token issued together with each refresh token row: its id (jti) and when it expires. When the family is
-- revoked (reuse, /revoke, a disabled user, a revoked consent), these ids go on the Redis deny-list, so the access
-- tokens stop at once instead of living up to 15 more minutes. Rows from before this have none (null).
ALTER TABLE refresh_tokens
    ADD COLUMN access_token_jti        VARCHAR(36),
    ADD COLUMN access_token_expires_at TIMESTAMPTZ;
