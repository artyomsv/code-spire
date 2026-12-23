---
headline: On Kubernetes a finished build is copied to your S3 bucket
refs: artyomsv/code-spire#682
---
- With S3 selected in Settings → General → Build storage, a run worker on Kubernetes puts a copy of each finished build in the
  bucket. The copy is encrypted with a key of its own. The build stays on its disk too, and checks, later steps and deliveries
  still read the disk. So this does not free disk space yet.
- An upload that fails or takes too long does not fail the build. The run page then says why the build is only on a disk.
- A store on a private address or in the same cluster needs the new chart value `runWorker.runs.egress.store`. The Test button
  does not test this: it runs in the orchestrator and not where the builds run.
- A run worker on Docker does not use the bucket yet.
- Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". The publisher image goes with the run worker.
