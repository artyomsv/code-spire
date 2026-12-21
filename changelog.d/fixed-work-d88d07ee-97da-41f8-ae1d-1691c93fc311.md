---
headline: Administrators can stop a stranded work item even after its label is removed
---
- The Stop API now works for an invalid plan even when the tracker or forge is unavailable.
  It records the operator and note, releases the slot, withdraws the open decision and queues
  holds for builds. Any open pull request stays open.
