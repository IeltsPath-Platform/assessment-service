ALTER TABLE assessment_results ADD COLUMN refundable boolean NOT NULL DEFAULT false;
UPDATE assessment_results SET refundable = partial;
ALTER TABLE mock_examiner_reviews ALTER COLUMN credit_key DROP NOT NULL;
