-- The shared outbox relay leases a row with next_attempt_at and fails it for good with failed_at.
-- Rows the old relay had parked (unpublished after its twenty attempts) are failed rows now.
ALTER TABLE outbox_events
    ADD COLUMN failed_at TIMESTAMPTZ,
    ADD COLUMN next_attempt_at TIMESTAMPTZ;

UPDATE outbox_events SET failed_at = now() WHERE published_at IS NULL AND retry_count >= 20;

CREATE INDEX idx_assessment_outbox_due ON outbox_events (created_at, id)
    WHERE published_at IS NULL AND failed_at IS NULL;
