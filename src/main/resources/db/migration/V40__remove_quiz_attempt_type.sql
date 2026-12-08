-- The QUIZ attempt type is gone. Stop with a clear message rather than lose or rewrite attempts a learner has taken.
DO $$
DECLARE
    quiz_attempts BIGINT;
BEGIN
    SELECT count(*) INTO quiz_attempts FROM assessment_attempts WHERE attempt_type = 'QUIZ';
    IF quiz_attempts > 0 THEN
        RAISE EXCEPTION 'Cannot remove the QUIZ attempt type: % attempt(s) of that type exist. Review or delete them first.',
            quiz_attempts;
    END IF;
END $$;

ALTER TABLE assessment_attempts DROP CONSTRAINT chk_assessment_attempts_type;
ALTER TABLE assessment_attempts
    ADD CONSTRAINT chk_assessment_attempts_type
    CHECK (attempt_type IN ('PLACEMENT', 'OFFICIAL_PRACTICE', 'MOCK', 'TOPIC_GATE', 'COURSE_GATE'));
