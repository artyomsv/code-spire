---
headline: Automatic review reruns failed checks at most once per pull request head
---
- Each work item gets one automatic rerun round for eligible failures on a pull request head.
  Recheck and service restarts keep that limit, even if the forge never answered.
  A new commit gets its own round.
- Automatic review now retries eligible failed checks before spending a repair, even when a
  test or source error is already located. Jobs in the same workflow run share one request.
- After a rerun, automatic review waits for the workflows to finish. Passing checks resume
  the review without spending a repair. Only remaining failures are considered for repair.
  A refused rerun still allows repair of a located failure. Unavailable logs stop delaying
  that decision five minutes after the rerun request.
- Repairs distinguish code failures from confirmed dependency download failures, runner
  disconnects and job time limits. An infrastructure failure alone spends no repair.
- When only confirmed infrastructure failures remain, review waits for a person without
  starting a repair or pushing a commit. This also applies when a failing test recovers.
- Automatic review can now push a verified code correction when only confirmed infrastructure
  failures remain. The new commit must pass its own checks. Previously held builds stay held.
- The item page names outstanding checks and explains why they failed. It shows when review
  needs your help and when a pushed correction is waiting for fresh CI.
