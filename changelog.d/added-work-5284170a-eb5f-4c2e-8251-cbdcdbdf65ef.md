---
headline: Viewers and administrators can filter Work items by repository and share the view
---
- Choose **Repository** on Work items to see each repository with a work source, even if
  its sources are disabled or it has no items. Choosing one or returning to **All repositories**
  keeps the status and starts at page one. Repositories with the same name show their forge type,
  and their forge host when the type is the same too. Only administrators can access work source settings.
- Pass the repository key as `repo` to `GET /api/work-items` to limit rows, totals and workflow
  counts to that repository. Counts include every status even when the current filter matches nothing.
- Work items links preserve the repository, status and page. Refresh and live updates keep
  the list and the Needs you banner focused on that repository.
