---
headline: Kafka consumers retry a stalled fetch at the same offset
refs: artyomsv/code-spire#749
---
- After ten seconds of observed unread data without progress, an active reader retries once at its
  next offset. Keep the broker restart workaround until live recovery is verified.
- The orchestrator and both workers sample every five seconds and verify a readable record
  before retrying. After one minute of confirmed unread work, liveness and aggregate health
  report DOWN with the service, channel, partition and elapsed seconds.
- During drain the run worker stops checking each channel it leaves and keeps monitoring
  control messages, build-store notices and harness-image commands.
