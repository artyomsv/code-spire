---
headline: One run worker can do several factory runs at the same time
refs: artyomsv/code-spire#668
---
- `SPIRE_RUN_BUILD_CONCURRENCY` says how many specifications, plans, builds, `/fix` runs and checks one run worker has in
  hand at once. The default is 1, as before. Reviews keep their own number and never wait behind a build. Give the
  Docker host or the cluster's quota room for the extra builds first.
- A run worker that stops takes no new build and no new check. The next worker gets them. A stop still loses the running
  builds, so update the worker when no build runs.
- Upgrading: with the shipped pool settings `SPIRE_RUN_SHUTDOWN_BUDGET` must now be below 53 seconds, or the run worker
  refuses to start. Lower a higher value first.
