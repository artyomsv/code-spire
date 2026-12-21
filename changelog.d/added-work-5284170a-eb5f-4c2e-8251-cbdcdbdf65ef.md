---
headline: Viewers and administrators can filter work items by repository through the API
---
- `GET /api/work-items/repositories` lists each repository once, including those with only
  disabled sources or no work items. Work source settings remain restricted to administrators.
- Pass the repository key as `repo` to `GET /api/work-items` to limit rows, totals and workflow
  counts to that repository. Counts include every status even when the current filter matches nothing.
