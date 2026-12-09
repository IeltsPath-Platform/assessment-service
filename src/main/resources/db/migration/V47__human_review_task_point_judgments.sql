ALTER TABLE human_review_submissions ADD COLUMN task_point_judgments jsonb;

ALTER TABLE human_review_submissions ADD CONSTRAINT chk_human_review_task_point_judgments CHECK (
    task_point_judgments IS NULL OR (
        completed_at IS NOT NULL AND skill = 'WRITING' AND task IS NOT NULL AND task IN ('TASK_1', 'TASK_2')
        AND source IN ('LESSON', 'PRACTICE') AND jsonb_typeof(task_point_judgments) = 'array'
        AND jsonb_array_length(task_point_judgments) BETWEEN 1 AND 4));
