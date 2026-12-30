---
headline: New dead-letter payloads are encrypted in PostgreSQL
---
- Stop all old orchestrators before upgrading. Older writers cannot insert into the new schema.
  Previously retained messages remain in plaintext until migrated, even after replay or discard.
