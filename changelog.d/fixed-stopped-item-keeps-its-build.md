---
headline: A stopped work item no longer keeps its build for ever
---
- When you stop a work item at a gate, or its build fails for good, the run worker is now told. The build that waited
  shows Cancelled, and its workspace is removed after the retention (`SPIRE_RUN_HELD_RETENTION`, 7 days). Before, it
  stayed ready, and kept its volume or its claim, until the ticket was closed.
- A land fix that is handed to the operator ends its unpushed build in the same way.
- After a merge or a close, the orchestrator no longer sends a build that was replaced by a retry or a later step the
  same message every 5 seconds for ever.
- Items that were stopped before the upgrade are not told: close their tickets to release their work.
