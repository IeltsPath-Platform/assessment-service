CREATE TABLE mock_examiner_credit_intents (
    id UUID PRIMARY KEY,
    attempt_id UUID NOT NULL REFERENCES assessment_attempts(id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    skill VARCHAR(20) NOT NULL CHECK (skill IN ('WRITING', 'SPEAKING')),
    examiner_id UUID NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'OPENED', 'REFUND_PENDING', 'CLOSED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX uq_mock_examiner_active_intent ON mock_examiner_credit_intents(attempt_id, skill)
    WHERE status <> 'CLOSED';
CREATE TABLE mock_examiner_credit_work (
    credit_key UUID PRIMARY KEY,
    intent_id UUID NOT NULL REFERENCES mock_examiner_credit_intents(id) ON DELETE CASCADE,
    attempt_item_id UUID,
    review_snapshot JSONB NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'SPENT', 'REFUND_PENDING', 'CLOSED'))
);
CREATE INDEX idx_mock_examiner_credit_work_intent ON mock_examiner_credit_work(intent_id);
-- Previously opened reviews keep their original keys and need no replay snapshot, only refund recovery.
INSERT INTO mock_examiner_credit_intents(id, attempt_id, user_id, skill, examiner_id, status)
SELECT md5('mock-examiner-existing:' || m.attempt_id || ':' || m.skill)::uuid, m.attempt_id, a.user_id, m.skill,
       COALESCE(MIN(j.requested_examiner_id::text)::uuid, '00000000-0000-0000-0000-000000000000'::uuid), 'OPENED'
FROM mock_examiner_reviews m JOIN assessment_attempts a ON a.id=m.attempt_id
JOIN grading_jobs j ON j.human_review_submission_id=m.review_submission_id
GROUP BY m.attempt_id, a.user_id, m.skill;
INSERT INTO mock_examiner_credit_work(credit_key, intent_id, attempt_item_id, review_snapshot, status)
SELECT m.credit_key, md5('mock-examiner-existing:' || m.attempt_id || ':' || m.skill)::uuid,
       m.attempt_item_id, '{}'::jsonb, CASE WHEN j.status='CANCELLED' THEN 'REFUND_PENDING' ELSE 'SPENT' END
FROM mock_examiner_reviews m JOIN grading_jobs j ON j.human_review_submission_id=m.review_submission_id;
