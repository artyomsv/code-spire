---
headline: Saving an unchanged repository policy keeps open decisions valid
refs: artyomsv/code-spire#776
---
- Saving a repository policy without a change no longer makes its open decisions invalid.
- When you approve a land decision after the policy, the permissions or the labels changed, you can get a new decision for the same commit,
  if it may still land. Before, the item stopped. Plan and review decisions still stop. The page warns about such a change before you answer.
- An administrator can use **Recover land** on an older item that stopped for this reason. It merges nothing.
- When the pull request now targets another base branch, land stops and waits for you.
