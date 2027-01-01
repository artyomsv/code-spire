-- An unreachable image has a failure time but no observation of its contents.
ALTER TABLE harness_catalogue
    ADD COLUMN failed_at TIMESTAMPTZ,
    ALTER COLUMN observed_at DROP NOT NULL;

UPDATE harness_catalogue
   SET failed_at = observed_at, observed_at = NULL
 WHERE status = 'IMAGE_UNAVAILABLE';
