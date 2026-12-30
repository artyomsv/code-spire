---
headline: New and retained dead-letter payloads are encrypted in PostgreSQL
---
- Stop all old orchestrators before upgrading. During rolling overlap, older writers can still insert
  plaintext. A sweep runs every minute to encrypt late arrivals.
  Startup encrypts retained messages across all statuses. If interrupted, restart with the same
  keyset to resume from the last committed batch.
- Verify that `SELECT count(*) FROM dlq_entry WHERE payload_encrypted IS FALSE` returns zero.
  Replay and discard retain encrypted values. Historical backups may still contain plaintext.
- Concurrent replays of the same entry wait for the first attempt. If it succeeds, the next
  request returns a conflict. A failed send leaves the entry pending. Check for prior delivery
  before retrying after a lost acknowledgement or database failure.
