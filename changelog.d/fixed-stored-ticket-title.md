---
headline: The Work items list keeps ticket titles, so most rows show more than a number
refs: artyomsv/code-spire#643
---
- The title is now kept with the work item, encrypted. The list no longer asks GitHub, GitLab or Jira for each row, so it is there at
  once and does not use up the request limit.
- A renamed ticket normally shows its new title after the next successful scan of its source, about every 5 minutes. An item that is
  busy at that moment gets it at a later scan. Its own page also shows the title that the ticket has now, when the two differ.
- After the update an existing item shows its number until the next scan. A GitHub scan lists open tickets only, so the
  item of a closed ticket can keep the number in the list until the factory reads that ticket directly, it is opened again or, with the issue webhook on, a label is added or removed; its own page
  still shows the title. The items of a source that is switched off show the number until it is switched on
  and scanned.
- When a source gets another account, or its account a new token, its items show their number until the ticket has been read again.
- When the tracker refuses the account a ticket or its whole repository, or GitHub Issues are switched off there, those titles are
  hidden until it can be read again. They are also hidden while the source, its repository or its account is switched off.
  A ticket that only disappears from the tracker's list, for example a GitLab issue made confidential, is noticed when its turn comes: each scan
  checks three such tickets, so with many closed GitHub tickets it can take hours.
- The scan stores no ticket text or comments. A specification copied from a ticket is stored encrypted, as before.
