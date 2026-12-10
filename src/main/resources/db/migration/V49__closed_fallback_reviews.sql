ALTER TABLE human_review_submissions ADD COLUMN fallback_closed BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE human_review_submissions DROP CONSTRAINT IF EXISTS human_review_submissions_source_submission_id_key;
CREATE UNIQUE INDEX uq_human_review_active_source ON human_review_submissions(source_submission_id)
    WHERE NOT fallback_closed;
ALTER TABLE human_review_submissions ADD CONSTRAINT ck_fallback_closed_source
    CHECK (NOT fallback_closed OR source IN ('LESSON', 'PRACTICE'));
