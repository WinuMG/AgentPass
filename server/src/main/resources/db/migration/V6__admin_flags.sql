-- Admin console (FR-09): who may use the admin API, and accounts an admin has switched off.
-- Make the first admin by hand: UPDATE users SET is_admin = TRUE WHERE email = 'you@example.com';
ALTER TABLE users
    ADD COLUMN is_admin BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN disabled BOOLEAN NOT NULL DEFAULT FALSE;
