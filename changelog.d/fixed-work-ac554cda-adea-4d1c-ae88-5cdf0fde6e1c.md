---
headline: Kafka consumers retry a stalled fetch at the same offset
refs: artyomsv/code-spire#749
---
- After ten seconds of observed unread data without progress, an active reader retries once at its
  next offset. Keep the broker restart workaround until live recovery is verified.
