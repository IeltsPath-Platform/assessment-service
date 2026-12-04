-- A Mentor review nobody grades is not left open for ever. The learner is warned once, a day after being told it is late,
-- and the review is closed by the system when the grace period ends. The moments are kept on the job so neither step is
-- repeated; the warning mark is cleared when the job is handed to another examiner (their clock starts again).
ALTER TABLE grading_jobs ADD COLUMN expiry_warned_at TIMESTAMPTZ;
ALTER TABLE grading_jobs ADD COLUMN auto_cancelled_at TIMESTAMPTZ;

CREATE INDEX idx_grading_jobs_expiry ON grading_jobs (requested_at)
    WHERE grading_mode = 'HUMAN' AND status IN ('QUEUED', 'PROCESSING')
      AND requested_examiner_id IS NOT NULL AND human_review_submission_id IS NOT NULL;
