---
headline: The run page says where a build is kept, and earlier S3 places can be deleted
refs: artyomsv/code-spire#674
---
- The run page says where a build was kept when it finished. If S3 is selected and the build is on a disk, it says why.
- Settings → General → Build storage lists the S3 places that you used before, with the number of builds that still need each one
  and the date of its newest build. An admin can delete a place that no open work item needs.
- Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". Let the factory work end, stop the old run worker and the old review worker,
  then update the orchestrator before the run worker. A broker that does not make topics by itself needs the new topic `cs.build-stores`.
  A broker with access rules must let the orchestrator write to it, and each run worker read it with consumer groups that begin with `spire-run-worker-build-stores-`.
