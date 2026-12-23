---
headline: A repair of a merge conflict no longer fails on protected files the base branch changed
refs: artyomsv/code-spire#694
---
- When a factory pull request conflicts with its base branch, the merge is now made before the agent starts. The agent only
  resolves the files that conflict, and the base's own changes to protected files arrive untouched. A repair for land works
  the same way. When both branches changed the same protected file, a person must resolve the conflict.
- When conflict marks are found in the result, nothing is pushed and the run names the files.
- A handed-over repair of a review says why: it lists the protected files it changed, or says that the merge is not finished.
  What the fixer left is shown also when the build was refused.
- Recheck tries a failed conflict repair of a review again on the same commit, within the limits of the item. The failed round
  stays visible beside the new one. When the item says that the fixer left a problem open or did not report on its
  work, Recheck starts no other repair of that commit: resolve the conflict by hand or stop the item.
- Upgrading: let the factory work end first, a conflict repair above all. Then update everything to one version, the
  orchestrator before the run worker. The steps are in `docs/HISTORY.md`, "Upgrading from v0.4.0".
