-- A versioned local read projection; it never changes grading history or claim ownership.
CREATE TABLE staff_directory (
    user_id uuid PRIMARY KEY,
    display_name varchar(255),
    folded_name text NOT NULL DEFAULT '',
    deleted boolean NOT NULL,
    revision bigint NOT NULL CHECK (revision >= 0),
    event_id uuid,
    occurred_at timestamptz NOT NULL,
    reconciled_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX staff_directory_reconcile_idx ON staff_directory(reconciled_at,user_id);
CREATE TABLE staff_directory_sync (
    user_id uuid PRIMARY KEY,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_until timestamptz,
    lease_token uuid
);
CREATE INDEX staff_directory_sync_due_idx ON staff_directory_sync(next_attempt_at,user_id);
CREATE INDEX staff_directory_sync_lease_idx ON staff_directory_sync(lease_token,user_id) WHERE lease_token IS NOT NULL;
CREATE INDEX grading_jobs_search_requested_idx ON grading_jobs(grading_mode,COALESCE(requested_at,created_at),created_at,id);
CREATE INDEX grading_jobs_search_completed_idx ON grading_jobs(assigned_examiner_id,completed_at DESC,id DESC)
    WHERE status='COMPLETED' AND grading_mode='HUMAN';
