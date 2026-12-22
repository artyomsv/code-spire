---
headline: Set how many factory runs run at once in the Helm chart and Compose
refs: artyomsv/code-spire#669
---
- `runWorker.buildConcurrency` in the chart, and `SPIRE_RUN_BUILD_CONCURRENCY` in `deploy/.env` for Compose, say how many
  factory runs the run worker does at once. The default is 1. Compose passes `SPIRE_RUN_REVIEW_CONCURRENCY` through too.
- The chart refuses a run namespace quota that is too small for the review slots, the build slots and one seat sign-in. It
  names each key that is too small and the smallest value that fits. It compares only values such as `14`, `500m`, `5Gi`
  and `512Mi`. `deploy/README.md`, "Several builds at a time", says what to add for one more slot.
- Upgrading: a chart install with a higher `reviewConcurrency`, `runs.requests` or `runs.disk.size`, or with a lower quota,
  may now fail to render until the quota is raised. `reviewConcurrency` must be a whole number of at least 1.
- The chart refuses the slot numbers and the worker's thread pool sizes (`SMALLRYE_MESSAGING_WORKER_..._MAX_CONCURRENCY`)
  in `runWorker.extraEnv`. Do not put them in `extraEnvFrom`: the chart cannot see them there.
