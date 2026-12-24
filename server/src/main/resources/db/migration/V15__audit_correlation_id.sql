-- Which request wrote this row: the same id is in that request's log lines and in the X-Correlation-Id header of its
-- answer, so one request can be followed across all three. Empty for rows from before this version and for scheduled
-- jobs. Adding an empty column changes no existing row, so the append-only trigger and history are untouched.
ALTER TABLE audit_events
    ADD COLUMN correlation_id UUID;
