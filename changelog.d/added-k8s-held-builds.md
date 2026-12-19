---
headline: Build work items on Kubernetes
---
- A work item's first build runs on a Kubernetes run worker. The build ends at a checkpoint, and then nothing of it stays in
  the cluster but one small disk with the agent's work: no pod and no credential. The work is pushed when you approve it,
  also after the run worker was restarted.
- Verify comes with the next step. Until then a build on Kubernetes stops at the verify gate. Later plan steps, Retry
  build and land fixes are refused there by name (`kubernetes_cannot_continue_a_build`).
- Work that can no longer be published is deleted after 7 days, on Docker too (`SPIRE_RUN_HELD_RETENTION`; `0` keeps it
  for ever). After the upgrade this removes the kept workspaces of builds that ended more than 7 days ago.
- On Kubernetes the default quota of the run namespace is now 12 disks and 24 GiB. Builds need a storage class that is
  not tied to one node.
- Upgrading: roll the run worker with its new publisher image. A deployment that sets its own quota raises it.
