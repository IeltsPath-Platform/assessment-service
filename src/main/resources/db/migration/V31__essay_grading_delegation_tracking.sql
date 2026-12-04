-- Which request asked Learning to grade a job, and how many times it was sent. A job nobody answers is sent again with
-- the same request id (Learning applies one request once), and after the last send the essay goes to an examiner.
ALTER TABLE grading_jobs ADD COLUMN delegation_event_id UUID;
ALTER TABLE grading_jobs ADD COLUMN delegation_attempts INTEGER NOT NULL DEFAULT 0;

CREATE INDEX idx_grading_jobs_delegated_silent ON grading_jobs (processing_started_at)
    WHERE grading_mode = 'AI' AND status = 'PROCESSING';
