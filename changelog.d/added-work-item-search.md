---
headline: Search the Work items list by ticket number, title or label
refs: artyomsv/code-spire#644
---
- A search field on the Work items list looks through the whole list, not only the page on screen, and works together with the status and the
  repository filter. The words are in the page address, so Back and a shared link keep them.
- The numbers on the filters do not change with the search, as on Reviews.
- Every label of a ticket is found, also one that no policy uses. After the update an existing item is found by its labels when the next full scan of its
  source has seen them, normally within six hours. A GitHub scan lists open tickets only, so the labels of closed tickets come later, a few with each scan.
- The names of the labels are now kept with the work item, encrypted, like the title. What is hidden, for example because the tracker refuses access, is
  not found by its words.
- A ticket number is found with or without its `#`.
- Four searches run at the same time. When more people search a long list at once, a search can answer that the server is busy, with a button to try again.
