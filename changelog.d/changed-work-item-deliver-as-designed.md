---
headline: The Deliver step shows the pull request with its title, its checks and the recorded pushes
---
- For a pull request on GitHub, the Deliver step of a work item shows the state, the title, the branches, the size and, while it is open, its checks. A bar shows them when all the counts are known.
- Below it are the pushes that Spire recorded in this attempt, the newest first, with what each push was for and, when it is known, how it ended.
- On GitHub, a completed work item shows the title, the branches, the size and the merge time of its merged pull request. After the upgrade each orchestrator reads the pull requests of completed items, at most 5 in a pass, with a pass every 2 minutes by default. A read that fails is tried again after 6 hours, or after a restart.
- The page says when Spire read the pull request only when that was more than 10 minutes ago.
