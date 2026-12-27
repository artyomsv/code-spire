---
headline: Several run workers can work side by side on Kubernetes
refs: artyomsv/code-spire#679
---
- `runWorker.replicas` (1 by default, 12 at most) sets how many run workers the chart starts. Each one has all the review and build slots. When one stops, the others go on. Two of them were tried on a local cluster with a stand-in agent, not with a model.
- Raise `runWorker.runs.quota` in the same change: each run worker needs its own room. The chart refuses a quota that is too small, and deploy/README.md, "Several run workers", has the numbers.
- Update in two steps: first this version with one run worker while nothing runs, then the replicas and the quota.
- The chart now makes a `PodDisruptionBudget`, with one run worker too. A deploy user with limited rights needs rights on `poddisruptionbudgets`: docs/HISTORY.md, "Upgrading from v0.6.1".
- The run workers go to different nodes when they can. A node drain takes a second ready one only when the replacement of the first is ready.
- With more than one run worker the quota is the same with `runWorker.drainSeconds: 0`: a deploy leaves the pods of the builds and checks that it cuts for about 10 minutes.
- A run worker that has finished its drain, or that stops, now gives back a delivery that it has not started, so another one can make it.
- On Docker too, no delivery is made after `spire-drain` ended with 0. It is made after the next start.
- When a run worker dies in the middle of a delivery, the item still stops with `publication_permit_expired`, also when the push landed. Look at the branch before you try again.
- When a run worker dies in the middle of a build that an API key pays, the work item cannot go on, as before: its spending is not known. Make a new ticket. deploy/README.md, "Several run workers", has the details.
