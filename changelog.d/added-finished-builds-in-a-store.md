---
headline: Groundwork for finished builds in an S3 bucket, and earlier places can be deleted
refs: artyomsv/code-spire#674
---
- Nothing moves yet: with S3 selected, every finished build still stays on disk. A later release starts the upload.
- The run page says where a finished build is kept. If S3 is selected and the build is on a disk, it says why.
- Settings → General → Build storage lists the S3 places that you used before, with the number of builds that still need each one
  and the date of its newest build. An admin can delete a place that no open work item needs.
- When a build is in a store that gives no answer, its delivery waits and goes on later by itself. The bell names the store.
- Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". The factory work ends first. Then the orchestrator is updated before the
  run worker. There is nothing to set. A broker that does not make topics by itself needs the new topic `cs.build-stores`. Before you
  go back to an older run worker, select Disk and wait until no build is left in a store.
