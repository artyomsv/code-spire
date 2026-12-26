---
headline: Builds go to a run worker that has a free slot
refs: artyomsv/code-spire#679
---
- Each run worker now reports the runs that it has. New builds, checks, specifications and plans go to a worker with room. For this the topic of the runs needs at least one partition for each run worker.
- When a deploy on Kubernetes lets the old run worker finish, the new one takes work meanwhile. The runs that the old one still works on use no slot of the new one. This starts with the deploy after this update.
- A `/fix` and a run that you start by hand still do not wait. They go to the least loaded worker.
- On Kubernetes the run worker gives the topics `cs.run-commands` and `cs.review-runs` at least 12 partitions. With a broker of your own it needs the right to do that, or it logs the commands for you to run.
- On Docker the topics stay as they are, unless you set `SPIRE_RUN_TOPIC_PARTITIONS`. With several run workers set it to at least their number, or only one gets builds. Several run workers that build must share one Docker daemon or one run namespace.
- `SPIRE_FACTORY_SLOT_HOLD_LIMIT` no longer ends the slot of a run that a working run worker reports. A run that its worker does not report any more gives its slot back after 2 minutes at most. For a run of a worker that stopped or went silent, the limit still counts.
- Update the orchestrator before the run worker. Going back to 0.5.0 or older needs a step first when the topic has more than one partition, as it has on Kubernetes. See docs/HISTORY.md, "Upgrading from v0.6.0".
