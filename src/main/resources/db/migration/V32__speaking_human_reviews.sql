-- A standalone examiner review can now be for a Speaking practice answer. Writing reviews keep their shape: essay text
-- and task. A Speaking review keeps the learner's recordings instead: one entry per answered question, each with the
-- object key of the stored audio, so only the examiner the learner chose can be given a signed URL to listen.
ALTER TABLE human_review_submissions
    ADD COLUMN skill VARCHAR(20) NOT NULL DEFAULT 'WRITING' CHECK (skill IN ('WRITING', 'SPEAKING')),
    ADD COLUMN recordings JSONB;

ALTER TABLE human_review_submissions
    ALTER COLUMN essay_text DROP NOT NULL,
    ALTER COLUMN task DROP NOT NULL;

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_skill_shape CHECK (
    (skill = 'WRITING' AND essay_text IS NOT NULL AND task IS NOT NULL AND recordings IS NULL)
    OR (skill = 'SPEAKING' AND essay_text IS NULL AND task IS NULL AND annotations IS NULL
        AND recordings IS NOT NULL AND jsonb_typeof(recordings) = 'array' AND jsonb_array_length(recordings) > 0));
