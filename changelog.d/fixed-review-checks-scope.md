---
headline: A review that waits for checks now waits for required checks that have not reported yet
refs: artyomsv/code-spire#627
---
- With "Start review: After checks finish", a required check that had not reported yet was not
  counted, so a review could start while it still ran. It is now counted as pending. If it never
  reports, the review starts after 60 minutes, does not approve, and names the missing checks.
- New setting under "After checks finish": "Wait for required checks" (the default) or "Wait for
  all checks", which also waits for optional checks such as a code scan.
- The Reviews list says which checks its numbers count: required checks or all checks.
- The reviewer account's token must be able to read the target branch's rules and protection;
  if it cannot, the bell shows that the checks could not be read, and the review starts after 60
  minutes without approving. The same holds for a branch that requires a workflow: its checks
  have no names before they report.
