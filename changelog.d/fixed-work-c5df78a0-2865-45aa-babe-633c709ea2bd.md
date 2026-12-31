---
headline: A work item ends when its ticket is closed outside the factory
refs: artyomsv/code-spire#810, artyomsv/code-spire#832
---
- An item that waits, is suspended or is stopped ends as **Completed** when its ticket is closed on GitHub, GitLab or Jira. Its open
  decisions leave the list and stay in the history. This also happens to old items, soon after the update.
- Nothing ends while a run works, a pull request of the item is open or was merged by hand, or the result of a push or a merge is not
  known. The app looks again on each scan.
- A finished build of such an item that was not published is removed later.
- An administrator can start the item again after the ticket was opened again. Opening the ticket alone starts nothing. A ticket that is
  closed again in that moment stops the start.
- Jira uses the category of a status, so a renamed or translated status works too.
