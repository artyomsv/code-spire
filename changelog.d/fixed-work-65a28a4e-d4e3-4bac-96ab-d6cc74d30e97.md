---
headline: A failed status with a description can start an automatic repair
refs: artyomsv/code-spire#739
---
- Some tools report a check as a commit status with a short text, for example the check for the order of database migrations. With
  automatic review, such a failed status now starts a repair, also when no job failed and without a try of the jobs again.
- This holds for each failed status with a text that counts for the review, also a coverage report. A repair costs a paid run. Choose
  "Wait for required checks" in the repository settings when such a status must not count.
- When such a status fails while a land approval is open, the approval is withdrawn, and one repair starts for that commit.
- A clash of migration numbers is repaired on the merged base branch: the migrations of the pull request get new numbers.
- After such a repair a land approval opens only when the checks pass and a new review is clear. A check that never reports keeps the
  item waiting.
