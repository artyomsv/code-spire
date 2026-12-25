---
headline: Finished builds can be kept in your S3 bucket
refs: artyomsv/code-spire#682
---
- With S3 selected in Settings → General → Build storage, the run worker sends each finished build to the
  bucket. It is encrypted with a key of its own.
- An upload that fails, takes too long or is cut off does not fail the build. When the Kubernetes pod that checks and sends the build is lost, the build is checked
  once more without an upload. The run page then says why the build is only on a disk. The time of a finished build's upload does not count against the
  ticket's time limit.
- The active time of a build on Kubernetes no longer includes the check of its result after the agent has ended.
- On Kubernetes, set the new chart value `runWorker.runs.egress.store` when the pods of a build cannot reach the store yet. Without it they reach public addresses and your `extraCidrs`, on ports 443 and 80. The Test button
  does not test this: it runs in the orchestrator and not where the builds run.
- On Kubernetes the run worker now refuses to start when an address block in `runWorker.runs.egress.extraCidrs`, `agentCidrs` or
  `deniedCidrs` is not a plain `address/prefix`, for example with a leading zero. Check these values before the update.
- On Kubernetes the build lane needs a longer record age: 5700000 ms at the default times, and more if you raised a time limit. The new default is 6300000.
  If you set the age or raised a time limit yourself, check the sum in deploy/README.md, "Slow storage", or the run worker may refuse to start.
- If S3 is already selected, it is used from the first build after the update. Select Disk first if you do not want that.
- Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". The publisher image goes with the run worker.
