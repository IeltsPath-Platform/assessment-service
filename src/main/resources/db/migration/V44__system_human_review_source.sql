ALTER TABLE human_review_submissions DROP CONSTRAINT human_review_submissions_source_check;
ALTER TABLE human_review_submissions ADD CONSTRAINT human_review_submissions_source_check
    CHECK (source IN ('LESSON', 'PRACTICE', 'MOCK', 'TEST'));

CREATE INDEX idx_grading_jobs_system_pool ON grading_jobs (status, created_at, id)
    WHERE grading_mode = 'HUMAN' AND human_review_submission_id IS NOT NULL
      AND requested_examiner_id IS NULL
      AND reason IN ('LLM_FAILED', 'LLM_QUOTA', 'LLM_NOT_CONFIGURED', 'COURSE_GATE_POLICY');
