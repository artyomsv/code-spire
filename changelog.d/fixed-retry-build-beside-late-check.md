---
headline: Retry build no longer runs beside a late check of the same build
refs: artyomsv/code-spire#667
---
- A retried build, the next step of a plan and a delivery now end a check that still runs on the same kept work
  before they start. A check that arrives late is not started, and it answers "could not run".
- Only one build at a time can start from the same kept work, and none can while that work is being pushed. A build that
  is too late, or that cannot end the check within about 3 minutes, does not start. It fails with
  `RUNTIME_UNAVAILABLE` and the detail `held_build_in_use`. A cleanup that has already begun is finished first, which on
  Kubernetes can add a minute.
- A check that is stopped for another user of the kept work, or because the build was held or cancelled, says "could not
  run" and not that it failed.
- On Kubernetes each check has its own credential Secret, so the cleanup of an old check cannot take the
  credential of a new one.
- Upgrading: stop the old run worker before the new one starts, when you can. An old one does not follow these rules.
