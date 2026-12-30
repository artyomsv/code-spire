---
headline: Dead letters stay available for manual replay after a database outage
---
- The orchestrator retries storage every five seconds during an outage. After database access
  returns, inspect the pending result in Settings → Dead-letter and replay it manually.
- If Kafka delivers the same dead letter again after storage, the dashboard keeps the original
  entry, timestamps and decision. Separate Kafka records with identical content still appear separately.
- When PostgreSQL rejects a dead letter's content, the orchestrator skips it and continues.
  Retry and rejection logs identify the Kafka topic, partition, offset, exception class and
  SQLSTATE when available. They omit record contents and database error messages.
- Waiting more than 60 seconds for dead-letter storage no longer makes the messaging channel
  unhealthy. Database outages still affect readiness.
