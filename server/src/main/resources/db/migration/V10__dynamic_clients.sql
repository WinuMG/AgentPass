-- Apps that registered themselves through POST /register (RFC 7591, FR-14), for example MCP clients. No admin
-- checked them, so they are marked: admins can find and delete them, and the consent page warns the user.
ALTER TABLE clients
    ADD COLUMN dynamic BOOLEAN NOT NULL DEFAULT FALSE,
    -- The address the registration came from (for admins looking into abuse); NULL for admin-added apps.
    ADD COLUMN registered_ip VARCHAR(45);

-- A self-registered app is never an AI agent and never runs without PKCE.
ALTER TABLE clients
    ADD CONSTRAINT clients_dynamic_requires_pkce CHECK (NOT dynamic OR require_pkce);
