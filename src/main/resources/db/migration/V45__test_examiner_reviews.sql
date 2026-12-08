CREATE TABLE test_examiner_reviews (
    review_submission_id uuid PRIMARY KEY REFERENCES human_review_submissions(id) ON DELETE CASCADE,
    attempt_id uuid NOT NULL REFERENCES assessment_attempts(id),
    attempt_item_id uuid REFERENCES attempt_items(id),
    skill varchar(16) NOT NULL CHECK (skill IN ('WRITING', 'SPEAKING')),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE NULLS NOT DISTINCT (attempt_id, skill, attempt_item_id)
);
