-- Keep the delivery phase even if the encrypted command disappears. Never schedule a historical failure.
ALTER TABLE review_status ADD COLUMN post_state TEXT CHECK (post_state IN ('pending', 'failed', 'posted'));

UPDATE review_status s
   SET post_state = CASE WHEN lower(s.status) = 'failed' THEN 'failed' ELSE 'pending' END
  FROM review_post_pending p
 WHERE (s.review_id, s.commit_sha, s.run_token) = (p.review_id, p.commit_sha, p.run_token);

-- V142 could fail to save the command but still schedule a posting retry.
UPDATE review_status SET post_state = 'pending'
 WHERE post_state IS NULL AND retry_at IS NOT NULL AND lower(status) = 'reviewing'
   AND note LIKE 'Transient failure at post-comments — retrying%';

-- A new header or forced re-run supersedes the previous claim in the same transaction.
CREATE FUNCTION retire_review_post() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM review_post_pending
     WHERE review_id = OLD.review_id AND commit_sha = OLD.commit_sha AND run_token = OLD.run_token;
    NEW.post_state := NULL;
    NEW.retry_at := NULL;
    RETURN NEW;
END;
$$;

CREATE TRIGGER retire_review_post BEFORE UPDATE OF commit_sha, run_token ON review_status
FOR EACH ROW WHEN (OLD.commit_sha IS DISTINCT FROM NEW.commit_sha OR OLD.run_token IS DISTINCT FROM NEW.run_token)
EXECUTE FUNCTION retire_review_post();
