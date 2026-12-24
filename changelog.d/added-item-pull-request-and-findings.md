---
headline: A work item opens its pull request and lists the findings of its newest review
refs: artyomsv/code-spire#624
---
- "Open pull request" stands beside the ticket link and in the Deliver step, from the first delivery on, also while a later
  build of the same attempt runs.
- The Review step shows the verdict and the round of the newest review, and each finding in one line: what blocks approval first, then
  the other open findings. Fixed, declined and not posted findings are in lists of their own. A re-review changes the list
  without a reload.
- On GitHub and Bitbucket Cloud, a finding that has an inline comment links to it. On GitLab the findings have no link of their own yet; the
  pull request link and the review page still work.
