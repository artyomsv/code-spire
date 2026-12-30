-- Posting can temporarily replace the outcome explanation with a retry or failure message.
ALTER TABLE review_post_pending ADD COLUMN outcome_note text;

UPDATE review_post_pending p SET outcome_note = s.note
  FROM review_status s WHERE (p.review_id, p.commit_sha, p.run_token) = (s.review_id, s.commit_sha, s.run_token)
   AND s.post_state = 'pending' AND s.note NOT IN ('Review posting failed. Retrying.', 'Retrying the saved review post.');

-- A command acknowledged by the broker can still lose its worker result during the upgrade.
UPDATE review_status SET retry_at = greatest(now() + interval '2 minutes', post_resume_at)
 WHERE post_state = 'pending' AND retry_at IS NULL AND status = 'reviewing' AND archived_at IS NULL;
