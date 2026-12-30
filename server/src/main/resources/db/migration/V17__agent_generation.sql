-- The kill switch (ADR 0008). Every token of an agent and every waiting approval carries this number. Suspending the
-- agent adds 1, so everything made before never works again, also after the agent is activated.
ALTER TABLE agents ADD COLUMN auth_generation BIGINT NOT NULL DEFAULT 1 CHECK (auth_generation >= 1);

-- Paying always needs the person's approval. Version 1.0 let an agent be registered without that rule.
UPDATE agents SET risky_scopes = array_append(risky_scopes, 'payments:write')
WHERE 'payments:write' = ANY (allowed_scopes) AND NOT 'payments:write' = ANY (risky_scopes);
