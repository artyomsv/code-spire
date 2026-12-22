---
headline: Retry build no longer runs beside a late check of the same build
refs: artyomsv/code-spire#667
---
- A retried build, the next step of a plan and a delivery now end a check that still runs on the same kept work
  before they start. A check that arrives late is not started, and it answers "could not run". Before, two of them
  could use one disk.
- Only one build at a time can start from the same kept work, and none can while that work is being pushed. A build that
  is too late, or that cannot end the check within about 3 minutes, does not start. It fails with
  `RUNTIME_UNAVAILABLE` and the detail `held_build_in_use`, and the kept work stays as it was. A cleanup that has
  already begun is finished first, which on Kubernetes can add a minute.
- A check that was stopped from outside says "could not run". On Docker it said that the check failed.
- On Kubernetes each check has its own credential Secret, so the cleanup of an old check cannot take the
  credential of a new one.
