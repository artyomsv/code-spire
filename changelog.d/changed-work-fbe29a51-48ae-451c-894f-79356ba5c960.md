---
headline: Failed checks run again once for each new commit, before a repair is paid
refs: artyomsv/code-spire#775
---
- With automatic review, failed GitHub Actions jobs run again once for each commit of the pull request, also when the cause is already
  known. The app then waits for them. When all pass, the review goes on and no repair is spent. A second try of the same commit does not
  happen, also not after Recheck or a restart. It needs the token right "Actions: Read and write", as before.
- A job that failed because a download failed, the runner was lost or its time ran out starts no repair. When only such jobs are left,
  the item waits for a person.
- When a repair corrected the code and only such jobs are left, the correction is pushed, and the new commit must pass its own checks.
  When the repair also merged the base branch, it waits for a person.
- The item page names the checks that are left and says why they failed.
