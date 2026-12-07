-- A short writing answer is graded by an examiner against a checklist, not by band. The review keeps its checklist items in
-- prompt_snapshot->'checklist' (an array of {code, criterion}, written when the review is requested) and the examiner's
-- judgment of every item in the new `checklist` column (an array of {code, judgment}, judgment PASS or FAIL, written when the
-- review is completed). Such a review has no band and no criteria, and no rubric, because Content has no rubric for it.
-- Writing reviews of Task 1 and Task 2, and Speaking reviews, keep their shape.
ALTER TABLE human_review_submissions ADD COLUMN checklist JSONB;

-- The two checks written inline in V14 have generated names, so they are found by what they say and replaced.
DO $$
DECLARE
    old_constraint TEXT;
    replaced INTEGER := 0;
BEGIN
    FOR old_constraint IN
        SELECT conname
        FROM pg_constraint
        WHERE conrelid = 'human_review_submissions'::regclass
          AND contype = 'c'
          AND (pg_get_constraintdef(oid) ILIKE '%TASK_1%'
               OR (pg_get_constraintdef(oid) ILIKE '%completed_at IS NULL%'
                   AND pg_get_constraintdef(oid) ILIKE '%criteria IS NULL%'))
    LOOP
        EXECUTE format('ALTER TABLE human_review_submissions DROP CONSTRAINT %I', old_constraint);
        replaced := replaced + 1;
    END LOOP;
    IF replaced <> 2 THEN
        RAISE EXCEPTION 'Expected to replace the task and completion checks of human_review_submissions, replaced %', replaced;
    END IF;
END $$;

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_task
    CHECK (task IN ('TASK_1', 'TASK_2', 'SHORT'));

ALTER TABLE human_review_submissions ALTER COLUMN rubric_snapshot DROP NOT NULL;

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_rubric_required
    CHECK (rubric_snapshot IS NOT NULL OR COALESCE(task, '') = 'SHORT');

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_checklist_shape
    CHECK (checklist IS NULL OR (COALESCE(task, '') = 'SHORT' AND jsonb_typeof(checklist) = 'array'
                                 AND jsonb_array_length(checklist) > 0));

-- A review is either open (nothing graded), or finished with a band, criteria and feedback, or, for a short writing answer,
-- finished with a checklist and no band or criteria.
ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_completion CHECK (
    (completed_at IS NULL AND band IS NULL AND criteria IS NULL AND error_codes IS NULL AND feedback IS NULL
        AND checklist IS NULL)
    OR (completed_at IS NOT NULL AND band IS NOT NULL AND criteria IS NOT NULL AND error_codes IS NOT NULL
        AND feedback IS NOT NULL AND checklist IS NULL AND COALESCE(task, '') <> 'SHORT')
    OR (completed_at IS NOT NULL AND COALESCE(task, '') = 'SHORT' AND band IS NULL AND criteria IS NULL
        AND error_codes IS NOT NULL AND checklist IS NOT NULL));
