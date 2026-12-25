---
headline: Search the Work items list by ticket number, title or label
refs: artyomsv/code-spire#644
---
- A search field on the Work items list looks through the whole list, not only the page on screen, and works together with the status and the
  repository filter. The words are in the page address, so Back and a shared link keep them.
- The numbers on the filters do not change with the search, as on Reviews.
- Every label of a ticket is found, also one that no policy uses. After the update an existing item is found by its title and its labels when the first
  full scan of its source has seen the ticket. A GitHub scan lists open tickets only, so the item of a closed ticket can be found by its number only, until the
  factory reads that ticket directly, it is opened again or, with the issue webhook on, a label is added or removed.
- The names of the labels are now kept with the work item, encrypted, like the title. What is hidden, for example because the tracker refuses access, is
  not found by its words.
- A ticket number is found with or without its `#`.
- Four searches run at the same time. When more people search a long list at once, a search can answer that the server is busy, with a button to try again.
