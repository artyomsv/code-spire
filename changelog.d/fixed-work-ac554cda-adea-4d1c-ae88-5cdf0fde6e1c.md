---
headline: Kafka consumers retry a stalled fetch at the same offset
refs: artyomsv/code-spire#749
---
- After ten seconds of observed unread data without progress, an active reader retries once at its
  next offset. Keep the broker restart workaround until live recovery is verified.
- The orchestrator and review worker sample every five seconds and verify a readable record
  before retrying. After one minute of confirmed unread work, liveness and aggregate health
  report DOWN with the service, channel, partition and elapsed seconds.
