---
headline: A work item now reaches a pull request on Kubernetes
---
- A Kubernetes run worker now checks a work item's build with the repository's check commands (verify). A build that
  passes is pushed, and its pull request is opened.
- The check commands have no internet access on Kubernetes. A command that downloads packages fails there. On Docker
  nothing changes.
- A build whose checks fail still stops with only "Stop" on Kubernetes. "Retry build" is refused there for now.
- The run namespace's default quota has one more disk (13 claims, 26 GiB). Raise your own if you set one.
- Do not run two Kubernetes run workers that build in the same run namespace. One can stop the other's check.
