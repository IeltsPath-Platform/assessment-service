-- Essay grading results of every Assessment test, not only the placement test.
ALTER TABLE consumed_placement_writing_events RENAME TO consumed_essay_grading_events;
