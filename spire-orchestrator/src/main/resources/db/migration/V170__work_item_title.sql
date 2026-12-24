-- The ticket's title as the tracker last gave it (artyomsv/code-spire#643, ADR-043 amended). Encrypted by WorkItemTitles
-- under the AAD work-item:<id>:title. NULL until a scan or a label delivery observes the ticket: the screens then show its
-- number. The body and the comments of a ticket are still not stored.
--
-- The change feed needs nothing new: the update trigger of V104 sends the item's id for every column that it does not
-- name as bookkeeping, and a title is shown. Encrypting the same title twice gives other bytes, so a writer must compare
-- the titles first, or every scan would send a notice.
ALTER TABLE work_item ADD COLUMN title BYTEA;
