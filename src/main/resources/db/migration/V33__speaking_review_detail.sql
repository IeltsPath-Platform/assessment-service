-- What an examiner adds to a Speaking review beyond the four bands: notes pinned to a moment of a recording, a comment and a
-- better way to say it for each question, and a structured summary (strengths, what to fix first, how to reach the next band).
-- One JSON object, only for Speaking; its shape is checked by the service, the database keeps the guard on the skill.
ALTER TABLE human_review_submissions ADD COLUMN speaking_detail JSONB;

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_speaking_detail
    CHECK (speaking_detail IS NULL OR (skill = 'SPEAKING' AND jsonb_typeof(speaking_detail) = 'object'));
