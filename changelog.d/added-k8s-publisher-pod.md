---
headline: A fix from a review comment now works on Kubernetes
---
- `/fix` and manual runs now work on a Kubernetes run worker. The agent's work waits on a disk, and a separate pod checks and
  pushes it after the agent has stopped. A work item's build still needs a Docker run worker.
- While the agent works, the cluster holds no credential that can push. The clone uses the same token, so its Secret is
  deleted as the agent starts, and the run stops if that fails.
- Such a run needs storage: 2 GiB from the cluster's default storage class. Set `runWorker.runs.disk.storageClass` if your
  cluster has no default class, or has two.
- If you replaced `runWorker.runs.quota` as a whole, add `persistentvolumeclaims` and `requests.storage` to it.
- If you set the record age of the build lane yourself, raise it to 5400000 ms, or the run worker refuses to start.
  `docs/HISTORY.md` names the setting.
- A Codex run that OpenAI refuses now says why on the run page, instead of only "no output".
- Update the publisher image together with the run worker.
