---
headline: On Kubernetes a finished build is copied to your S3 bucket
refs: artyomsv/code-spire#682
---
- With S3 selected in Settings → General → Build storage, a run worker on Kubernetes puts a copy of each finished build in the
  bucket. The copy is encrypted with a key of its own. The build stays on its disk too, and checks, later steps and deliveries
  still read the disk. So this does not free disk space yet.
- An upload that fails, takes too long or is cut off does not fail the build. When the pod that checks and sends the build is lost, the build is checked
  once more without an upload. The run page then says why the build is only on a disk. The time of a finished build's upload does not count against the
  ticket's time limit, and a delivery never waits for the bucket.
- The active time of a build on Kubernetes no longer includes the check of its result after the agent has ended.
- A store on a private address or in the same cluster needs the new chart value `runWorker.runs.egress.store`. The Test button
  does not test this: it runs in the orchestrator and not where the builds run.
- A run worker on Docker does not use the bucket yet.
- On Kubernetes the run worker now refuses to start when an address block in `runWorker.runs.egress.extraCidrs`, `agentCidrs` or
  `deniedCidrs` is not a plain `address/prefix`, for example with a leading zero. Check these values before the update.
- If you set the record age of the build lane yourself, raise it to 6300000 ms, or the run worker on Kubernetes refuses to start.
- Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". The publisher image goes with the run worker.
