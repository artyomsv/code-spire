---
headline: A deploy on Kubernetes lets running builds and reviews finish
refs: artyomsv/code-spire#678
---
- When a deploy replaces the run worker, the old one finishes the builds, checks, fixes and reviews that it has, for up to 100 minutes (`runWorker.drainSeconds`, 6000 seconds). The new one takes new work meanwhile.
  `helm upgrade --reuse-values` gives no drain: set `runWorker.drainSeconds` and the quota yourself.
- If you changed the strategy of the run worker's Deployment to `Recreate`, remove that change or set `runWorker.drainSeconds: 0`. Else no run worker takes work while the old one finishes.
- The quota of the run namespace counts every slot twice, because both run workers are at work together. The default is now 27 pods, 32 CPUs and 35Gi at the limits. If you set `runWorker.runs.quota` yourself, raise it, or set
  `runWorker.drainSeconds: 0` to keep the old behaviour. The chart refuses a quota that is too small and names the key, when it is written in a form such as `27`, `500m` or `35Gi`.
- If you raised a time limit of the run worker, or `SPIRE_RUN_RESULT_ACK_SECONDS` above 57, raise `runWorker.drainSeconds` too. The run worker refuses to start when it is shorter than its longest run.
- The run worker now also refuses to start when the record age of a lane is shorter than the longest run of that lane, on Docker too. The defaults pass. If you raised a time limit or
  `SPIRE_RUN_RESULT_ACK_SECONDS`, raise the variable that its log names to the number that it names.
- The run worker now gets 90 seconds to stop, not 60, on Docker and on Kubernetes. If you use a Compose file of your own, set `stop_grace_period: 90s` for it. If you raised
  `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`, it must now be below 405 seconds at the other defaults, or the run worker refuses to start.
- If you lowered `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS` to 495 or less, raise it to 496 or more, or lower `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`. The run worker refuses to start
  with it at the other defaults. The least was 466.
- The update to this version does not do it yet, because the pod that it replaces was made by the older chart. Update when nothing runs, and read docs/HISTORY.md, "Upgrading from v0.6.0", first.
