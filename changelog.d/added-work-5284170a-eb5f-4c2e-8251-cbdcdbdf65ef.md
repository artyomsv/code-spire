---
headline: Viewers and administrators can share Work items links filtered by repository
---
- `GET /api/work-items/repositories` lists each repository once, including those with only
  disabled sources or no work items. Work source settings remain restricted to administrators.
- Pass the repository key as `repo` to `GET /api/work-items` to limit rows, totals and workflow
  counts to that repository. Counts include every status even when the current filter matches nothing.
- Work items links preserve the repository, status and page. Refresh and live updates keep
  the list and the Needs you banner focused on that repository.
