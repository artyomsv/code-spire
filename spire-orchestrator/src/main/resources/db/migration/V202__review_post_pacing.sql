ALTER TABLE review_status
    ADD COLUMN post_revision integer NOT NULL DEFAULT 0,
    ADD COLUMN post_part integer NOT NULL DEFAULT 0,
    ADD COLUMN post_resume_at timestamptz,
    ADD COLUMN post_wait_reason text;

-- Keep the dispatch fence and the visible deadline scoped to the same run as the encrypted hold.
CREATE OR REPLACE FUNCTION retire_review_post() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM review_post_pending
     WHERE review_id = OLD.review_id AND commit_sha = OLD.commit_sha AND run_token = OLD.run_token;
    NEW.post_state := NULL;
    NEW.post_revision := 0;
    NEW.post_part := 0;
    NEW.post_resume_at := NULL;
    NEW.post_wait_reason := NULL;
    NEW.retry_at := NULL;
    RETURN NEW;
END;
$$;
