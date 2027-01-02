ALTER TABLE harness_catalogue
    ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0 CHECK (retry_count BETWEEN 0 AND 3),
    ADD COLUMN retry_due_at TIMESTAMPTZ;

UPDATE harness_catalogue
   SET retry_due_at = failed_at + interval '1 minute'
 WHERE failed_at IS NOT NULL;
