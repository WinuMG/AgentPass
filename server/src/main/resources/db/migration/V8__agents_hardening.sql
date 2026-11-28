-- AI agents (FR-10) and what users allow them (FR-11): rules the database keeps even if the code has a bug.

-- Every agent's permission ends: an agent without an end date would act forever.
ALTER TABLE agents
    ALTER COLUMN expires_at SET NOT NULL,
    ADD CONSTRAINT ck_agents_expiry CHECK (expires_at > created_at);

-- A consent always ends after it starts.
ALTER TABLE consents
    ADD CONSTRAINT ck_consents_expiry CHECK (expires_at > created_at);

-- At most one open (not revoked) consent per user and agent. A new consent revokes the old one first; two at once
-- (a race) fail here instead of leaving two open rows.
CREATE UNIQUE INDEX ux_consents_open ON consents (user_id, agent_id) WHERE revoked_at IS NULL;
