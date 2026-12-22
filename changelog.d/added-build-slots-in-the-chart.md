---
headline: Set how many factory runs run at once in the Helm chart and Compose
refs: artyomsv/code-spire#669
---
- `runWorker.buildConcurrency` in the chart, and `SPIRE_RUN_BUILD_CONCURRENCY` in `deploy/.env` for Compose, say how many
  factory runs the run worker does at once. The default is 1. Compose passes `SPIRE_RUN_REVIEW_CONCURRENCY` through too.
- The chart refuses a run namespace quota that is too small for the review slots, the build slots and one seat sign-in. It
  names each key and the smallest value that fits. A quantity that is not a whole number, such as `1.5Gi`, is not checked. `deploy/README.md`, "Several builds at a time", says what to add for one
  more slot.
- Upgrading: a chart install that raised `reviewConcurrency`, or lowered the quota, may now fail to render until the quota
  is raised. One that set `SPIRE_RUN_BUILD_CONCURRENCY` in `runWorker.extraEnv` moves it to `runWorker.buildConcurrency`.
  The chart also refuses the worker's thread pool sizes (`SMALLRYE_MESSAGING_WORKER_..._MAX_CONCURRENCY`) there.
