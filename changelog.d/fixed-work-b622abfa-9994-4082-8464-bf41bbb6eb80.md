---
headline: Saving an unchanged repository policy keeps open decisions valid
---
- You can still answer an open decision after saving the same ceiling and label
  mappings, even if you reorder the labels.
- Changing a pinned profile or version, adding a mapping or removing one advances
  the policy revision once per save.
- If policy, approval permissions or applied labels change, approving a stale
  land decision opens a fresh decision when the same reviewed pull request is
  still eligible. Approve it separately on the dashboard or with its full
  ticket command. A delayed pull request review cannot approve it.
- If the current rules prevent a new land decision, the work item explains
  why land must wait. Restore permission and choose Retry land on the same
  reviewed commit, or choose Stop land to leave the pull request open.
- The work item and decision dialog warn when the rules, source account,
  approval permissions or applied labels have changed. Request a new land
  decision without approving or merging, then review the result separately.
- Administrators can choose Recover land on older items stopped by a stale
  decision. It requests a fresh decision or explains why land must wait,
  without rebuilding or merging the pull request.
- If the pull request targets a different base branch after approval, land
  hands control back to you without spending a repair attempt.
