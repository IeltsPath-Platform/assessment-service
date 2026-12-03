-- Audio an examiner records as "a better way to say it" for one question of a Speaking review. The object key goes into the review's
-- speaking_detail once the review is finished; this table only tracks each upload so the file can be deleted after the retention
-- period, including a take the examiner replaced or never used.
CREATE TABLE human_review_model_answers (
    id          UUID PRIMARY KEY,
    examiner_id UUID         NOT NULL,
    object_key  VARCHAR(300) NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at  TIMESTAMPTZ
);

CREATE INDEX idx_human_review_model_answers_due ON human_review_model_answers (created_at) WHERE deleted_at IS NULL;
