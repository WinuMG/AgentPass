-- Key rotation (Day 52, FR-17): at most one key waits as "next", like the one "active" key (V1). Two admins or two
-- server instances that start a rotation at the same moment then make one next key, not two.
CREATE UNIQUE INDEX ux_signing_keys_one_next ON signing_keys (status) WHERE status = 'next';

-- Cleanup looks for retired keys by the time they were retired.
CREATE INDEX ix_signing_keys_retired_at ON signing_keys (retired_at) WHERE status = 'retired';
