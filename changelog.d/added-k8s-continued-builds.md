---
headline: Plan steps, Retry build and land fixes run on Kubernetes
---
- A run worker on Kubernetes now runs every build of a work item: a later plan step, "Retry build" after a failed
  check, and a land fix. Before, they were refused `kubernetes_cannot_continue_a_build`, so only the first build ran
  there.
- A build that continues reads the disk of the build before it, in its clone only. One work item holds two build
  disks at most; the quota does not change.
- With storage that is tied to a node, the new build runs on the node that has the old disk.
