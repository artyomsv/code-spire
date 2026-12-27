---
headline: Administrators can stop a stranded work item even after its label is removed
---
- Administrators can choose **Stop work item** on the detail page of any item except
  completed or stopped items. Enter a **Stop note** and confirm the displayed revision.
  This works for an invalid plan even when the tracker or forge is unavailable.
  It records the operator and note, withdraws the open decision and cancels the builds of the item.
  Their work that was not published is deleted later. Any open pull request stays open.
- While a restart closes the old pull request, Stop is refused. Finish that restart first.
- Stop withdraws queued work and takes effect even after a merge is sent. A push, pull
  request or merge already in flight may finish. The item stays stopped as results arrive.
- Stopping a retired item preserves the deletion or transfer in history. Scans and
  operator commands cannot restart work on the original ticket.
- An authorized Reject now stops work even after a profile save, label change or change
  to who may decide. It records the answer once and leaves no replacement verify decision.
- Stop and Reject update **Needs you**, its count and pending decisions without a reload.
  Find the item under **Stopped** and check **Full history** for who ended the work.
