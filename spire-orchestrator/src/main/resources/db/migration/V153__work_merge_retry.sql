-- Stop can withdraw a retry while an earlier authorized merge is still in flight.
ALTER TABLE work_land_effect ADD COLUMN prior_merge_pending boolean NOT NULL DEFAULT false;
UPDATE work_land_effect SET prior_merge_pending=true
WHERE method IS NOT NULL AND state IN ('checking','waiting_checks');
