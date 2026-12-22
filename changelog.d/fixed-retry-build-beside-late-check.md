---
headline: Retry build no longer runs beside a late check of the same build
refs: artyomsv/code-spire#667
---
- A retried build, or the next step of a plan, now ends a check that still runs on the same kept work before
  it starts. A check that arrives late, after the retry began, is not started. Before, both could use one disk.
- When the running check cannot be ended within 3 minutes, the new build does not start. It fails with
  `RUNTIME_UNAVAILABLE` and the detail `held_build_in_use`, and the kept work stays as it was.
