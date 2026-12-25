---
headline: Builds go to a run worker that has a free slot
refs: artyomsv/code-spire#679
---
- Each run worker now reports the runs that it has. New builds, checks, specifications and plans go to a worker with room, and no longer wait behind a full one.
- During a deploy, the new run worker takes work at once. The runs of the old one use no slot of the new one.
- A `/fix` and a run that you start by hand still do not wait. They go to the least loaded worker.
- On Kubernetes the run worker gives its two message topics at least 12 partitions. With a broker of your own it needs the right to do that, or it logs the commands for you to run.
- On Docker the topics stay as they are, unless you set `SPIRE_RUN_TOPIC_PARTITIONS`. Several run workers that build must share one Docker daemon or one run namespace.
- `SPIRE_FACTORY_SLOT_HOLD_LIMIT` no longer ends the slot of a run that a working run worker reports. A run that left its worker gives its slot back after 2 minutes.
- Going back to 0.5.0 or older on Kubernetes needs a step first: see docs/HISTORY.md, "Upgrading from v0.6.0".
