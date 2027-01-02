---
headline: Kafka consumers retry a stalled fetch and report sustained unread work
refs: artyomsv/code-spire#749
---
- The orchestrator and both workers sample every five seconds. After ten seconds without
  progress and confirmation of a readable record, an active reader retries once at its next offset.
- After one minute of confirmed unread work, liveness and aggregate health report DOWN
  with the service, channel, partition and elapsed seconds. Delivery clears the alarm.
  Idle readers and partitions awaiting acknowledgement do not trigger it.
- During drain the run worker stops checking each channel it leaves and keeps monitoring
  control messages, build-store notices and harness-image commands.
- Live recovery remains unverified. Keep restarting the orchestrator and run worker after
  each broker restart on unverified installations. Check fresh receipts even with health UP.
