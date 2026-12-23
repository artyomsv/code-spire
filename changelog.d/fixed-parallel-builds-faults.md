---
headline: A full cluster quota is named at the check step, and a waiting build no longer fills the log
refs: artyomsv/code-spire#690
---
- When the quota of the run namespace is full, the decision after a build now says so and what to do: free a kept build or
  raise the quota. The run page says the same for a build that could not start. Nothing is tried again by itself.
- The run worker no longer logs a blocked-thread warning with a stack every 2 seconds while a build or a review runs. It
  still logs one for a thread that is busy for longer than a run may take, and for every other thread.
- A build that waits for a decision is no longer "stopped" again in the log every 5 minutes. A process of it that still
  runs is stopped as before, and named. That stop can no longer end a check of the same build that begins at that moment.
- `deploy/README.md` says which group the run worker's container needs for the Docker socket, and how to find it.
- Upgrading: update the orchestrator before the run worker. There is nothing to set. Once a check has ended with the new
  quota reason you cannot go back to an older orchestrator without a database backup from before the upgrade.
