-- The APIs an AI agent may get delegated tokens for (FR-12, Token Exchange): a delegated token's "aud" is always
-- one of these, so MediBot can never get a token addressed to another agent's API. Agents registered before this
-- have none and cannot exchange tokens until they are registered again.
ALTER TABLE agents
    ADD COLUMN allowed_resources TEXT[] NOT NULL DEFAULT '{}';
