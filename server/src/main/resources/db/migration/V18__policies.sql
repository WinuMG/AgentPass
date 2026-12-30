-- Rules that make an agent's permission stricter (ADR 0007, second part). What each type means is in the code
-- (policy.PolicyRule); config holds its settings. A policy is never deleted, only retired: the audit log names it.
CREATE TABLE policies (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name            VARCHAR(120) NOT NULL,
    type            VARCHAR(30)  NOT NULL
                    CHECK (type IN ('SCOPE_RESTRICTION', 'ACTION_APPROVAL', 'TIME_WINDOW')),
    config          JSONB        NOT NULL,
    -- A column of its own on purpose: a policy that loses its last agent must not suddenly apply to every agent.
    applies_to_all  BOOLEAN      NOT NULL DEFAULT FALSE,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    version         BIGINT       NOT NULL DEFAULT 0,
    created_by      UUID         REFERENCES users (id) ON DELETE SET NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    retired_at      TIMESTAMPTZ
);
-- Deleting an account sets created_by to NULL: without this it reads the whole table.
CREATE INDEX ix_policies_created_by ON policies (created_by);

CREATE TABLE agent_policies (
    policy_id  UUID NOT NULL REFERENCES policies (id) ON DELETE CASCADE,
    agent_id   UUID NOT NULL REFERENCES agents (id) ON DELETE CASCADE,
    PRIMARY KEY (policy_id, agent_id)
);
CREATE INDEX ix_agent_policies_agent ON agent_policies (agent_id);
