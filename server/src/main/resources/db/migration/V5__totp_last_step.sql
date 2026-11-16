-- Two-step login with TOTP (FR-08). RFC 6238 Section 5.2: a code must never be accepted twice, so the time step of
-- the last accepted code is kept and only later steps pass.
ALTER TABLE totp_secrets ADD COLUMN last_used_step BIGINT NOT NULL DEFAULT 0;
