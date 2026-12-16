---
headline: A re-review after a force push still limits new findings to the changed lines
---
- After a force push or a rebase, the reviewer could not tell what changed since the last review. It posted every new
  finding, wherever it was, and the model read the whole pull request again. It now compares the pull request's own
  changes as they were reviewed with its changes now, and limits new findings to the lines that differ. The note under
  the review says "compared through a force push".
- On an API review the model reads only the changed parts; on a harness review the agent still reads the whole change.
- A review posted before this version has no stored base, so the first force push after the upgrade is not limited.
