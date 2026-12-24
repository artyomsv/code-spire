---
headline: The Work items list shows every ticket's title, not only its number
refs: artyomsv/code-spire#643
---
- The title is now kept with the work item, encrypted. The list no longer asks GitHub, GitLab or Jira for each row, so it is there at
  once and does not use up the request limit.
- A renamed ticket shows its new title after the next scan of its source, about every 5 minutes.
- After the update an existing item shows its number until the next scan. An item whose GitHub ticket is already closed keeps the number
  in the list; its own page still shows the title. The items of a source that is switched off keep the number until it is switched on
  and scanned.
- The text and the comments of a ticket are still not stored.
