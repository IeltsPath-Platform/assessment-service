-- The package's title when the attempt started, so a result notice can name the test. Older attempts keep null.
ALTER TABLE assessment_attempts ADD COLUMN package_title TEXT;
