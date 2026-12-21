---
headline: Automatic review repairs failed checks when CI skips a factory pull request
---
- Each round distinguishes checks from findings. When CI prevents review, the round shows
  both commits and marks the remaining count as unknown.
- Check repair builds receive separate diagnostics for each failed job and identify missing
  logs. Round history shows check numbers and keeps job names and diagnostic text private.
- Blocked check repairs return to Review with a reason and a Stop action. The pull request
  stays open and unresolved changes stay unpublished.
- Review `auto` can repair each failed commit once within the item's limits, even with verdict
  labels off. After verification it pushes to the same branch and requests review again.
  Review `approve` still waits.
