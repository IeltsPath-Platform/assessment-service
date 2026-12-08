-- One row per mock start request Learning made, so a repeated request (a timeout, a second tab) returns the attempt it
-- already opened instead of opening another. The row goes with its attempt.
CREATE TABLE mock_attempt_starts (
    request_id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    attempt_id UUID NOT NULL REFERENCES assessment_attempts (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX mock_attempt_starts_by_attempt ON mock_attempt_starts (attempt_id);