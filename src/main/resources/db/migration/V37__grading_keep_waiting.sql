-- A learner told the examiner is late may choose to keep waiting for them. The choice is kept on the job, so it holds on any
-- device and tells a learner who answered from one who did nothing: only the latter has the review closed for them. It is
-- cleared when the job is handed to another examiner, whose own deadline then starts.
ALTER TABLE grading_jobs ADD COLUMN kept_waiting_at TIMESTAMPTZ;
