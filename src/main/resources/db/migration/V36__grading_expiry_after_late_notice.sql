-- A Mentor review is closed 48 hours after the learner was told it was late, so the clock is overdue_notified_at and no
-- separate warning is sent: the warning mark of the earlier design goes, and the index follows the new clock.
ALTER TABLE grading_jobs DROP COLUMN expiry_warned_at;

DROP INDEX idx_grading_jobs_expiry;
CREATE INDEX idx_grading_jobs_expiry ON grading_jobs (overdue_notified_at)
    WHERE grading_mode = 'HUMAN' AND status IN ('QUEUED', 'PROCESSING')
      AND requested_examiner_id IS NOT NULL AND human_review_submission_id IS NOT NULL
      AND overdue_notified_at IS NOT NULL;
