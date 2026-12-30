-- Who may do what in the console (ADR 0006). What each role may do is in the code (roles.Role), not here.
CREATE TABLE user_roles (
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role        VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN', 'DEVELOPER', 'AUDITOR')),
    granted_by  UUID        REFERENCES users (id) ON DELETE SET NULL,
    granted_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, role)
);
-- Deleting an account sets granted_by to NULL: without this it reads the whole table.
CREATE INDEX ix_user_roles_granted_by ON user_roles (granted_by);

INSERT INTO user_roles (user_id, role) SELECT id, 'ADMIN' FROM users WHERE is_admin;

-- users.is_admin stays for one release, so version 1.0 can be started again. It is still written, but nothing reads it.
COMMENT ON COLUMN users.is_admin IS 'Written for version 1.0 only. Read user_roles instead.';
