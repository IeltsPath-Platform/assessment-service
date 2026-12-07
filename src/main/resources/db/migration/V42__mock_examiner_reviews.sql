-- A learner may ask an examiner to grade a mock exam's Writing or Speaking again. The request is a standalone human
-- review like the ones of practice work, with its own source, and this table ties it back to the attempt and to the credit
-- that paid for it: one review per essay for Writing, one for all recordings for Speaking.
ALTER TABLE human_review_submissions DROP CONSTRAINT human_review_submissions_source_check;
ALTER TABLE human_review_submissions ADD CONSTRAINT human_review_submissions_source_check
    CHECK (source IN ('LESSON', 'PRACTICE', 'MOCK'));

CREATE TABLE mock_examiner_reviews (
    review_submission_id UUID PRIMARY KEY REFERENCES human_review_submissions(id) ON DELETE CASCADE,
    attempt_id UUID NOT NULL REFERENCES assessment_attempts(id) ON DELETE CASCADE,
    skill VARCHAR(20) NOT NULL CHECK (skill IN ('WRITING', 'SPEAKING')),
    attempt_item_id UUID,
    credit_key UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_mock_examiner_reviews_attempt ON mock_examiner_reviews (attempt_id, skill);
