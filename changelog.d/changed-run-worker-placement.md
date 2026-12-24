---
headline: Builds go to a run worker that has a free slot
refs: artyomsv/code-spire#679
---
- Each run worker now reports the runs that it has. New builds, checks, specifications and plans go to a worker with room, and no longer wait behind a full one.
- During a deploy, the runs of the old run worker no longer keep the new one from taking work.
- A `/fix` and a run that you start by hand still do not wait. They go to the least loaded worker.
- On Kubernetes the run worker gives its two message topics 12 partitions. With a broker of your own it needs the right to do that, or it logs the commands for you to run.
- On Docker nothing changes, unless you set `SPIRE_RUN_TOPIC_PARTITIONS`.
- Going back to 0.5.0 or older on Kubernetes needs a step first: see docs/HISTORY.md, "Upgrading from v0.5.0".
