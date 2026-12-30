---
headline: New and retained dead-letter payloads are encrypted in PostgreSQL
---
- Stop all old orchestrators before upgrading. Older writers cannot insert into the new schema.
  Startup encrypts retained messages across all statuses. If interrupted, restart with the same
  keyset to resume from the last committed batch.
