-- A refresh is not a new login: access tokens issued by refresh keep the original login time (auth_time), which
-- later step-up and CIBA checks read. The table is still empty, so no default is needed.
ALTER TABLE refresh_tokens ADD COLUMN auth_time TIMESTAMPTZ NOT NULL;
