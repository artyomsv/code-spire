---
headline: Failed checks run again at most once for each commit, before a repair is paid
refs: artyomsv/code-spire#775
---
- With automatic review and with automatic restart of skipped reviews, failed GitHub Actions jobs that can run again do so, at most once
  for each commit of the pull request. The app then waits for them. When all pass, the review goes on and no repair is spent. A second
  try of the same commit does not happen, also not after Recheck or a restart. It needs the token right "Actions: Read and write", as before.
- A job starts no repair when its log shows only an outside cause: a failed download, a lost runner or a time limit. When the log also
  names a place in the code or a failed test, a repair can start. When only jobs with an outside cause are left, the item waits for a person.
- When a repair corrected the code and only jobs with a known outside cause are left, the correction is pushed, and the new commit must
  pass its own checks. When the repair also merged the base branch, it waits for a person.
- The item page lists the checks that are left, by name or by number, with the cause when it is known.
