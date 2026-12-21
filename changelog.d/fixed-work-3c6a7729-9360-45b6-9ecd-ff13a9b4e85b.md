---
headline: Review fix history shows which push failed CI
---
- Each round distinguishes checks from findings. When CI prevents review, the round shows
  both commits and marks the remaining count as unknown.
- Check repair builds receive separate diagnostics for each failed job and identify missing
  logs. Round history shows job names and keeps diagnostic text private.
- Blocked check repairs return to Review with a reason and a Stop action. The pull request
  stays open and unresolved changes stay unpublished.
