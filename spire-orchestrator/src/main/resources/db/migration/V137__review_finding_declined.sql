-- Round-aware re-review, slice 3 (docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md §5).
--
-- A declined finding is closed: a person with push access said it is wrong, intentional or out of scope (a reconcile
-- that acknowledged their reply, a reply the bot withdrew, or the bot's thread resolved by them). The row keeps how
-- (RECONCILE, REPLY, THREAD_RESOLVED) and who: the forge's stable user id, never a handle or an email. NULL on every
-- existing row and on every finding nobody declined.
ALTER TABLE review_finding ADD COLUMN declined_source TEXT;
ALTER TABLE review_finding ADD COLUMN declined_by TEXT;
