-- The ticket's title as the tracker last gave it (artyomsv/code-spire#643, ADR-043 amended). Encrypted by WorkItemTitles
-- under the AAD work-item:<id>:title. NULL until a scan or a label delivery observes the ticket: the screens then show its
-- number. The body and the comments of a ticket are still not stored.
--
-- title_changed_at is the tracker's own time of the ticket's last change when the title was read. Two reads can finish in
-- the wrong order, and it is what keeps the older one from replacing the newer title.
--
-- title_account is who saw the title: <scm_provider.id>:<bot_account_id>:<SHA-256 of the encrypted token>. A title is shown
-- only while the source still reads its tracker with that account and token, because another one, also a new token of the
-- same bot, may not be allowed to read the ticket.
ALTER TABLE work_item ADD COLUMN title BYTEA;
ALTER TABLE work_item ADD COLUMN title_changed_at TIMESTAMPTZ;
ALTER TABLE work_item ADD COLUMN title_account TEXT;

-- When a scan's list or a read of the ticket last answered for this title, or its last check failed for another reason than
-- access. After each scan pass WorkTitleRecheck reads the tickets with the oldest time that the pass did not return.
ALTER TABLE work_item ADD COLUMN title_checked_at TIMESTAMPTZ;

-- The tracker refused the present account the ticket, or the whole repository or project: 401, 404, 410, or a 403 that is
-- no rate limit. The titles stay stored and are not shown until a later read succeeds (WorkTitleAccess).
ALTER TABLE work_item ADD COLUMN title_refused BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE work_source ADD COLUMN titles_refused BOOLEAN NOT NULL DEFAULT FALSE;

-- The update trigger of V104 with two more bookkeeping columns. A changed title is shown, so it sends the item's id; a
-- comment on the ticket moves title_changed_at alone, and no screen shows that; title_checked_at moves at every scan. Encrypting the same title twice gives
-- other bytes, so the writer keeps the stored bytes of an unchanged title, or every scan would send a notice.
DROP TRIGGER work_item_changed_work_item_update ON work_item;
CREATE TRIGGER work_item_changed_work_item_update AFTER UPDATE ON work_item FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{activity_polled_at,slot_reserved,title_changed_at,title_checked_at}'::text[]
          IS DISTINCT FROM to_jsonb(NEW) - '{activity_polled_at,slot_reserved,title_changed_at,title_checked_at}'::text[])
    EXECUTE FUNCTION notify_work_item_changed('id');
