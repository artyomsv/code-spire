-- The names of all labels of the ticket as the tracker last gave them (artyomsv/code-spire#644, ADR-043 amended), for the
-- search of the Work items list. A JSON array, encrypted by WorkItemTitles under the AAD work-item:<id>:labels. NULL until a
-- scan, a label delivery or a check of the ticket observes it; an empty array says that the ticket has no label.
--
-- They are seen by the same reads as the title, so title_account of V172 and the times below decide on both. Changed labels
-- send the item's id and an open search runs again. Encrypting the same names twice gives other bytes, so the writer keeps
-- the stored bytes of unchanged labels.
DROP TRIGGER work_item_changed_work_item_update ON work_item;
DROP TRIGGER work_item_changed_work_source_update ON work_source;
ALTER TABLE work_item ADD COLUMN labels BYTEA;

-- What the stored title and the stored labels are from: when the read that gave them began, and for the labels the tracker's
-- own time of the ticket's last change then, as title_changed_at is for the title. Only a read that carries the value moves
-- its times, so a read without labels cannot discard labels that a slightly older read brings.
ALTER TABLE work_item ADD COLUMN title_read_at TIMESTAMPTZ;
ALTER TABLE work_item ADD COLUMN labels_read_at TIMESTAMPTZ;
ALTER TABLE work_item ADD COLUMN labels_changed_at TIMESTAMPTZ;

-- Whether the account may see them. Each is when a read of the tracker began, by this database's clock, and only moves
-- forward, so it does not matter which of two reads is noted first. They replace the two flags of V172.
ALTER TABLE work_item ADD COLUMN title_seen_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity';
ALTER TABLE work_item ADD COLUMN title_refused_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity';
ALTER TABLE work_source ADD COLUMN titles_refused_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity';

-- What was shown stays shown, and what was hidden stays hidden until the ticket is seen again.
UPDATE work_item SET title_seen_at = now() WHERE title IS NOT NULL AND NOT title_refused;
UPDATE work_item SET title_refused_at = now() WHERE title_refused;
UPDATE work_source SET titles_refused_at = now() WHERE titles_refused;
ALTER TABLE work_item DROP COLUMN title_refused;
ALTER TABLE work_source DROP COLUMN titles_refused;

-- The rule, for the queries of WorkItemTitles and for the notices below: the newest good read of the ticket began after the
-- newest refusal of the ticket and after the newest refusal of the whole source. Of two that began together the refusal wins.
CREATE FUNCTION title_shown(seen TIMESTAMPTZ, refused TIMESTAMPTZ, source_refused TIMESTAMPTZ) RETURNS BOOLEAN
    LANGUAGE sql IMMUTABLE AS 'SELECT seen > GREATEST(refused, source_refused)';

-- The update triggers of V172 and V179. The times are bookkeeping: every read moves them, and no screen shows them.
CREATE TRIGGER work_item_changed_work_item_update AFTER UPDATE ON work_item FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{activity_polled_at,slot_reserved,title_changed_at,title_checked_at,title_read_at,labels_read_at,labels_changed_at,title_seen_at,title_refused_at}'::text[]
          IS DISTINCT FROM to_jsonb(NEW) - '{activity_polled_at,slot_reserved,title_changed_at,title_checked_at,title_read_at,labels_read_at,labels_changed_at,title_seen_at,title_refused_at}'::text[])
    EXECUTE FUNCTION notify_work_item_changed('id');
CREATE TRIGGER work_item_changed_work_source_update AFTER UPDATE ON work_source FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot,titles_refused_at}'::text[]
          IS DISTINCT FROM to_jsonb(NEW) - '{health,checked_at,scan_cursor,scan_requested,scan_batch,scan_next_cursor,scan_pass_started_at,scan_pass_since,scan_pass_basis,scan_incomplete,scan_watermark,scan_watermark_basis,scan_full_at,scan_full_requested_at,scan_resume_at,scan_spent,scan_spent_since,scan_bot,titles_refused_at}'::text[])
    EXECUTE FUNCTION notify_work_items_changed();

-- A time sends a notice only when it shows or hides something. The search path is the one of this migration, because a
-- trigger runs with the path of whoever writes the row.
CREATE FUNCTION notify_work_item_title_shown() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
DECLARE
    source_refused TIMESTAMPTZ;
BEGIN
    SELECT titles_refused_at INTO source_refused FROM work_source WHERE id = NEW.source_id;
    IF title_shown(OLD.title_seen_at, OLD.title_refused_at, source_refused)
            IS DISTINCT FROM title_shown(NEW.title_seen_at, NEW.title_refused_at, source_refused) THEN
        PERFORM pg_notify('work_item_changed', NEW.id);
    END IF;
    RETURN NULL;
END;
$$;
CREATE TRIGGER work_item_changed_work_item_title AFTER UPDATE ON work_item FOR EACH ROW
    WHEN (NEW.title IS NOT NULL
          AND (OLD.title_seen_at IS DISTINCT FROM NEW.title_seen_at OR OLD.title_refused_at IS DISTINCT FROM NEW.title_refused_at))
    EXECUTE FUNCTION notify_work_item_title_shown();

CREATE FUNCTION notify_work_source_titles_hidden() RETURNS trigger LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM work_item w WHERE w.source_id = NEW.id AND w.title IS NOT NULL
            AND title_shown(w.title_seen_at, w.title_refused_at, OLD.titles_refused_at)
            AND NOT title_shown(w.title_seen_at, w.title_refused_at, NEW.titles_refused_at)) THEN
        PERFORM pg_notify('work_item_changed', '*');
    END IF;
    RETURN NULL;
END;
$$;
CREATE TRIGGER work_item_changed_work_source_titles AFTER UPDATE ON work_source FOR EACH ROW
    WHEN (OLD.titles_refused_at IS DISTINCT FROM NEW.titles_refused_at)
    EXECUTE FUNCTION notify_work_source_titles_hidden();
