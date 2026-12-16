---
headline: A review run on Kubernetes no longer starts with a failed git command
---
- On Kubernetes the agent's first git command was refused as "dubious ownership", so it retried, and the review
  body said the Git command had failed. The run worker now tells git to trust the cloned work tree.
- Upgrade: roll the run worker.
