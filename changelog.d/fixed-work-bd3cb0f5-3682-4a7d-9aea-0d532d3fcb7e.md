---
headline: Redelivered dead letters keep one dashboard entry and its replay or discard decision
---
- If Kafka delivers the same dead letter again after storage, the dashboard keeps the original
  entry, timestamps and decision. Separate Kafka records with identical content still appear separately.
- When PostgreSQL rejects a dead letter's content, the orchestrator skips it and continues.
  The error log omits record contents and database error details.
- Waiting more than 60 seconds for dead-letter storage no longer makes the messaging channel
  unhealthy. Database outages still affect readiness.
