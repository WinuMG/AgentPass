-- How often an agent may use the tools (ADR 0009). An agent without a row has the default limit of the settings; a row
-- with enabled = false means that this agent has no limit.
CREATE TABLE agent_quotas (
    agent_id          UUID PRIMARY KEY REFERENCES agents (id) ON DELETE CASCADE,
    enabled           BOOLEAN     NOT NULL DEFAULT TRUE,
    per_minute_limit  INTEGER     NOT NULL CHECK (per_minute_limit BETWEEN 1 AND 10000),
    version           BIGINT      NOT NULL DEFAULT 0,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
